package com.strgmai.agent.contract;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Makes the contract's corrected copy of A2A's JSON Schema from two downloaded files: A2A's published schema and
 * {@code a2a.proto}. The build doesn't run it; {@code ./gradlew :coding-agent-contract:correctA2aSchema} does, and
 * {@code src/test/resources/a2a/README.md} says where the two files come from.
 *
 * <p>A2A's published schema lacks what its proto marks: no field is required, and no {@code oneof} group has to hold
 * exactly one member. It also accepts proto field names and enum numbers, which A2A's JSON form forbids. The four
 * corrections close those gaps.
 */
public final class A2aSchemaCorrector {

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    // each array element on a line of its own, so a long list of enum values stays within the line limit
    private static final DefaultPrettyPrinter ONE_ELEMENT_PER_LINE = new DefaultPrettyPrinter()
            .withArrayIndenter(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE);
    private static final Pattern MESSAGE_START = Pattern.compile("^message (\\w+) \\{");
    private static final Pattern ONEOF_START = Pattern.compile("^\\s+oneof (\\w+) \\{");
    private static final Pattern FIELD = Pattern.compile(
            "^\\s+(?:repeated |optional )?(?:map<[^>]+>|[\\w.]+) (\\w+) = \\d+(.*);"
    );
    private static final String REQUIRED_MARK = "(google.api.field_behavior) = REQUIRED";
    private static final Pattern PROTO_NAME_PATTERN = Pattern.compile("^\\^\\((\\w+)\\)\\$$");

    private static final String USAGE = "Usage: A2aSchemaCorrector <a2a.json> <a2a.proto> <output>";

    private A2aSchemaCorrector() {
    }

    /** What the proto says about one message: its required fields and its oneof groups, by their JSON names. */
    record ProtoMessage(List<String> requiredFields, List<List<String>> oneofGroups) {
    }

    /** How many of each correction were made, so a reader and the counts test can check them. */
    record Corrections(
            int requiredFields,
            int protoNamesRemoved,
            int enumNumbersRemoved,
            int oneofGroups
    ) {
    }

    public static void main(final String[] arguments) throws IOException {
        if (arguments.length != 3) {
            throw new IllegalArgumentException(USAGE);
        }
        final var schemaText = Files.readString(Path.of(arguments[0]), UTF_8);
        final var schema = (ObjectNode) JSON_MAPPER.readTree(schemaText);
        final var protoMessages = protoMessages(Files.readAllLines(Path.of(arguments[1]), UTF_8));
        final var corrections = corrected(schema, protoMessages);
        final var correctedText = JSON_MAPPER.writer()
                .with(ONE_ELEMENT_PER_LINE)
                .writeValueAsString(schema) + "\n";
        Files.writeString(Path.of(arguments[2]), correctedText, UTF_8);
        System.out.println(corrections);
    }

    /** The proto's messages, read from its text. Each message, oneof group and field sits on lines of its own. */
    static Map<String, ProtoMessage> protoMessages(final List<String> protoLines) {
        final var messages = new LinkedHashMap<String, ProtoMessage>();
        ProtoMessage currentMessage = null;
        List<String> currentOneof = null;
        // a for loop: each line's meaning depends on the message and the oneof group that earlier lines opened
        for (final var line : protoLines) {
            final var messageStart = MESSAGE_START.matcher(line);
            final var oneofStart = ONEOF_START.matcher(line);
            final var field = FIELD.matcher(line);
            if (messageStart.find()) {
                currentMessage = new ProtoMessage(new ArrayList<>(), new ArrayList<>());
                messages.put(messageStart.group(1), currentMessage);
            } else if (line.startsWith("}")) {
                currentMessage = null;
            } else if (currentMessage != null && oneofStart.find()) {
                currentOneof = new ArrayList<>();
                currentMessage.oneofGroups().add(currentOneof);
            } else if (currentOneof != null && line.strip().equals("}")) {
                currentOneof = null;
            } else if (currentMessage != null && field.find()) {
                final var jsonName = jsonName(field.group(1));
                if (field.group(2).contains(REQUIRED_MARK)) {
                    currentMessage.requiredFields().add(jsonName);
                }
                if (currentOneof != null) {
                    currentOneof.add(jsonName);
                }
            }
        }
        return messages;
    }

    /** Applies the four corrections to the schema, in place, and counts them. */
    static Corrections corrected(
            final ObjectNode schema,
            final Map<String, ProtoMessage> protoMessages
    ) {
        final var definitions = (ObjectNode) schema.path("$defs");
        final var requiredFields = protoMessages.entrySet().stream()
                .mapToInt(message -> withRequiredFields(
                        definitions,
                        message.getKey(),
                        message.getValue()
                ))
                .sum();
        final var protoNamesRemoved = definitions.valueStream()
                .mapToInt(definition -> withoutProtoNames((ObjectNode) definition))
                .sum();
        final var enumNumbersRemoved = withoutEnumNumbers(schema);
        final var oneofGroups = protoMessages.entrySet().stream()
                .mapToInt(message -> withOneofGroups(
                        definitions,
                        message.getKey(),
                        message.getValue()
                ))
                .sum();
        return new Corrections(requiredFields, protoNamesRemoved, enumNumbersRemoved, oneofGroups);
    }

