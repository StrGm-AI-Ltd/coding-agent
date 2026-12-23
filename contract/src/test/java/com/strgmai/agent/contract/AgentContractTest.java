package com.strgmai.agent.contract;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The agent contract's examples follow its JSON Schemas, and the schemas refuse what version 1 doesn't allow.
 */
class AgentContractTest {

    private static final String PROFILE = "tag:strgm-ai.com,2026:coding-agent-contract:1";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDialect(
            Dialects.getDraft202012()
    );
    private static final Schema TASK = schema("schemas/coding-task-1.0.json");
    private static final Schema RESULT = schema("schemas/coding-result-1.0.json");
    private static final Pattern HEADER = Pattern.compile("([A-Za-z0-9-]+): (.*)");

    @Test
    void theTaskExampleFollowsItsSchema() {
        final var request = example("examples/send-task.json");
        final var message = request.path("params").path("message");

        assertThat(request.path("method").asString()).isEqualTo("SendStreamingMessage");
        assertThat(message.path("role").asString()).isEqualTo("ROLE_USER");
        assertThat(strings(message.path("extensions"))).containsExactly(PROFILE);
        assertThat(message.at("/parts/0/mediaType").asString()).isEqualTo("application/json");
        assertThat(errors(TASK, message.at("/parts/0/data"))).isEmpty();
    }

    @Test
    void theRequestCarriesTheVersionTheProfileAndTheKey() {
        final var request = httpRequest("examples/send-task.http");

        assertThat(request.headers()).containsEntry("A2A-Version", "1.0")
                .containsEntry("A2A-Extensions", PROFILE);
        assertThat(request.headers().get("Authorization")).matches("Bearer a2ak_[A-Za-z0-9_-]{43}");
        assertThat(JSON.readTree(request.body())).isEqualTo(example("examples/send-task.json"));
    }

    @Test
    void theRequestAsksForNoHistorySoItsKeysDontComeBack() {
        final var configuration = example("examples/send-task.json").at("/params/configuration");

        assertThat(configuration.path("historyLength").isInt()).isTrue();
        assertThat(configuration.path("historyLength").asInt()).isZero();
    }

    @Test
    void theCardNamesTheAddressThatAceCalls() {
        final var request = httpRequest("examples/send-task.http");
        final var calledAddress = "http://" + request.headers().get("Host") + request.path();

        assertThat(example("examples/agent-card.json").path("supportedInterfaces").valueStream())
                .filteredOn(agentInterface -> "JSONRPC".equals(
                        agentInterface.path("protocolBinding").asString()
                ))
                .singleElement()
                .satisfies(agentInterface -> assertThat(agentInterface.path("url").asString())
                        .isEqualTo(calledAddress));
    }

    @Test
    void aTaskWithoutItsEndpointKeyIsRefused() {
        final var task = taskData();
        ((ObjectNode) task.path("model")).remove("api_key");

        assertThat(errors(TASK, task)).isNotEmpty();
    }

    @Test
    void aTaskWithAnUnknownFieldIsRefused() {
        final var task = taskData();
        task.put("priority", 1);

        assertThat(errors(TASK, task)).isNotEmpty();
    }

    @Test
    void aTaskWithoutItsSandboxKeyIsRefused() {
        final var task = taskData();
        ((ObjectNode) task.path("task_sandbox")).remove("sandbox_key");

        assertThat(errors(TASK, task)).isNotEmpty();
    }

    @Test
    void theAgentReportsThatItWorks() {
        final var status = example("examples/status-working.json")
                .at("/result/statusUpdate/status");

        assertThat(status.path("state").asString()).isEqualTo("TASK_STATE_WORKING");
        assertThat(status.at("/message/role").asString()).isEqualTo("ROLE_AGENT");
    }

    @Test
    void theResultExampleFollowsItsSchema() {
        final var artifact = example("examples/result-artifact.json")
                .at("/result/artifactUpdate/artifact");

        assertThat(artifact.at("/parts/0/mediaType").asString()).isEqualTo("application/json");
        assertThat(errors(RESULT, artifact.at("/parts/0/data"))).isEmpty();
    }

    @Test
    void aResultFromANewerVersionIsAccepted() {
        final var result = resultData();
        result.put("outcome", "STUCK");
        result.put("blocked_by", "The build needs a network that the sandbox refuses");

        assertThat(errors(RESULT, result)).isEmpty();
    }

    @Test
    void anOutcomeIsAConstant() {
        final var result = resultData();
        result.put("outcome", "done");

        assertThat(errors(RESULT, result)).isNotEmpty();
    }

    @Test
    void onlyDoneEndsCompleted() {
        final var status = example("examples/status-completed.json")
                .at("/result/statusUpdate/status");

        assertThat(status.path("state").asString()).isEqualTo("TASK_STATE_COMPLETED");
        assertThat(resultData().path("outcome").asString()).isEqualTo("DONE");
    }

