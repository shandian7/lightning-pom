package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A {@code catch (RuntimeException)} body must be visible, translating, or marked: it carries a log call,
 * a rethrow or an invocation that acts on the failure (a failure frame, a recovery, a registry update) -
 * or, if it genuinely does nothing because doing anything would be wrong, its comment says {@code swallow:}
 * followed by the reason. A silent body with no reason is how a root cause disappears between a machine
 * breaking and a human looking, and it is also how an audit-adjacent side effect vanishes unnoticed.
 *
 * <p>The rule is deliberately shape-based, not a registry: the justification lives in the code where the
 * reader needs it, the gate checks it in place, and deleting the reason deletes the pass. The survey behind
 * the initial marking (T327) read every one of the 166 main-source sites; the ones marked {@code swallow:}
 * are the boundaries where the exception was already delivered somewhere better - the reason reached the
 * caller, the ledger row was already written, the unit of work rolled both writes back together - and
 * logging there would only duplicate a line the system already said.
 *
 * <p>Two directions, like the other inventories. The module ratchets hold today's wide-catch counts so the
 * total only shrinks as sites are narrowed to concrete types, and the floors exist for the scanner rather
 * than the code.
 */
class ExceptionSwallowInventoryTest {

    /** Per-module ceilings for main sources, sized 2026-11-22 (T327 survey). Only shrink. */
    private static final Map<String, Integer> CEILINGS = Map.of(
            // 48 -> 50 on 2026-11-27: the v2 graph planner guards edge and stage expression evaluation;
            // every evaluator failure becomes a visible EXPRESSION_ERROR failure row rather than escaping the
            // tick or silently satisfying an edge.
            // 50 -> 52 on 2026-12-09: the alert evaluation and agent-upgrade expiry sweeps each catch a
            // tenant's failure at the tenant boundary, report it through the caller's onFailure hook (the
            // scheduler meters it as schedulerFailed), and continue with the remaining tenants. Without the
            // catch one tenant's transient read failure would end the pass for every tenant behind it.
            "next-core", 52,
            "next-session", 2,
            // 47 -> 48 on 2026-11-26: command output persistence is an optional sink at the dispatch
            // boundary. A sink failure must not turn an already completed command into a failed command;
            // the catch logs AUDIT_GAP with the command and agent ids and retains the original cause.
            // 52 -> 53 on 2026-11-26: the agent's cancellation acknowledgement is sent inside one catch,
            // because a socket that closed mid-answer must not take the build worker down with it; the
            // failure is logged at WARNING, since the platform will otherwise close the cancellation as a
            // timeout with nothing to explain it.
            // 53 -> 55 on 2026-11-26: the stage-activity report is sent twice per session - once right after
            // the handshake and once per beat - and each send is guarded, because an advisory report on a
            // socket that is already closing must not fail the handshake or cancel every later beat. Both
            // catches log at DEBUG and the next report repeats the same facts.
            "next-agent", 55,
            "next-runner", 1,
            // 37 -> 38 on 2026-11-23: the agent upgrade target/precheck path adds one refused-transport
            // catch (the ceiling moves only with the reason written here).
            // 38 -> 54 on 2026-11-26: the pipeline executor and the cancellation dispatcher guard every stage
            // they advance with one catch each. The state machine has to survive a stage that throws, record
            // the failure on the stage row and carry on with the next tick, so a catch there cannot be narrowed
            // to the exceptions one stage happens to throw today. Each of them logs the failure and writes it
            // to the row it belongs to, which is the shape this gate asks for.
            // 54 -> 55 on 2026-11-26: the pipeline run/controller and reconciler read persisted JSON snapshots;
            // a parser failure is translated into a named context-bearing exception rather than escaping as a
            // raw parser error. The catch is visible and the original cause is retained.
            // 55 -> 66 on 2026-11-27: phase-three v2 adds guarded expression/output, snapshot, queue/retry,
            // stage-submit, notification/artifact and cancellation boundaries. Each catch either records a
            // named stage/run failure, fails closed, or logs the refused side effect before the next tick.
            // 66 -> 69 on 2026-11-28: sub-pipeline submission, synchronous mapping and ASYNC event replay are
            // three adapter boundaries. They must turn any child/store failure into a named stage failure or a
            // logged event failure rather than aborting the executor sweep; JSON-only catches were narrowed.
            // 69 -> 71 on 2026-11-30: cross-tenant synchronous mapping and ASYNC link replay are two more
            // adapter boundaries. A malformed child snapshot or a store failure must become SUBPIPELINE_OUTPUT_INVALID
            // or a leased retry/FAILED link, never escape the sweep and starve every later run.
            // 71 -> 77 on 2026-12-07: the AI surface adds six deliberate guard clauses. Two availability probes
            // answer false on any resolution failure, two audited model calls record FAILED before rethrowing,
            // one legacy fallback still records its outcome, and the SSE boundary turns an upstream failure into a
            // terminal error event; none may escape into an HTTP 500 or leave the audit row unwritten.
            // 77 -> 78 on 2026-12-09: the build-cancel reconciliation catches one run's failure at the run
            // boundary, meters it as schedulerFailed, and continues with the remaining runs. Without it one
            // unwritable audit row would leave every later cancellation stuck in CANCELLING.
            // 78 -> 79 on 2026-12-09: the build hook releases its delivery claim when the build cannot be
            // started, then rethrows. Swallowing the start failure would turn a refused build into an
            // accepted 202, and keeping the claim would make the sender's retry look like a replay.
            // 79 -> 80 on 2026-12-10: KbRagService degrades a failed retrieval into the original chat
            // conversation; one tenant's transient knowledge failure must not turn an otherwise answerable
            // chat into a stream error. The refusal is reported on kb_trace, not swallowed silently.
            "next-control-plane", 80,
            // 25 -> 26 on 2026-11-23: ReleaseFetcher.copyLocal adds one refused-transport catch for the
            // air-gapped `file:` branch (the ceiling moves only with the reason written here).
            // 26 -> 27 on 2026-11-26: the agent handshake calls the reconnect consumers (the pipeline
            // reconciler rediscovers what a returning agent still owes) inside one catch, so a failed
            // reconciliation is logged and the handshake continues - a reconnect is not a reason to drop
            // the session.
            // 27 -> 29 on 2026-11-26: the stage-activity handler guards each domain listener (a reconciliation
            // bug must not close a healthy session) and the acknowledgement send (the socket may be closing).
            // Both log; the neutral acknowledgement still goes back when a listener fails.
            "next-control-plane-adapters", 29,
            // 2 -> 3 on 2026-11-26: the pipeline stage mapper parses the stored stage configuration into
            // its typed form, and a configuration that no longer matches that shape is refused with a named
            // exception instead of a raw parser message; the row is the record of what the stage was, so it
            // has to fail loudly rather than hand a half-parsed configuration to the state machine.
            "next-infra-jdbc", 3);

