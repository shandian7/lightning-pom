package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The console's {@code ui/src/api/api.ts} is written against the control plane by hand, and nothing in the
 * type system connects the two ends. What connects them is this file: the routes the controllers
 * declare, the refusal codes the protocol carries, and the answer codes the advice emits are read off
 * the sources here and rendered into a TypeScript module that the frontend build typechecks — and the
 * rendered text is compared byte for byte against the module committed under {@code ui/src}.
 *
 * <p>A controller that gains or loses a route, a protocol code that is added, an answer code that is
 * renamed: each turns into a red here with the one instruction that fixes it, and the frontend has to
 * re-acknowledge the change through its own build (the module is a stamp input, so the slot cannot
 * ship a bundle that predates the contract). The read is textual on purpose — the same choice
 * {@code TenantScopeInventoryTest} makes — but it is honest about one limit: a route whose path is
 * built from anything other than a string literal is invisible here, which is why the floors below
 * exist, and why a route count that <em>falls</em> should be read as the ruler breaking before it is
 * read as a route disappearing.
 */
class UiContractFreshnessTest {

    /**
     * Regenerate the committed module with
     * {@code JAVA_TOOL_OPTIONS='-Dlightningpom.contract.write=true' ./mvnw -pl next-archtests -am test
     * -Dtest=UiContractFreshnessTest}. The flag travels through {@code JAVA_TOOL_OPTIONS} because JaCoCo
     * replaces the forked JVM's {@code argLine}; a plain Maven {@code -D} is silently dropped by surefire.
     */
    private static final String WRITE_PROPERTY = "lightningpom.contract.write";

    private static final String SNAPSHOT = "ui/src/api/api-contract.generated.ts";

    private static final Pattern MAPPING =
            Pattern.compile("@(Get|Post|Put|Delete|Patch|Request)Mapping\\b\\s*(\\(([^)]*)\\))?");
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern ERROR_CODE_MEMBER =
            Pattern.compile("^    ([A-Z][A-Z_]+)\\(\\d+\\)", Pattern.MULTILINE);
    private static final Pattern ANSWER_CODE = Pattern.compile("new ErrorView\\([^,]+,\\s*\"([A-Z_]+)\"\\)");
    /** `public static final String NAME = "..."` — the constant table shared paths are read from. */
    private static final Pattern STRING_CONSTANT = Pattern.compile("static final String ([A-Z_]+) = \"([^\"]*)\"");
    /** The record a controller binds a request body to, and the record's own field list, across lines. */
    /**
     * The record a controller binds a request body to. The optional form `@RequestBody(required = false) X`
     * has to be accepted too: without the parenthesised attributes a body a controller treats as optional is
     * silently dropped from the contract, and the frontend then cannot type the write that sends it.
     */
    private static final Pattern REQUEST_BODY =
            Pattern.compile("@RequestBody(?:\\([^)]*\\))?\\s+([A-Za-z][A-Za-z0-9_]*)");

    private static final Pattern RECORD_FIELDS =
            Pattern.compile("record\\s+([A-Za-z][A-Za-z0-9_]*)\\s*\\(([^)]*)\\)", Pattern.DOTALL);

    /**
     * Floors for the measuring instrument. Measured against this tree when the gate landed: 32 routes,
     * 12 protocol codes, 16 answer codes. Each floor sits two under its reading and names a broken
     * ruler, not today's count.
     */
    private static final int ROUTES_FLOOR = 30;

    private static final int ERROR_CODES_FLOOR = 10;
    private static final int ANSWER_CODES_FLOOR = 14;
    private static final int REQUEST_BODIES_FLOOR = 10;
    private static final int RECORD_FIELDS_FLOOR = 5;

    @Test
    void theCommittedContractModuleNamesExactlyWhatTheSourcesDeclare() throws IOException {
        String expected = render();
        Path root = repoRoot();
        Path committed = root.resolve(SNAPSHOT);
        if (Boolean.getBoolean(WRITE_PROPERTY)) {
            Files.writeString(committed, expected, StandardCharsets.UTF_8);
        }
        assertTrue(
                Files.isRegularFile(committed),
                SNAPSHOT + " does not exist; regenerate it with"
                        + " `JAVA_TOOL_OPTIONS='-Dlightningpom.contract.write=true' ./mvnw -pl next-archtests -am"
                        + " test -Dtest=UiContractFreshnessTest` and rebuild the frontend slot");
        String actual = Files.readString(committed, StandardCharsets.UTF_8);
        assertEquals(
                expected,
                actual,
                SNAPSHOT + " does not match what the control plane declares. Run"
                        + " `JAVA_TOOL_OPTIONS='-Dlightningpom.contract.write=true' ./mvnw -pl next-archtests -am"
                        + " test -Dtest=UiContractFreshnessTest`, then `pnpm build` in ui/, and commit the module"
                        + " and the rebuilt slot together.");
    }