    private static int withRequiredFields(
            final ObjectNode definitions,
            final String messageName,
            final ProtoMessage message
    ) {
        if (message.requiredFields().isEmpty()) {
            return 0;
        }
        final var definition = definitionOf(definitions, messageName);
        final var required = definition.putArray("required");
        message.requiredFields()
                .forEach(fieldName -> required.add(propertyOf(definition, messageName, fieldName)));
        return message.requiredFields().size();
    }

    /** Removes each {@code patternProperties} entry that accepts a field's proto name beside its JSON name. */
    private static int withoutProtoNames(final ObjectNode definition) {
        if (!(definition.path("patternProperties") instanceof ObjectNode patterns)) {
            return 0;
        }
        final var protoNames = patterns.propertyNames().stream()
                .filter(pattern -> PROTO_NAME_PATTERN.matcher(pattern).matches())
                .toList();
        protoNames.forEach(patterns::remove);
        if (patterns.isEmpty()) {
            definition.remove("patternProperties");
        }
        return protoNames.size();
    }

    /** Removes the integer branch from each enum's {@code anyOf}, anywhere in the schema, with its number default. */
    private static int withoutEnumNumbers(final JsonNode node) {
        final var removedHere = node instanceof ObjectNode object
                && object.path("anyOf") instanceof ArrayNode branches
                && isEnumWithNumbers(branches)
                ? removeNumberBranch(object, branches)
                : 0;
        final var removedBelow = StreamSupport.stream(node.spliterator(), false)
                .mapToInt(A2aSchemaCorrector::withoutEnumNumbers)
                .sum();
        return removedHere + removedBelow;
    }

    private static boolean isEnumWithNumbers(final ArrayNode branches) {
        return branches.valueStream().anyMatch(branch -> branch.has("enum"))
                && branches.valueStream().anyMatch(A2aSchemaCorrector::isInt32Branch);
    }

    private static boolean isInt32Branch(final JsonNode branch) {
        return "integer".equals(branch.path("type").asString())
                && branch.path("minimum").asLong() == Integer.MIN_VALUE
                && branch.path("maximum").asLong() == Integer.MAX_VALUE;
    }

    private static int removeNumberBranch(final ObjectNode enumNode, final ArrayNode branches) {
        final var keptBranches = branches.valueStream()
                .filter(branch -> !isInt32Branch(branch))
                .toList();
        branches.removeAll();
        branches.addAll(keptBranches);
        if (enumNode.path("default").isNumber()) {
            enumNode.remove("default");
        }
        return 1;
    }

    /** Requires exactly one member of each oneof group: one {@code oneOf} branch per member, each requiring it. */
    private static int withOneofGroups(
            final ObjectNode definitions,
            final String messageName,
            final ProtoMessage message
    ) {
        if (message.oneofGroups().isEmpty()) {
            return 0;
        }
        if (message.oneofGroups().size() > 1) {
            throw new IllegalStateException(
                    "%s has more than one oneof group; extend the corrector".formatted(messageName)
            );
        }
        final var definition = definitionOf(definitions, messageName);
        final var branches = definition.putArray("oneOf");
        message.oneofGroups().getFirst().forEach(memberName -> branches.addObject()
                .putArray("required")
                .add(propertyOf(definition, messageName, memberName)));
        return 1;
    }

    private static ObjectNode definitionOf(final ObjectNode definitions, final String messageName) {
        if (!(definitions.path(messageName) instanceof ObjectNode definition)) {
            throw new IllegalStateException(
                    "A2A's schema has no definition for the message %s".formatted(messageName)
            );
        }
        return definition;
    }

    private static String propertyOf(
            final ObjectNode definition,
            final String messageName,
            final String fieldName
    ) {
        if (!definition.path("properties").has(fieldName)) {
            throw new IllegalStateException(
                    "%s's definition has no property %s".formatted(messageName, fieldName)
            );
        }
        return fieldName;
    }

    /** The field's JSON name, as protoc makes it: each underscore drops, and the letter after it becomes a capital. */
    static String jsonName(final String protoName) {
        final var parts = protoName.split("_");
        final var jsonName = new StringBuilder(parts[0]);
        List.of(parts).subList(1, parts.length).stream()
                .filter(part -> !part.isEmpty())
                .forEach(part -> jsonName.append(Character.toUpperCase(part.charAt(0)))
                        .append(part.substring(1)));
        return jsonName.toString();
    }
}