    /** Scanner sanity: the modules above carried 166 catches on the sizing day. */
    private static final int TOTAL_FLOOR = 160;

    private static final Pattern CATCH = Pattern.compile("catch \\(RuntimeException");
    private static final Pattern LOGGED = Pattern.compile("LOG\\.|log\\.|LOGGER|logger|System\\.getLogger");
    private static final Pattern DOTTED_OR_NEW = Pattern.compile("\\b\\w+\\s*\\.\\s*\\w+\\s*\\(|\\bnew\\s+\\w+");
    private static final Pattern ANY_CALL = Pattern.compile("\\b(\\w+)\\s*\\(");

    /**
     * An action on the failure: a dotted call, a constructor, or a bare method call that is not a control
     * keyword - {@code failAll(batch, ...)} and {@code finish(tenant, ...)} act on the failure exactly as
     * much as {@code registry.fail(...)} does.
     */
    private static boolean invokes(String code) {
        if (DOTTED_OR_NEW.matcher(code).find()) {
            return true;
        }
        Matcher bare = ANY_CALL.matcher(code);
        while (bare.find()) {
            if (!CONTROL_KEYWORDS.contains(bare.group(1))) {
                return true;
            }
        }
        return false;
    }

    @Test
    void everyRuntimeExceptionCatchIsVisibleTranslatingOrMarkedSwallow() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        int total = 0;
        for (String module : CEILINGS.keySet().stream().sorted().toList()) {
            int counted = countCatches(repoRoot().resolve(module).resolve("src/main"));
            counts.put(module, counted);
            total += counted;
        }