    /**
     * The two surfaces that are not request/response records: the AI chat SSE event names and the terminal
     * WebSocket path. Both are hand-written on the console side, so a rename on either end has to turn red here
     * rather than at runtime.
     */
    @Test
    void theStreamingSurfacesMatchTheConsole() throws IOException {
        Path root = repoRoot();
        // The chat SSE writer lives in AiChatStreamService since the controller was thinned; read both so the
        // event vocabulary stays pinned to the code that actually sends it.
        String aiController = Files.readString(
                        root.resolve(
                                "next-control-plane/src/main/java/com/lightningpom/controlplane/controller/AiController.java"),
                        StandardCharsets.UTF_8)
                + "\n"
                + Files.readString(
                        root.resolve(
                                "next-control-plane/src/main/java/com/lightningpom/controlplane/ai/AiChatStreamService.java"),
                        StandardCharsets.UTF_8);
        Set<String> events = new TreeSet<>();
        Matcher sent =
                Pattern.compile("send(?:Terminal)?\\(emitter,\\s*\"([a-z_]+)\"").matcher(aiController);
        while (sent.find()) {
            events.add(sent.group(1));
        }
        assertTrue(
                events.containsAll(Set.of("delta", "done", "error")),
                "the SSE door no longer sends the delta/done/error vocabulary the console parses: " + events);
        String aiConsole = Files.readString(root.resolve("ui/src/api/ai.ts"), StandardCharsets.UTF_8);
        for (String event : events) {
            assertTrue(
                    aiConsole.contains("event.event === '" + event + "'"),
                    "the console does not dispatch the SSE event '" + event + "' the control plane sends");
        }

        String terminalConfig = Files.readString(
                root.resolve(
                        "next-control-plane/src/main/java/com/lightningpom/controlplane/config/TerminalWebSocketConfiguration.java"),
                StandardCharsets.UTF_8);
        Matcher handler =
                Pattern.compile("addHandler\\([^,]+,\\s*\"([^\"]+)\"\\)").matcher(terminalConfig);
        assertTrue(handler.find(), "the terminal WebSocket handler is no longer registered with a literal path");
        String wsPath = handler.group(1);
        assertTrue(
                wsPath.startsWith("/api/v1/assets/") && wsPath.endsWith("/terminal"),
                "the terminal WebSocket path changed shape: " + wsPath);
        String assetController = Files.readString(
                root.resolve(
                        "next-control-plane/src/main/java/com/lightningpom/controlplane/controller/AssetController.java"),
                StandardCharsets.UTF_8);
        assertTrue(
                assetController.contains("\"/api/v1/assets/\" + id + \"/terminal\"")
                        && assetController.contains("wsPath"),
                "the ticket view no longer hands the console a wsPath under /api/v1/assets/{id}/terminal");
        String terminalConsole =
                Files.readString(root.resolve("ui/src/screens/assets/TerminalPanel.tsx"), StandardCharsets.UTF_8);
        assertTrue(
                terminalConsole.contains("answer.wsPath"),
                "the console no longer opens the socket at the ticket's own wsPath");
    }

