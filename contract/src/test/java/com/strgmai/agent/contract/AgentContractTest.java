package com.strgmai.agent.contract;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.path.NodePath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The agent contract's examples follow A2A 1.0 and the contract's JSON Schemas, and the schemas
 * refuse what version 1.0 doesn't allow.
 */
class AgentContractTest {

    // the jar holds the contract's files under the package's path
    private static final String CONTRACT = "com/strgmai/agent/contract/";
    private static final String PROFILE_EXTENSION_URI =
            "tag:strgm-ai.com,2026:coding-agent-contract:1";
    private static final String A2A_PROTOCOL_VERSION = "1.0";
    private static final int MAX_STATUS_TEXT_CHARACTERS = 4_000;
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    private static final SchemaRegistry SCHEMA_REGISTRY = SchemaRegistry.withDialect(
            Dialects.getDraft202012()
    );
    private static final Schema TASK_SCHEMA = schema(CONTRACT + "schemas/coding-task-1.0.json");
    private static final Schema RESULT_SCHEMA = schema(CONTRACT + "schemas/coding-result-1.0.json");
    private static final Pattern HEADER_LINE = Pattern.compile("([A-Za-z0-9-]+): (.*)");
    private static final Pattern TITLE_VERSION = Pattern.compile("version (\\d+)\\.(\\d+)\\.\\d+$");
    private static final Pattern CONTRACT_URI_VERSION =
            Pattern.compile("coding-agent-contract:(\\d+(?:\\.\\d+)?)");
    private static final Pattern KEY = Pattern.compile("(?:sbk|rek|a2ak)_[A-Za-z0-9_-]{43}");

    // our corrected copy of A2A 1.0's JSON Schema: src/test/resources/a2a/README.md says how it was made
    private static final String A2A_SCHEMA_ID =
            "tag:strgm-ai.com,2026:coding-agent-contract:a2a-1.0";
    private static final SchemaRegistry A2A_SCHEMA_REGISTRY = SchemaRegistry.withDialect(
            Dialects.getDraft202012(),
            builder -> builder.schemas(Map.of(A2A_SCHEMA_ID, resourceText("a2a/a2a-1.0.json")))
    );
    private static final Schema A2A_SEND_MESSAGE_REQUEST = a2aSchema("SendMessageRequest");
    private static final Schema A2A_STREAM_RESPONSE = a2aSchema("StreamResponse");
    private static final Schema A2A_AGENT_CARD = a2aSchema("AgentCard");
    // what the corrections put in: a2a.proto v1.0.0's REQUIRED marks, and its oneof groups
    private static final int A2A_REQUIRED_FIELDS = 61;
    private static final int A2A_ONEOF_GROUPS = 5;

    private static final HttpRequest SEND_TASK_HTTP_REQUEST =
            httpRequest(CONTRACT + "examples/send-task.http");
    private static final JsonNode SEND_TASK_REQUEST =
            JSON_MAPPER.readTree(SEND_TASK_HTTP_REQUEST.body());
    private static final JsonNode AGENT_CARD = jsonResource(CONTRACT + "examples/agent-card.json");
    private static final JsonNode TASK_CREATED_EVENT =
            jsonResource(CONTRACT + "examples/task-created.json");
    private static final JsonNode WORKING_STATUS_EVENT =
            jsonResource(CONTRACT + "examples/status-working.json");
    private static final JsonNode RESULT_ARTIFACT_EVENT =
            jsonResource(CONTRACT + "examples/result-artifact.json");
    private static final JsonNode COMPLETED_STATUS_EVENT =
            jsonResource(CONTRACT + "examples/status-completed.json");
    private static final JsonNode GAVE_UP_RESULT_EVENT =
            jsonResource(CONTRACT + "examples/result-gave-up.json");
    private static final JsonNode REJECTED_STATUS_EVENT =
            jsonResource(CONTRACT + "examples/status-rejected.json");

    @Test
    void theRequestIsAnA2aStreamingCallWithOneTaskPart() {
        final var message = SEND_TASK_REQUEST.at("/params/message");

        assertThat(SEND_TASK_REQUEST.path("jsonrpc").asString()).isEqualTo("2.0");
        assertThat(SEND_TASK_REQUEST.path("id").asString()).isNotEmpty();
        assertThat(SEND_TASK_REQUEST.path("method").asString()).isEqualTo("SendStreamingMessage");
        assertThat(message.path("role").asString()).isEqualTo("ROLE_USER");
        assertThat(textValues(message.path("extensions"))).containsExactly(PROFILE_EXTENSION_URI);
        assertThat(message.path("parts").size()).isOne();
        assertThat(message.at("/parts/0/mediaType").asString()).isEqualTo("application/json");
        assertThat(validationErrors(TASK_SCHEMA, message.at("/parts/0/data"))).isEmpty();
    }