        assertTrue(
                total >= TOTAL_FLOOR,
                "only " + total + " catch (RuntimeException) clauses were found across main sources, below the"
                        + " floor of " + TOTAL_FLOOR + " - the walk or the body scan has broken, not the code");

        for (Map.Entry<String, Integer> ceiling : CEILINGS.entrySet()) {
            int counted = counts.get(ceiling.getKey());
            assertTrue(
                    counted <= ceiling.getValue(),
                    counted + " catch (RuntimeException) clauses in " + ceiling.getKey()
                            + "/src/main, above the ceiling of " + ceiling.getValue()
                            + " - narrow to the concrete types the code actually throws, or lower the ceiling"
                            + " here with the ledger citation for the shrink");
        }

        List<String> silent = new ArrayList<>();
        for (String module : CEILINGS.keySet().stream().sorted().toList()) {
            silent.addAll(silentSites(repoRoot().resolve(module).resolve("src/main")));
        }
        assertTrue(
                silent.isEmpty(),
                silent.size() + " catch (RuntimeException) bodies carry no log, no rethrow, no invocation and no"
                        + " swallow: marker: "
                        + silent
                        + " - either act on the failure (log it, translate it, recover from it)"
                        + " or, if doing anything is genuinely wrong, write the reason into the comment starting"
                        + " with swallow: so the next reader sees the judgement where the code is");

        System.out.println("[T327-catch] total=" + total + " " + counts);
    }

    private static final Set<String> CONTROL_KEYWORDS =
            Set.of("if", "for", "while", "switch", "synchronized", "return");

    /** Occurrences of the wide catch across main sources; the per-module ratchet reads this number. */
    private static int countCatches(Path root) throws IOException {
        int count = 0;
        for (Path file : javaFiles(root)) {
            count += occurrences(Files.readString(file));
        }
        return count;
    }

    /** The sites the shape rule flags: bodies that are neither visible nor marked. */
    private static List<String> silentSites(Path root) throws IOException {
        List<String> silent = new ArrayList<>();
        for (Path file : javaFiles(root)) {
            String source = Files.readString(file);
            String name = file.getFileName().toString();
            Matcher finder = CATCH.matcher(source);
            while (finder.find()) {
                int line = 1;
                for (int i = 0; i < finder.start(); i++) {
                    if (source.charAt(i) == '\n') {
                        line++;
                    }
                }
                String body = bodyAfterClause(source, finder.end());
                if (body == null) {
                    continue;
                }
                String code = body.replaceAll("//[^\n]*", "").replaceAll("/\\*.*?\\*/", " ");
                if (!LOGGED.matcher(code).find()
                        && !code.contains("throw ")
                        && !invokes(code)
                        && !body.toLowerCase().contains("swallow")) {
                    silent.add(name + ":" + line + " \"" + code.strip().replaceAll("\\s+", " ") + "\"");
                }
            }
        }
        return silent;
    }

    /**
     * The body between the clause's opening brace and its matching close, scanned on the raw source with a
     * small lexer: string and char literals hold braces that belong to log format strings, and comments can
     * hold the swallow: marker this gate reads - neither may be allowed to move a brace.
     */
    private static String bodyAfterClause(String source, int from) {
        boolean inString = false;
        boolean inChar = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        int depth = 0;
        int bodyStart = -1;
        for (int i = from; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : '\0';
            if (inLineComment) {
                if (c == '\n') {
                    inLineComment = false;
                }
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (inChar) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
                continue;
            }
            if (c == '/' && next == '/') {
                inLineComment = true;
                i++;
                continue;
            }
            if (c == '/' && next == '*') {
                inBlockComment = true;
                i++;
                continue;
            }
            if (c == '"') {
                inString = true;
                continue;
            }
            if (c == '\'') {
                inChar = true;
                continue;
            }
            if (c == '{') {
                depth++;
                if (bodyStart < 0) {
                    bodyStart = i;
                }
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return source.substring(bodyStart + 1, i);
                }
            }
        }
        return null;
    }

    private static int occurrences(String source) {
        Matcher matcher = CATCH.matcher(source);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static Iterable<Path> javaFiles(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList();
        }
    }

    private static Path repoRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        Path parent = here.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("next-archtests"))) {
            return parent;
        }
        throw new IllegalStateException("no repository root above " + here);
    }
}