    private static String render() throws IOException {
        Path root = repoRoot();
        TreeSet<String> routes = new TreeSet<>();
        for (Path controller : controllerSources(root)) {
            String source = Files.readString(controller, StandardCharsets.UTF_8);
            List<String> base = basePaths(root, source);
            Matcher mapping = MAPPING.matcher(source);
            while (mapping.find()) {
                String verb = mapping.group(1).toUpperCase(Locale.ROOT);
                if (verb.equals("REQUEST")) {
                    // The type-level mapping is the base and was read above; a method-level one names no
                    // verb, so it cannot be rendered as a route and must not pose as one.
                    continue;
                }
                String annotation = mapping.group(3);
                if (annotation == null || annotation.isBlank()) {
                    // A bare @GetMapping: the route is the base alone.
                    for (String baseSegment : base) {
                        routes.add(verb + " " + join(baseSegment, ""));
                    }
                    continue;
                }
                List<String> segments = segments(annotation);
                if (segments.isEmpty()) {
                    // An annotation that names no path of its own (@PostMapping(consumes = ...)) serves the
                    // base alone; dropping it here would ship a contract missing a route that exists.
                    for (String baseSegment : base) {
                        routes.add(verb + " " + join(baseSegment, ""));
                    }
                    continue;
                }
                for (String baseSegment : base) {
                    for (String segment : segments) {
                        routes.add(verb + " " + join(baseSegment, segment));
                    }
                }
            }
        }
        TreeSet<String> errorCodes = new TreeSet<>();
        Matcher member = ERROR_CODE_MEMBER.matcher(Files.readString(
                root.resolve("next-protocol/src/main/java/com/lightningpom/protocol/ErrorCode.java"),
                StandardCharsets.UTF_8));
        while (member.find()) {
            errorCodes.add(member.group(1));
        }
        TreeSet<String> answerCodes = new TreeSet<>();
        for (Path controller : controllerSources(root)) {
            Matcher code = ANSWER_CODE.matcher(Files.readString(controller, StandardCharsets.UTF_8));
            while (code.find()) {
                answerCodes.add(code.group(1));
            }
        }
        assertTrue(
                routes.size() >= ROUTES_FLOOR,
                "the scan found " + routes.size() + " routes, below the" + " broken-ruler floor of " + ROUTES_FLOOR
                        + ": the ruler, not the tree, is wrong");
        assertTrue(
                errorCodes.size() >= ERROR_CODES_FLOOR,
                "the scan found " + errorCodes.size() + " protocol codes, below the broken-ruler floor of "
                        + ERROR_CODES_FLOOR);
        assertTrue(
                answerCodes.size() >= ANSWER_CODES_FLOOR,
                "the scan found " + answerCodes.size() + " answer codes, below the broken-ruler floor of "
                        + ANSWER_CODES_FLOOR);
        TreeMap<String, List<String>> requestBodies = requestBodies(root);
        assertTrue(
                requestBodies.size() >= REQUEST_BODIES_FLOOR,
                "the scan found " + requestBodies.size()
                        + " request-body records, below the broken-ruler floor of " + REQUEST_BODIES_FLOOR
                        + ": a record whose body type lives outside its controller is invisible to this scan");
        TreeMap<String, List<String>> recordFields = recordFields(root);
        assertTrue(
                recordFields.size() >= RECORD_FIELDS_FLOOR,
                "the scan found " + recordFields.size()
                        + " controller records, below the floor of " + RECORD_FIELDS_FLOOR
                        + " - the response-field contract would be written from an empty scan");

        StringBuilder out = new StringBuilder();
        out.append("/**\n");
        out.append(" * Generated from the control plane's sources by next-archtests' UiContractFreshnessTest:\n");
        out.append(" * the routes the controllers declare, the protocol's refusal codes, and the answer codes\n");
        out.append(" * the advice emits. Do not edit by hand; regenerate with\n");
        out.append(
                " * `JAVA_TOOL_OPTIONS='-Dlightningpom.contract.write=true' ./mvnw -pl next-archtests -am" + " test\n");
        out.append(
                " *   -Dtest=UiContractFreshnessTest`, then rebuild the frontend slot. A route whose path is not a\n");
        out.append(" * string literal is invisible to the scan that writes this module, which is what the floors\n");
        out.append(" * in that test watch for.\n");
        out.append(" */\n\n");
        out.append("export const API_ROUTES = [\n");
        for (String route : routes) {
            out.append("  '").append(route).append("',\n");
        }
        out.append("] as const;\n\n");
        out.append("export const API_ERROR_CODES = [\n");
        for (String code : errorCodes) {
            out.append("  '").append(code).append("',\n");
        }
        out.append("] as const;\n\n");
        out.append("export const API_ANSWER_CODES = [\n");
        for (String code : answerCodes) {
            out.append("  '").append(code).append("',\n");
        }
        out.append("] as const;\n");
        // No widening annotation: the console derives request-shape types from the literal keys and
        // field names below. `satisfies` keeps the shape check without erasing them (the same form
        // API_RECORD_FIELDS uses), so a renamed request field is a compile error in the UI.
        out.append("export const API_REQUEST_FIELDS = {\n");
        for (Map.Entry<String, List<String>> body : requestBodies.entrySet()) {
            out.append("  '").append(body.getKey()).append("': [\n");
            for (String field : body.getValue()) {
                out.append("    '").append(field).append("',\n");
            }
            out.append("  ],\n");
        }
        out.append("} as const satisfies Record<string, readonly string[]>;\n");
        out.append("export const API_RECORD_FIELDS = {\n");
        for (Map.Entry<String, List<String>> record : recordFields.entrySet()) {
            out.append("  '").append(record.getKey()).append("': [\n");
            for (String field : record.getValue()) {
                out.append("    '").append(field).append("',\n");
            }
            out.append("  ],\n");
        }
        out.append("} as const satisfies Record<string, readonly string[]>;\n");
        out.append("export const API_RECORD_TYPES = {\n");
        for (Map.Entry<String, LinkedHashMap<String, String>> record :
                recordTypes(root).entrySet()) {
            out.append("  '").append(record.getKey()).append("': {\n");
            for (Map.Entry<String, String> field : record.getValue().entrySet()) {
                out.append("    '")
                        .append(field.getKey())
                        .append("': '")
                        .append(field.getValue())
                        .append("',\n");
            }
            out.append("  },\n");
        }
        out.append("} as const satisfies Record<string, Record<string, string>>;\n");
        return out.toString();
    }

