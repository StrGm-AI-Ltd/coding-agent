package com.strgmai.agent.contract;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.google.api.FieldBehavior;
import com.google.api.FieldBehaviorProto;
import com.google.lf.a2a.v1.AgentCard;
import com.google.lf.a2a.v1.SendMessageRequest;
import com.google.lf.a2a.v1.StreamResponse;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor.JavaType;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Message;
import com.google.protobuf.util.JsonFormat;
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

    private static final String PROFILE_EXTENSION_URI =
            "tag:strgm-ai.com,2026:coding-agent-contract:1";
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    private static final SchemaRegistry SCHEMA_REGISTRY = SchemaRegistry.withDialect(
            Dialects.getDraft202012()
    );
    private static final Schema TASK_SCHEMA = schema("schemas/coding-task-1.0.json");
    private static final Schema RESULT_SCHEMA = schema("schemas/coding-result-1.0.json");
    private static final Pattern HEADER = Pattern.compile("([A-Za-z0-9-]+): (.*)");
    private static final Pattern TITLE_VERSION = Pattern.compile("version (\\d+)\\.(\\d+)\\.\\d+$");
    private static final JsonFormat.Parser A2A_PARSER = JsonFormat.parser();

    private static final JsonNode AGENT_CARD = example("examples/agent-card.json");
    private static final JsonNode SEND_TASK_REQUEST = example("examples/send-task.json");
    private static final JsonNode TASK_CREATED_EVENT = example("examples/task-created.json");
    private static final JsonNode WORKING_STATUS_EVENT = example("examples/status-working.json");
    private static final JsonNode RESULT_ARTIFACT_EVENT = example("examples/result-artifact.json");
    private static final JsonNode COMPLETED_STATUS_EVENT =
            example("examples/status-completed.json");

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
        final var request = httpRequest("examples/send-task.http");

        assertThat(request.headers()).containsEntry("A2A-Version", "1.0")
                .containsEntry("A2A-Extensions", PROFILE_EXTENSION_URI);
        assertThat(request.headers().get("Authorization"))
                .matches("Bearer a2ak_[A-Za-z0-9_-]{43}");
        assertThat(JSON_MAPPER.readTree(request.body())).isEqualTo(SEND_TASK_REQUEST);
    }

    @Test
    void theRequestAsksForNoHistorySoItsKeysDontComeBack() {
        final var configuration = SEND_TASK_REQUEST.at("/params/configuration");

        assertThat(configuration.path("historyLength").isInt()).isTrue();
        assertThat(configuration.path("historyLength").asInt()).isZero();
    }

    @Test
    void theCardNamesTheAddressThatAceCalls() {
        final var request = httpRequest("examples/send-task.http");
        final var calledAddress = "http://" + request.headers().get("Host") + request.path();

        assertThat(AGENT_CARD.path("supportedInterfaces").valueStream())
                .filteredOn(agentInterface -> "JSONRPC".equals(
                        agentInterface.path("protocolBinding").asString()
                ))
                .singleElement()
                .satisfies(agentInterface -> {
                    assertThat(agentInterface.path("url").asString()).isEqualTo(calledAddress);
                    assertThat(agentInterface.path("protocolVersion").asString()).isEqualTo("1.0");
                });
    }

    @Test
    void theCardDeclaresTheProfileStreamingAndABearerKey() {
        final var profileExtension = AGENT_CARD.at("/capabilities/extensions").valueStream()
                .filter(extension -> PROFILE_EXTENSION_URI.equals(extension.path("uri").asString()))
                .findFirst();

        assertThat(profileExtension)
                .map(extension -> extension.path("required").asBoolean())
                .hasValue(true);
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
        final var title = resourceText("README.md").lines().findFirst().orElseThrow();
        final var titleVersion = TITLE_VERSION.matcher(title);
        assertThat(titleVersion.find()).isTrue();
        final var majorVersion = titleVersion.group(1);
        final var minorVersion = majorVersion + "." + titleVersion.group(2);
        final var taskSchemaId = schemaId("schemas/coding-task-" + minorVersion + ".json");
        final var resultSchemaId = schemaId("schemas/coding-result-" + minorVersion + ".json");

        assertThat(PROFILE_EXTENSION_URI).endsWith(":" + majorVersion);
        assertThat(taskSchemaId).endsWith(":" + minorVersion + ":coding-task");
        assertThat(resultSchemaId).endsWith(":" + minorVersion + ":coding-result");
        assertThat(declaredVersions()).contains(minorVersion);
    }

    @Test
    void theStreamStartsWithTheTask() {
        final var task = TASK_CREATED_EVENT.at("/result/task");
        final var statusUpdate = WORKING_STATUS_EVENT.at("/result/statusUpdate");

        assertThat(task.at("/status/state").asString()).isEqualTo("TASK_STATE_SUBMITTED");
        assertThat(task.path("id").asString()).isEqualTo(statusUpdate.path("taskId").asString());
        assertThat(task.path("contextId").asString())
                .isEqualTo(statusUpdate.path("contextId").asString());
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
                .mapToInt(part -> part.path("text").asString().length())
                .sum();

        assertThat(parts.valueStream()).allSatisfy(part -> assertThat(part.has("text")).isTrue());
        assertThat(textLength).isLessThanOrEqualTo(4_000);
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
    void onlyDoneEndsCompleted() {
        final var status = COMPLETED_STATUS_EVENT.at("/result/statusUpdate/status");

        assertThat(status.path("state").asString()).isEqualTo("TASK_STATE_COMPLETED");
        assertThat(exampleResultData().path("outcome").asString()).isEqualTo("DONE");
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
            final String pointer,
            final String field,
            final Object value,
            final String expectedError
    ) {
        final var taskData = exampleTaskData();
        changed((ObjectNode) taskData.at(pointer), field, value);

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
                arguments("no correlation id", "", "correlation_id", null, "required at /"),
                arguments(
                        "no sandbox key",
                        "/task_sandbox",
                        "sandbox_key",
                        null,
                        "required at /task_sandbox"
                ),
                arguments("no endpoint key", "/model", "api_key", null, "required at /model"),
                arguments("no turn limit", "/limits", "max_turns", null, "required at /limits"),
                arguments(
                        "a space in the correlation id",
                        "",
                        "correlation_id",
                        "run 7",
                        "pattern at /correlation_id"
                ),
                arguments("an empty statement", "", "statement", "", "minLength at /statement"),
                arguments(
                        "an address without a scheme",
                        "/task_sandbox",
                        "api_address",
                        "host.sandbox.internal:8091",
                        "pattern at /task_sandbox/api_address"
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
                        "a short endpoint key",
                        "/model",
                        "api_key",
                        "rek_short",
                        "pattern at /model/api_key"
                ),
                arguments("an empty model name", "/model", "name", "", "minLength at /model/name"),
                arguments(
                        "a context limit in words",
                        "/model",
                        "context_limit_tokens",
                        "128k",
                        "type at /model/context_limit_tokens"
                ),
                arguments(
                        "a context limit over 10,000,000",
                        "/model",
                        "context_limit_tokens",
                        10_000_001,
                        "maximum at /model/context_limit_tokens"
                ),
                arguments("no turns", "/limits", "max_turns", 0, "minimum at /limits/max_turns"),
                arguments(
                        "over 100,000 turns",
                        "/limits",
                        "max_turns",
                        100_001,
                        "maximum at /limits/max_turns"
                ),
                arguments(
                        "over 48 hours",
                        "/limits",
                        "time_limit_seconds",
                        172_801,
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
        changed(resultData, field, value);

        assertThat(validationErrors(RESULT_SCHEMA, resultData)).contains(expectedError);
    }

    static Stream<Arguments> refusedResults() {
        return Stream.of(
                arguments("no summary", "summary", null, "required at /"),
                arguments("an empty summary", "summary", "", "minLength at /summary"),
                arguments("a lowercase outcome", "outcome", "done", "pattern at /outcome")
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("streamEvents")
    void eachStreamEventIsAnA2aStreamResponse(final String path) {
        final var response = example(path);
        final var streamResponse = a2aMessage(response.path("result"), StreamResponse.newBuilder());

        assertThat(response.path("jsonrpc").asString()).isEqualTo("2.0");
        assertThat(response.path("id").asString())
                .isEqualTo(SEND_TASK_REQUEST.path("id").asString());
        assertThat(missingRequiredFields(streamResponse, "")).isEmpty();
    }

    static Stream<String> streamEvents() {
        return Stream.of(
                "examples/task-created.json",
                "examples/status-working.json",
                "examples/result-artifact.json",
                "examples/status-completed.json"
        );
    }

    @Test
    void theRequestIsAnA2aSendMessageRequest() {
        final var request = a2aMessage(
                SEND_TASK_REQUEST.path("params"),
                SendMessageRequest.newBuilder()
        );

        assertThat(missingRequiredFields(request, "")).isEmpty();
    }

    @Test
    void theCardIsAnA2aAgentCard() {
        final var card = a2aMessage(AGENT_CARD, AgentCard.newBuilder());

        assertThat(missingRequiredFields(card, "")).isEmpty();
    }

    @Test
    void theA2aCheckRefusesAnUnknownFieldAndAMissingRequiredOne() {
        final var params = (ObjectNode) SEND_TASK_REQUEST.path("params").deepCopy();
        final var message = (ObjectNode) params.path("message");
        message.remove("messageId");
        final var request = a2aMessage(params, SendMessageRequest.newBuilder());

        assertThat(missingRequiredFields(request, "")).containsExactly("/message/messageId");
        message.put("message_identifier", "01a2a221-066a-76c3-9485-65ea175425b0");
        assertThat(parseFailure(params)).contains("message_identifier");
    }

    private record HttpRequest(String path, Map<String, String> headers, String body) {
    }

    private static HttpRequest httpRequest(final String path) {
        final var headAndBody = resourceText(path).split("\n\n", 2);
        final var headLines = headAndBody[0].lines().toList();
        final var headers = headLines.stream()
                .skip(1)
                .map(HEADER::matcher)
                .filter(Matcher::matches)
                .collect(Collectors.toMap(header -> header.group(1), header -> header.group(2)));
        return new HttpRequest(headLines.getFirst().split(" ")[1], headers, headAndBody[1]);
    }

    private static List<String> declaredVersions() {
        return textValues(AGENT_CARD.at("/capabilities/extensions/0/params/versions"));
    }

    private static void changed(final ObjectNode parent, final String field, final Object value) {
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

    /** Each error as its keyword and its location, a JSON Pointer: "pattern at /model/api_key". */
    private static List<String> validationErrors(final Schema schema, final JsonNode instance) {
        return schema.validate(instance).stream()
                .map(error -> error.getKeyword() + " at "
                        + jsonPointer(error.getInstanceLocation()))
                .toList();
    }

    /** The validator writes the root as an empty pointer; "/" reads better in a message. */
    private static String jsonPointer(final Object location) {
        final var pointer = location.toString();
        return pointer.isEmpty() ? "/" : pointer;
    }

    /** The A2A message that a JSON node holds, parsed strictly: an unknown field fails. */
    private static Message a2aMessage(final JsonNode node, final Message.Builder builder) {
        try {
            A2A_PARSER.merge(JSON_MAPPER.writeValueAsString(node), builder);
            return builder.build();
        } catch (InvalidProtocolBufferException exception) {
            final var typeName = builder.getDescriptorForType().getName();
            throw new AssertionError("Not an A2A " + typeName, exception);
        }
    }

    private static String parseFailure(final JsonNode params) {
        try {
            final var json = JSON_MAPPER.writeValueAsString(params);
            A2A_PARSER.merge(json, SendMessageRequest.newBuilder());
            return "";
        } catch (InvalidProtocolBufferException exception) {
            return exception.getMessage();
        }
    }

    /** The JSON path of each field that a2a.proto marks REQUIRED and the message leaves unset. */
    private static Stream<String> missingRequiredFields(final Message message, final String path) {
        final var missingHere = message.getDescriptorForType().getFields().stream()
                .filter(field -> field.getOptions()
                        .getExtension(FieldBehaviorProto.fieldBehavior)
                        .contains(FieldBehavior.REQUIRED))
                .filter(field -> !isSet(message, field))
                .map(field -> path + "/" + field.getJsonName());
        final var missingBelow = message.getAllFields().entrySet().stream()
                .filter(entry -> entry.getKey().getJavaType() == JavaType.MESSAGE)
                .flatMap(entry -> nestedMessages(entry.getKey(), entry.getValue())
                        .flatMap(nested -> missingRequiredFields(
                                nested,
                                path + "/" + entry.getKey().getJsonName()
                        )));
        return Stream.concat(missingHere, missingBelow);
    }

    private static boolean isSet(final Message message, final FieldDescriptor field) {
        if (field.isRepeated()) {
            return message.getRepeatedFieldCount(field) > 0;
        }
        if (field.hasPresence()) {
            return message.hasField(field);
        }
        return !message.getField(field).equals(field.getDefaultValue());
    }

    private static Stream<Message> nestedMessages(final FieldDescriptor field, final Object value) {
        return field.isRepeated()
                ? ((List<?>) value).stream().map(Message.class::cast)
                : Stream.of((Message) value);
    }

    private static List<String> textValues(final JsonNode array) {
        return array.valueStream()
                .map(JsonNode::asString)
                .toList();
    }

    private static String schemaId(final String path) {
        return example(path).path("$id").asString();
    }

    private static JsonNode example(final String path) {
        return JSON_MAPPER.readTree(resourceText(path));
    }

    private static Schema schema(final String path) {
        return SCHEMA_REGISTRY.getSchema(resourceText(path));
    }

    private static String resourceText(final String path) {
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