    @Test
    void theRequestCarriesTheVersionTheProfileAndTheKey() {
        assertThat(SEND_TASK_HTTP_REQUEST.headers())
                .containsEntry("A2A-Version", A2A_PROTOCOL_VERSION)
                .containsEntry("A2A-Extensions", PROFILE_EXTENSION_URI);
        assertThat(SEND_TASK_HTTP_REQUEST.headers().get("Authorization"))
                .matches("Bearer a2ak_[A-Za-z0-9_-]{43}");
    }

    @Test
    void theRequestAsksForNoHistorySoItsKeysDontComeBack() {
        final var configuration = SEND_TASK_REQUEST.at("/params/configuration");

        assertThat(configuration.path("historyLength").isInt()).isTrue();
        assertThat(configuration.path("historyLength").asInt()).isZero();
    }

    @Test
    void theCardNamesTheAddressThatAceCalls() {
        final var calledAddress = "http://%s%s".formatted(
                SEND_TASK_HTTP_REQUEST.headers().get("Host"),
                SEND_TASK_HTTP_REQUEST.requestTarget()
        );

        assertThat(AGENT_CARD.path("supportedInterfaces").valueStream())
                .filteredOn(agentInterface -> "JSONRPC".equals(
                        agentInterface.path("protocolBinding").asString()
                ))
                .singleElement()
                .satisfies(agentInterface -> {
                    assertThat(agentInterface.path("url").asString()).isEqualTo(calledAddress);
                    assertThat(agentInterface.path("protocolVersion").asString())
                            .isEqualTo(A2A_PROTOCOL_VERSION);
                });
    }

    @Test
    void theCardDeclaresTheProfileStreamingAndABearerKey() {
        assertThat(profileExtension().path("required").asBoolean()).isTrue();
        assertThat(AGENT_CARD.at("/capabilities/streaming").asBoolean()).isTrue();
        // HTTP's scheme names ignore case (RFC 9110, section 11.1), so "bearer" is as good as "Bearer"
        assertThat(AGENT_CARD.path("securitySchemes").valueStream())
                .anySatisfy(securityScheme -> assertThat(
                        securityScheme.at("/httpAuthSecurityScheme/scheme").asString()
                ).isEqualToIgnoringCase("Bearer"));
    }

    @Test
    void theMessageNamesAVersionThatTheCardDeclares() {
        final var usedVersion = SEND_TASK_REQUEST.at("/params/message/metadata")
                .path(PROFILE_EXTENSION_URI)
                .path("version")
                .asString();

        assertThat(declaredVersions()).contains(usedVersion);
    }

    @Test
    void theVersionAgreesEverywhere() {
        final var title = resourceText(CONTRACT + "README.md").lines().findFirst().orElseThrow();
        final var titleVersion = TITLE_VERSION.matcher(title);
        assertThat(titleVersion.find()).isTrue();
        final var majorVersion = titleVersion.group(1);
        final var minorVersion = majorVersion + "." + titleVersion.group(2);
        final var taskSchemaId =
                schemaId(CONTRACT + "schemas/coding-task-" + minorVersion + ".json");
        final var resultSchemaId =
                schemaId(CONTRACT + "schemas/coding-result-" + minorVersion + ".json");

        assertThat(PROFILE_EXTENSION_URI).endsWith(":" + majorVersion);
        assertThat(taskSchemaId).endsWith(":" + minorVersion + ":coding-task");
        assertThat(resultSchemaId).endsWith(":" + minorVersion + ":coding-result");
        assertThat(declaredVersions()).contains(minorVersion);
        assertThat(contractUriVersions()).allMatch(
                version -> version.equals(majorVersion) || version.equals(minorVersion)
        );
    }