    /**
     * Every record a controller declares, with its component names in declaration order. This is the
     * response half of the contract (M6): the generated module names the fields, and the frontend both
     * checks them at runtime and asserts its own hand-written types against them at compile time.
     */
    private record FieldDef(boolean unwrapped, String name, String type) {}

    private static List<FieldDef> parseComponents(String params) {
        List<FieldDef> fields = new ArrayList<>();
        for (String part : splitFields(params)) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] words = trimmed.split("\\s+");
            String name = words[words.length - 1];
            String type = String.join(" ", Arrays.copyOf(words, words.length - 1));
            boolean unwrapped = trimmed.contains("JsonUnwrapped");
            if (unwrapped) {
                type = type.replaceAll("@[A-Za-z0-9_.]*JsonUnwrapped\\s*", "").trim();
            }
            fields.add(new FieldDef(unwrapped, name, type));
        }
        return fields;
    }

    private static Map<String, List<FieldDef>> fieldDefinitions(Path root) throws IOException {
        Map<String, List<FieldDef>> out = new HashMap<>();
        for (Path dir :
                List.of(root.resolve("next-core/src/main/java"), root.resolve("next-control-plane/src/main/java"))) {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file :
                        walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                    Matcher record = RECORD_FIELDS.matcher(Files.readString(file, StandardCharsets.UTF_8));
                    while (record.find()) {
                        out.putIfAbsent(record.group(1), parseComponents(record.group(2)));
                    }
                }
            }
        }
        return out;
    }

    private static List<FieldDef> flattenFields(
            List<FieldDef> fields, Map<String, List<FieldDef>> definitions, Set<String> visiting) {
        List<FieldDef> out = new ArrayList<>();
        for (FieldDef field : fields) {
            if (!field.unwrapped()) {
                out.add(field);
                continue;
            }
            String type = field.type().replaceAll("<.*>", "").trim();
            int dot = type.lastIndexOf('.');
            String simple = dot >= 0 ? type.substring(dot + 1) : type;
            List<FieldDef> group = definitions.get(simple);
            if (group == null) {
                throw new IllegalStateException("record component " + field.name() + " is @JsonUnwrapped "
                        + field.type() + " but no record declaration was found for it");
            }
            if (!visiting.add(simple)) {
                throw new IllegalStateException("@JsonUnwrapped cycle through " + simple);
            }
            out.addAll(flattenFields(group, definitions, visiting));
            visiting.remove(simple);
        }
        return out;
    }

    private static TreeMap<String, List<String>> recordFields(Path root) throws IOException {
        Map<String, List<FieldDef>> definitions = fieldDefinitions(root);
        TreeMap<String, List<String>> out = new TreeMap<>();
        Map<String, Path> declaredBy = new HashMap<>();
        for (Path controller : contractRecordSources(root)) {
            String source = Files.readString(controller, StandardCharsets.UTF_8);
            Matcher record = RECORD_FIELDS.matcher(source);
            while (record.find()) {
                List<String> fields =
                        flattenFields(parseComponents(record.group(2)), definitions, new HashSet<>()).stream()
                                .map(FieldDef::name)
                                .toList();
                String name = record.group(1);
                Path previous = declaredBy.putIfAbsent(name, controller);
                if (previous != null) {
                    // The module is keyed by the simple name, so a second record with the same name would either
                    // be dropped (the first wins) or overwrite the first - and the runtime guard for one answer
                    // would silently be checking the other's fields. Two controllers declaring `Created` did
                    // exactly that. Qualifying every name would churn every client; refusing the clash is the
                    // smaller, louder rule.
                    throw new IllegalStateException("two controllers declare a record named '" + name + "': "
                            + previous.getFileName() + " and " + controller.getFileName()
                            + ". The contract keys records by simple name; give one a unique name.");
                }
                out.put(name, List.copyOf(fields));
            }
        }
        return out;
    }

    /**
     * Every controller record's components mapped to a runtime type tag (M6): the field names alone
     * catch a rename, the tags also catch a type drift (a String become a number). Nullability stays
     * hand-written on the frontend - Java records do not express it - so a null value passes any tag.
     */
    private static TreeMap<String, LinkedHashMap<String, String>> recordTypes(Path root) throws IOException {
        Set<String> enums = new HashSet<>();
        Set<String> records = new HashSet<>();
        Pattern declared = Pattern.compile("\\b(enum|record)\\s+([A-Za-z][A-Za-z0-9_]*)");
        for (Path dir :
                List.of(root.resolve("next-core/src/main/java"), root.resolve("next-control-plane/src/main/java"))) {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file :
                        walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                    Matcher m = declared.matcher(Files.readString(file, StandardCharsets.UTF_8));
                    while (m.find()) {
                        (m.group(1).equals("enum") ? enums : records).add(m.group(2));
                    }
                }
            }
        }
        Map<String, List<FieldDef>> definitions = fieldDefinitions(root);
        TreeMap<String, LinkedHashMap<String, String>> out = new TreeMap<>();
        for (Path controller : contractRecordSources(root)) {
            String source = Files.readString(controller, StandardCharsets.UTF_8);
            Matcher record = RECORD_FIELDS.matcher(source);
            while (record.find()) {
                LinkedHashMap<String, String> fields = new LinkedHashMap<>();
                for (FieldDef field : flattenFields(parseComponents(record.group(2)), definitions, new HashSet<>())) {
                    fields.put(field.name(), typeTag(field.type(), enums, records));
                }
                out.putIfAbsent(record.group(1), fields);
            }
        }
        return out;
    }

    private static String typeTag(String type, Set<String> enums, Set<String> records) {
        String raw = type.replaceAll("<.*>", "").trim();
        if (type.startsWith("List<") || type.startsWith("Set<") || type.startsWith("Collection<")) {
            return "array";
        }
        switch (raw) {
            case "String":
            case "Instant":
            case "UUID":
            case "CharSequence":
                return "string";
            case "int":
            case "Integer":
            case "long":
            case "Long":
            case "short":
            case "Short":
            case "double":
            case "Double":
            case "float":
            case "Float":
                return "number";
            case "boolean":
            case "Boolean":
                return "boolean";
            default:
                if (enums.contains(raw)) {
                    return "string";
                }
                if (records.contains(raw)) {
                    return "object";
                }
                return "unknown";
        }
    }

    /**
     * The class-level base paths, with a shared-path constant resolved through the constant table: a
     * base written as {@code SessionPaths.AGENT_ENROLLMENT} names a real route the way a literal does,
     * and a scan that silently skipped it would ship a contract missing a whole controller.
     */
    private static List<String> basePaths(Path root, String source) throws IOException {
        Matcher classMapping =
                Pattern.compile("@RequestMapping\\s*(?:\\(([^)]*)\\))?").matcher(source);
        List<String> bases = new ArrayList<>();
        if (classMapping.find()) {
            String annotation = classMapping.group(1);
            if (annotation == null || annotation.isBlank()) {
                bases.add("");
            } else {
                for (String token : tokens(annotation)) {
                    bases.add(resolve(token, root));
                }
            }
        }
        if (bases.isEmpty()) {
            bases.add("");
        }
        return bases;
    }

    /** A two-level constant table: {@code SessionPaths.AGENT_ENROLLMENT} reads as its own literal. */
    private static String resolve(String token, Path root) throws IOException {
        int dot = token.indexOf('.');
        if (dot > 0 && !token.contains("\"")) {
            String owner = token.substring(0, dot);
            String member = token.substring(dot + 1);
            Path ownerFile = root.resolve("next-session/src/main/java/com/lightningpom/session/" + owner + ".java");
            if (Files.isRegularFile(ownerFile)) {
                Matcher constants = STRING_CONSTANT.matcher(Files.readString(ownerFile, StandardCharsets.UTF_8));
                while (constants.find()) {
                    if (constants.group(1).equals(member)) {
                        return constants.group(2);
                    }
                }
            }
            throw new IllegalStateException("the route base " + token + " names no constant this scanner"
                    + " can read; teach the scanner where " + owner + " lives rather than skipping the routes");
        }
        return token.replace("\"", "");
    }

    /** Every quoted string or bare constant token in the annotation: `path = "/x"` and `"/x"` arrive the same. */
    private static List<String> tokens(String annotation) {
        List<String> found = new ArrayList<>();
        Matcher quoted = QUOTED.matcher(annotation);
        while (quoted.find()) {
            found.add(quoted.group(1));
        }
        if (found.isEmpty()) {
            // A constant reference instead of a literal: the one token the annotation carries.
            String bare = annotation.split("=")[0].trim();
            if (!bare.isEmpty() && bare.matches("[A-Za-z_][A-Za-z0-9_.]*")) {
                found.add(bare);
            }
        }
        return found;
    }

    private static List<String> segments(String annotation) {
        List<String> found = new ArrayList<>();
        Matcher quoted = QUOTED.matcher(annotation);
        while (quoted.find()) {
            found.add(quoted.group(1));
        }
        return found;
    }

    private static String join(String base, String segment) {
        String left = base.equals("/") ? "" : base;
        if (segment.isEmpty()) {
            return left;
        }
        String right = segment;
        if (right.startsWith("/")) {
            return left + right;
        }
        return left.isEmpty() ? right : left + "/" + right;
    }

    private static TreeMap<String, List<String>> requestBodies(Path root) throws IOException {
        Map<String, List<FieldDef>> definitions = fieldDefinitions(root);
        Map<String, List<String>> records = new HashMap<>();
        for (Path sourceFile : contractRecordSources(root)) {
            String source = Files.readString(sourceFile, StandardCharsets.UTF_8);
            Matcher record = RECORD_FIELDS.matcher(source);
            while (record.find()) {
                records.put(
                        record.group(1),
                        flattenFields(parseComponents(record.group(2)), definitions, new HashSet<>()).stream()
                                .map(FieldDef::name)
                                .toList());
            }
        }
        TreeMap<String, List<String>> out = new TreeMap<>();
        for (Path controller : controllerSources(root)) {
            Matcher body = REQUEST_BODY.matcher(Files.readString(controller, StandardCharsets.UTF_8));
            while (body.find()) {
                List<String> fields = records.get(body.group(1));
                if (fields != null) {
                    out.put(body.group(1), fields);
                }
            }
        }
        return out;
    }

    /** A record's parameters, split on the top-level commas only, so a generic's own comma stays inside. */
    private static List<String> splitFields(String params) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(params.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(params.substring(start));
        return parts;
    }

    private static List<Path> controllerSources(Path root) throws IOException {
        Path dir = root.resolve("next-control-plane/src/main/java/com/lightningpom/controlplane/controller");
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }
    }

    /**
     * The error shape is part of the generated contract without being a controller's answer: the record moved to
     * {@code controlplane.error} when the security guards started writing it too, and dropping it from this scan
     * would silently remove {@code ErrorView}'s field list from the module the frontend checks its error handling
     * against. Read it where it lives now; a second move is a red here rather than a quiet contract shrink.
     */
    private static List<Path> contractRecordSources(Path root) throws IOException {
        List<Path> sources = new ArrayList<>(controllerSources(root));
        // The pipeline run views moved to their own package so the controller stays a router. The contract
        // is keyed by simple record name, so the scan follows the declarations to where they live now.
        Path viewDir = root.resolve("next-control-plane/src/main/java/com/lightningpom/controlplane/pipeline/view");
        try (Stream<Path> files = Files.list(viewDir)) {
            files.filter(path -> path.toString().endsWith(".java")).sorted().forEach(sources::add);
        }
        Path errorView =
                root.resolve("next-control-plane/src/main/java/com/lightningpom/controlplane/error/ErrorView.java");
        assertTrue(
                Files.isRegularFile(errorView),
                "the error shape is no longer where this scan reads it: " + errorView
                        + " - if it moved again, teach this scan the new place rather than dropping it from the contract");
        sources.add(errorView);
        return sources;
    }

    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-archtests")) ? here : here.getParent();
        if (root == null || !Files.isDirectory(root.resolve("next-archtests"))) {
            throw new IllegalStateException("cannot find the repository root from " + here);
        }
        return root;
    }
}