    @Test
    void theMessageNamesAVersionThatTheCardDeclares() {
        final var declaredVersions = example("examples/agent-card.json")
                .at("/capabilities/extensions/0/params/versions");
        final var usedVersion = example("examples/send-task.json")
                .at("/params/message/metadata")
                .path(PROFILE)
                .path("version")
                .asString();

        assertThat(strings(declaredVersions)).contains(usedVersion);
    }

    @Test
    void theStreamStartsWithTheTask() {
        final var task = example("examples/task-created.json").at("/result/task");
        final var update = example("examples/status-working.json").at("/result/statusUpdate");

        assertThat(task.at("/status/state").asString()).isEqualTo("TASK_STATE_SUBMITTED");
        assertThat(task.path("id").asString()).isEqualTo(update.path("taskId").asString());
        assertThat(task.path("contextId").asString())
                .isEqualTo(update.path("contextId").asString());
    }

    @Test
    void aStatusMessageCarriesOnlyShortText() {
        final var parts = example("examples/status-working.json")
                .at("/result/statusUpdate/status/message/parts");
        final var textLength = parts.valueStream()
                .mapToInt(part -> part.path("text").asString().length())
                .sum();

        assertThat(parts.valueStream()).allSatisfy(part -> assertThat(part.has("text")).isTrue());
        assertThat(textLength).isLessThanOrEqualTo(4_000);
    }

    @Test
    void theAgentsStatusMessageNamesItsTask() {
        final var update = example("examples/status-working.json").at("/result/statusUpdate");
        final var message = update.at("/status/message");

        assertThat(message.path("taskId").asString()).isEqualTo(update.path("taskId").asString());
        assertThat(message.path("contextId").asString())
                .isEqualTo(update.path("contextId").asString());
    }

    @Test
    void theResultArtifactCarriesTheProfileAndComesWhole() {
        final var update = example("examples/result-artifact.json").at("/result/artifactUpdate");

        assertThat(strings(update.at("/artifact/extensions"))).containsExactly(PROFILE);
        assertThat(update.path("lastChunk").asBoolean()).isTrue();
    }

    @Test
    void theAgentCardDeclaresTheProfileTheBindingAndTheKey() {
        final var card = example("examples/agent-card.json");
        final var profile = card.path("capabilities")
                .path("extensions")
                .valueStream()
                .filter(extension -> PROFILE.equals(extension.path("uri").asString()))
                .findFirst();

        assertThat(profile)
                .map(extension -> extension.path("required").asBoolean())
                .hasValue(true);
        assertThat(card.path("supportedInterfaces").valueStream())
                .anySatisfy(face -> {
                    assertThat(face.path("protocolBinding").asString()).isEqualTo("JSONRPC");
                    assertThat(face.path("protocolVersion").asString()).isEqualTo("1.0");
                });
        assertThat(card.at("/capabilities/streaming").asBoolean()).isTrue();
        assertThat(card.path("securitySchemes").valueStream())
                .anySatisfy(scheme -> {
                    final var httpScheme = scheme.at("/httpAuthSecurityScheme/scheme").asString();
                    assertThat(httpScheme).isEqualTo("Bearer");
                });
    }

    private record HttpRequest(String path, Map<String, String> headers, String body) {
    }

    private static HttpRequest httpRequest(final String path) {
        final var parts = text(path).split("\n\n", 2);
        final var lines = parts[0].lines().toList();
        final var headers = lines.stream()
                .skip(1)
                .map(HEADER::matcher)
                .filter(Matcher::matches)
                .collect(Collectors.toMap(header -> header.group(1), header -> header.group(2)));
        return new HttpRequest(lines.getFirst().split(" ")[1], headers, parts[1]);
    }

    private static ObjectNode resultData() {
        return (ObjectNode) example("examples/result-artifact.json")
                .at("/result/artifactUpdate/artifact/parts/0/data")
                .deepCopy();
    }

    private static ObjectNode taskData() {
        return (ObjectNode) example("examples/send-task.json")
                .at("/params/message/parts/0/data")
                .deepCopy();
    }

    private static List<Error> errors(final Schema schema, final JsonNode instance) {
        return schema.validate(
                JSON.writeValueAsString(instance),
                InputFormat.JSON,
                executionContext -> executionContext.executionConfig(
                        config -> config.formatAssertionsEnabled(true)
                )
        );
    }

    private static List<String> strings(final JsonNode array) {
        return array.valueStream()
                .map(JsonNode::asString)
                .toList();
    }

    private static JsonNode example(final String path) {
        return JSON.readTree(text(path));
    }

    private static Schema schema(final String path) {
        return SCHEMAS.getSchema(text(path));
    }

    private static String text(final String path) {
        try (var stream = AgentContractTest.class.getClassLoader().getResourceAsStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("No resource " + path);
            }
            return new String(stream.readAllBytes(), UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("Can't read " + path, exception);
        }
    }
}