    @Test
    void theStreamStartsWithTheTask() {
        assertThat(TASK_CREATED_EVENT.at("/result/task/status/state").asString())
                .isEqualTo("TASK_STATE_SUBMITTED");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamEventExamplePaths")
    void everyStreamEventNamesTheTask(final String resourcePath) {
        final var task = TASK_CREATED_EVENT.at("/result/task");
        final var update = jsonResource(resourcePath).path("result").valueStream()
                .findFirst()
                .orElseThrow();
        final var taskId = update.has("taskId") ? update.path("taskId") : update.path("id");

        assertThat(taskId.asString()).isEqualTo(task.path("id").asString());
        assertThat(update.path("contextId").asString())
                .isEqualTo(task.path("contextId").asString());
    }

    @Test
    void theAgentReportsItsProgress() {
        final var status = WORKING_STATUS_EVENT.at("/result/statusUpdate/status");

        assertThat(status.path("state").asString()).isEqualTo("TASK_STATE_WORKING");
        assertThat(status.at("/message/role").asString()).isEqualTo("ROLE_AGENT");
    }

    @Test
    void theAgentsStatusMessageNamesItsTask() {
        final var statusUpdate = WORKING_STATUS_EVENT.at("/result/statusUpdate");
        final var statusMessage = statusUpdate.at("/status/message");

        assertThat(statusMessage.path("taskId").asString())
                .isEqualTo(statusUpdate.path("taskId").asString());
        assertThat(statusMessage.path("contextId").asString())
                .isEqualTo(statusUpdate.path("contextId").asString());
    }

    @Test
    void aStatusMessageCarriesOnlyShortText() {
        final var parts = WORKING_STATUS_EVENT.at("/result/statusUpdate/status/message/parts");
        final var textLength = parts.valueStream()
                .map(part -> part.path("text").asString())
                .mapToLong(text -> text.codePoints().count())
                .sum();

        assertThat(parts.valueStream()).allSatisfy(part -> assertThat(part.has("text")).isTrue());
        assertThat(textLength).isLessThanOrEqualTo(MAX_STATUS_TEXT_CHARACTERS);
    }

    @Test
    void theResultArtifactCarriesTheProfileAndComesWhole() {
        final var artifactUpdate = RESULT_ARTIFACT_EVENT.at("/result/artifactUpdate");
        final var resultPart = artifactUpdate.at("/artifact/parts/0");

        assertThat(textValues(artifactUpdate.at("/artifact/extensions")))
                .containsExactly(PROFILE_EXTENSION_URI);
        assertThat(artifactUpdate.path("lastChunk").asBoolean()).isTrue();
        assertThat(resultPart.path("mediaType").asString()).isEqualTo("application/json");
        assertThat(validationErrors(RESULT_SCHEMA, resultPart.path("data"))).isEmpty();
    }

    @Test
    void theCompletedExampleReportsDone() {
        assertThat(COMPLETED_STATUS_EVENT.at("/result/statusUpdate/status/state").asString())
                .isEqualTo("TASK_STATE_COMPLETED");
        assertThat(exampleResultData().path("outcome").asString()).isEqualTo("DONE");
    }

    @Test
    void aResultThatGaveUpEndsRejected() {
        final var resultData =
                GAVE_UP_RESULT_EVENT.at("/result/artifactUpdate/artifact/parts/0/data");

        assertThat(resultData.path("outcome").asString()).isEqualTo("GAVE_UP");
        assertThat(validationErrors(RESULT_SCHEMA, resultData)).isEmpty();
        assertThat(REJECTED_STATUS_EVENT.at("/result/statusUpdate/status/state").asString())
                .isEqualTo("TASK_STATE_REJECTED");
    }

    @Test
    void aResultFromANewerVersionIsAccepted() {
        final var resultData = exampleResultData();
        resultData.put("outcome", "STUCK");
        resultData.put("blocked_by", "The build needs a network that the sandbox refuses");

        assertThat(validationErrors(RESULT_SCHEMA, resultData)).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedTasks")
    void theTaskSchemaRefuses(
            final String change,
            final String jsonPointer,
            final String field,
            final Object value,
            final String expectedError
    ) {
        final var taskData = exampleTaskData();
        setOrRemoveField((ObjectNode) taskData.at(jsonPointer), field, value);

        assertThat(validationErrors(TASK_SCHEMA, taskData)).contains(expectedError);
    }

    static Stream<Arguments> refusedTasks() {
        return Stream.of(
                arguments("an unknown field", "", "priority", 1, "additionalProperties at /"),
                arguments(
                        "an unknown model field",
                        "/model",
                        "temperature",
                        0.2,
                        "additionalProperties at /model"
                ),
                arguments(
                        "an unknown task sandbox field",
                        "/task_sandbox",
                        "region",
                        "local",
                        "additionalProperties at /task_sandbox"
                ),
                arguments(
                        "an unknown limits field",
                        "/limits",
                        "max_tokens",
                        1_000,
                        "additionalProperties at /limits"
                ),
                arguments(
                        "no correlation id",
                        "",
                        "correlation_id",
                        null,
                        "required correlation_id at /"
                ),
                arguments("no statement", "", "statement", null, "required statement at /"),
                arguments("no model", "", "model", null, "required model at /"),
                arguments(
                        "no sandbox key",
                        "/task_sandbox",
                        "sandbox_key",
                        null,
                        "required sandbox_key at /task_sandbox"
                ),
                arguments(
                        "no sandbox id",
                        "/task_sandbox",
                        "sandbox_id",
                        null,
                        "required sandbox_id at /task_sandbox"
                ),
                arguments(
                        "no endpoint key",
                        "/model",
                        "api_key",
                        null,
                        "required api_key at /model"
                ),
                arguments(
                        "no endpoint address",
                        "/model",
                        "endpoint_address",
                        null,
                        "required endpoint_address at /model"
                ),
                arguments(
                        "no turn limit",
                        "/limits",
                        "max_turns",
                        null,
                        "required max_turns at /limits"
                ),
                arguments(
                        "no time limit",
                        "/limits",
                        "time_limit_seconds",
                        null,
                        "required time_limit_seconds at /limits"
                ),
                arguments(
                        "a space in the correlation id",
                        "",
                        "correlation_id",
                        "run 7",
                        "pattern at /correlation_id"
                ),
                arguments(
                        "a correlation id of 129 characters",
                        "",
                        "correlation_id",
                        "c".repeat(129),
                        "pattern at /correlation_id"
                ),
                arguments("an empty statement", "", "statement", "", "minLength at /statement"),
                arguments(
                        "a statement over the bound",
                        "",
                        "statement",
                        "s".repeat(200_001),
                        "maxLength at /statement"
                ),
                arguments(
                        "an address without a scheme",
                        "/task_sandbox",
                        "api_address",
                        "host.sandbox.internal:8091",
                        "pattern at /task_sandbox/api_address"
                ),
                arguments(
                        "an address with user information",
                        "/task_sandbox",
                        "api_address",
                        "http://user:pw@evil.example/v1",
                        "pattern at /task_sandbox/api_address"
                ),
                arguments(
                        "an address over the bound",
                        "/task_sandbox",
                        "api_address",
                        "http://host/" + "a".repeat(2_040),
                        "maxLength at /task_sandbox/api_address"
                ),
                arguments(
                        "an ftp address",
                        "/model",
                        "endpoint_address",
                        "ftp://host/models",
                        "pattern at /model/endpoint_address"
                ),
                arguments(
                        "a sandbox id that isn't a UUID",
                        "/task_sandbox",
                        "sandbox_id",
                        "not-a-uuid",
                        "pattern at /task_sandbox/sandbox_id"
                ),
                arguments(
                        "a sandbox id in capitals",
                        "/task_sandbox",
                        "sandbox_id",
                        "01A2A220-FAF8-72DE-ABB0-F23E17AADC59",
                        "pattern at /task_sandbox/sandbox_id"
                ),
                arguments(
                        "an empty sandbox key",
                        "/task_sandbox",
                        "sandbox_key",
                        "",
                        "minLength at /task_sandbox/sandbox_key"
                ),
                arguments(
                        "a sandbox key with a line break",
                        "/task_sandbox",
                        "sandbox_key",
                        "sbk_x\nInjected: header",
                        "pattern at /task_sandbox/sandbox_key"
                ),
                arguments(
                        "a sandbox key over the bound",
                        "/task_sandbox",
                        "sandbox_key",
                        "k".repeat(257),
                        "maxLength at /task_sandbox/sandbox_key"
                ),
                arguments(
                        "a short endpoint key",
                        "/model",
                        "api_key",
                        "rek_short",
                        "pattern at /model/api_key"
                ),
                arguments("an empty model name", "/model", "name", "", "minLength at /model/name"),
                arguments(
                        "a model name over the bound",
                        "/model",
                        "name",
                        "m".repeat(257),
                        "maxLength at /model/name"
                ),
                arguments(
                        "a context limit in words",
                        "/model",
                        "context_limit_tokens",
                        "128k",
                        "type at /model/context_limit_tokens"
                ),
                arguments(
                        "no context",
                        "/model",
                        "context_limit_tokens",
                        0,
                        "minimum at /model/context_limit_tokens"
                ),
                arguments(
                        "a context limit over 10,000,000",
                        "/model",
                        "context_limit_tokens",
                        10_000_001,
                        "maximum at /model/context_limit_tokens"
                ),
                arguments("no turns", "/limits", "max_turns", 0, "minimum at /limits/max_turns"),
                arguments("half a turn", "/limits", "max_turns", 1.5, "type at /limits/max_turns"),
                arguments(
                        "over 100,000 turns",
                        "/limits",
                        "max_turns",
                        100_001,
                        "maximum at /limits/max_turns"
                ),
                arguments(
                        "no time",
                        "/limits",
                        "time_limit_seconds",
                        0,
                        "minimum at /limits/time_limit_seconds"
                ),
                arguments(
                        "a time limit past 172,680 seconds",
                        "/limits",
                        "time_limit_seconds",
                        172_681,
                        "maximum at /limits/time_limit_seconds"
                )
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedResults")
    void theResultSchemaRefuses(
            final String change,
            final String field,
            final Object value,
            final String expectedError
    ) {
        final var resultData = exampleResultData();
        setOrRemoveField(resultData, field, value);

        assertThat(validationErrors(RESULT_SCHEMA, resultData)).contains(expectedError);
    }

    static Stream<Arguments> refusedResults() {
        return Stream.of(
                arguments("no outcome", "outcome", null, "required outcome at /"),
                arguments("no summary", "summary", null, "required summary at /"),
                arguments("an empty summary", "summary", "", "minLength at /summary"),
                arguments(
                        "a summary over the bound",
                        "summary",
                        "w".repeat(20_001),
                        "maxLength at /summary"
                ),
                arguments("a lowercase outcome", "outcome", "done", "pattern at /outcome"),
                arguments(
                        "an outcome of 65 characters",
                        "outcome",
                        "O".repeat(65),
                        "pattern at /outcome"
                )
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamEventExamplePaths")
    void eachStreamEventIsAnA2aStreamResponse(final String resourcePath) {
        final var response = jsonResource(resourcePath);

        assertThat(response.path("jsonrpc").asString()).isEqualTo("2.0");
        assertThat(response.path("id").asString())
                .isEqualTo(SEND_TASK_REQUEST.path("id").asString());
        assertThat(validationErrors(A2A_STREAM_RESPONSE, response.path("result"))).isEmpty();
    }

    static Stream<String> streamEventExamplePaths() {
        return Stream.of(
                        "task-created.json",
                        "status-working.json",
                        "result-artifact.json",
                        "status-completed.json",
                        "result-gave-up.json",
                        "status-rejected.json"
                )
                .map(file -> CONTRACT + "examples/" + file);
    }

    @Test
    void theRequestIsAnA2aSendMessageRequest() {
        final var params = SEND_TASK_REQUEST.path("params");

        assertThat(validationErrors(A2A_SEND_MESSAGE_REQUEST, params)).isEmpty();
    }

    @Test
    void theCardIsAnA2aAgentCard() {
        assertThat(validationErrors(A2A_AGENT_CARD, AGENT_CARD)).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusedMessages")
    void theA2aCheckRefuses(
            final String change,
            final String jsonPointer,
            final String field,
            final Object value,
            final String expectedError
    ) {
        final var params = (ObjectNode) SEND_TASK_REQUEST.path("params").deepCopy();
        setOrRemoveField((ObjectNode) params.at(jsonPointer), field, value);

        assertThat(validationErrors(A2A_SEND_MESSAGE_REQUEST, params)).contains(expectedError);
    }

    static Stream<Arguments> refusedMessages() {
        return Stream.of(
                arguments(
                        "no messageId",
                        "/message",
                        "messageId",
                        null,
                        "required messageId at /message"
                ),
                arguments(
                        "a proto field name",
                        "/message/parts/0",
                        "media_type",
                        "application/json",
                        "additionalProperties at /message/parts/0"
                ),
                arguments("an enum number", "/message", "role", 1, "enum at /message/role"),
                arguments(
                        "a part with two contents",
                        "/message/parts/0",
                        "text",
                        "a second content",
                        "oneOf at /message/parts/0"
                )
        );
    }

    @Test
    void theCorrectedCopyKeepsItsCorrections() {
        final var definitions = jsonResource("a2a/a2a-1.0.json").path("$defs");
        final var requiredFields = definitions.valueStream()
                .mapToInt(definition -> definition.path("required").size())
                .sum();
        final var oneofGroups = definitions.valueStream()
                .filter(definition -> definition.has("oneOf"))
                .count();
        final var definitionsWithProtoNames = definitions.valueStream()
                .filter(definition -> definition.has("patternProperties"))
                .count();

        assertThat(requiredFields).isEqualTo(A2A_REQUIRED_FIELDS);
        assertThat(oneofGroups).isEqualTo(A2A_ONEOF_GROUPS);
        assertThat(definitionsWithProtoNames).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("examplesWithoutKeys")
    void noExampleButTheRequestCarriesAKey(final String resourcePath) {
        assertThat(KEY.matcher(resourceText(resourcePath)).find()).isFalse();
    }

    static Stream<String> examplesWithoutKeys() {
        return Stream.concat(
                Stream.of(CONTRACT + "examples/agent-card.json"),
                streamEventExamplePaths()
        );
    }

    private record HttpRequest(String requestTarget, Map<String, String> headers, String body) {
    }

    private static HttpRequest httpRequest(final String resourcePath) {
        final var headAndBody = resourceText(resourcePath).split("\n\n", 2);
        final var headLines = headAndBody[0].lines().toList();
        final var headers = headLines.stream()
                .skip(1)
                .map(HEADER_LINE::matcher)
                .filter(Matcher::matches)
                .collect(toMap(header -> header.group(1), header -> header.group(2)));
        return new HttpRequest(headLines.getFirst().split(" ")[1], headers, headAndBody[1]);
    }

    private static JsonNode profileExtension() {
        return AGENT_CARD.at("/capabilities/extensions").valueStream()
                .filter(extension -> PROFILE_EXTENSION_URI.equals(extension.path("uri").asString()))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> declaredVersions() {
        return textValues(profileExtension().at("/params/versions"));
    }

    /** Every version that a contract URI names, in the README and in every example. */
    private static List<String> contractUriVersions() {
        final var texts = Stream.concat(
                Stream.of(CONTRACT + "README.md", CONTRACT + "examples/send-task.http"),
                examplesWithoutKeys()
        );
        return texts.map(AgentContractTest::resourceText)
                .flatMap(text -> CONTRACT_URI_VERSION.matcher(text).results())
                .map(match -> match.group(1))
                .toList();
    }

    private static void setOrRemoveField(
            final ObjectNode parent,
            final String field,
            final Object value
    ) {
        if (value == null) {
            parent.remove(field);
        } else {
            parent.set(field, JSON_MAPPER.valueToTree(value));
        }
    }

    private static ObjectNode exampleTaskData() {
        return (ObjectNode) SEND_TASK_REQUEST.at("/params/message/parts/0/data").deepCopy();
    }

    private static ObjectNode exampleResultData() {
        return (ObjectNode) RESULT_ARTIFACT_EVENT.at("/result/artifactUpdate/artifact/parts/0/data")
                .deepCopy();
    }

    /** Each error as its keyword and its location: "pattern at /model/api_key", "required x at /". */
    private static List<String> validationErrors(final Schema schema, final JsonNode instance) {
        return schema.validate(instance).stream()
                .map(AgentContractTest::described)
                .toList();
    }

    private static String described(final Error error) {
        final var location = jsonPointer(error.getInstanceLocation());
        return "required".equals(error.getKeyword())
                ? "required %s at %s".formatted(error.getProperty(), location)
                : "%s at %s".formatted(error.getKeyword(), location);
    }

    /** The validator writes the root as an empty pointer; "/" reads better in a message. */
    private static String jsonPointer(final NodePath location) {
        final var pointer = location.toString();
        return pointer.isEmpty() ? "/" : pointer;
    }

    private static Schema a2aSchema(final String definition) {
        final var location = SchemaLocation.of(A2A_SCHEMA_ID + "#/$defs/" + definition);
        return A2A_SCHEMA_REGISTRY.getSchema(location);
    }

    private static List<String> textValues(final JsonNode array) {
        return array.valueStream()
                .map(JsonNode::asString)
                .toList();
    }

    private static String schemaId(final String resourcePath) {
        return jsonResource(resourcePath).path("$id").asString();
    }

    private static JsonNode jsonResource(final String resourcePath) {
        return JSON_MAPPER.readTree(resourceText(resourcePath));
    }

    private static Schema schema(final String resourcePath) {
        return SCHEMA_REGISTRY.getSchema(resourceText(resourcePath));
    }

    private static String resourceText(final String resourcePath) {
        final var classLoader = AgentContractTest.class.getClassLoader();
        try (var stream = classLoader.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("No resource " + resourcePath);
            }
            return new String(stream.readAllBytes(), UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("Can't read " + resourcePath, exception);
        }
    }
}
