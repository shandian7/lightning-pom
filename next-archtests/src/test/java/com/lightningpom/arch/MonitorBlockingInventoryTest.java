/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * A virtual thread that parks inside a monitor pins its carrier on JDK 21 (JEP 444): the thread cannot
 * unmount while it holds a {@code synchronized} lock, so a blocking wait there occupies a scheduler
 * carrier for the whole wait, and every other thread blocked on that monitor pins one too. The thread
 * review of 2026-11-09 found two real cases — {@code AgentFrameSender.send} holding a monitor across
 * {@code sendText(...).join()}, and the terminal state machine holding one across an audit append whose
 * {@code RetryingUnitOfWork} backoff sleeps. Both are now {@code ReentrantLock}s, which park without
 * pinning. This rule keeps the shape from coming back: no blocking wait may run inside a monitor.
 *
 * <p>The instrument reads bytecode, not source, because "inside a monitor" is a bytecode property
 * ({@code ACC_SYNCHRONIZED} on a method, {@code monitorenter}/{@code monitorexit} around a block) and
 * because the blocking set is owner-precise: {@code Map.get} and {@code String.join} do not park,
 * {@code Future.get} and {@code Thread.join} do, and a lexical {@code .get(} rule cannot tell them
 * apart. {@code Object.wait} is deliberately absent from the set — it releases the monitor while it
 * waits, so it hands the carrier back rather than pinning it.
 *
 * <p>One boundary is written down rather than hidden: a wait reached <em>through</em> a call is not
 * visible at the call site. The terminal case slept inside {@code RetryingUnitOfWork}, not lexically
 * inside the monitor, so the set names the project's own {@code UnitOfWork.run} as blocking — its only
 * production wiring ({@code PersistenceConfiguration}) wraps it in the retrying decorator whose backoff
 * sleeps. Any other transitive wait would need its own named entry; this rule does not walk call graphs.
 *
 * <p>JEP 491 removed monitor pinning in JDK 24, so the carrier cost is gone on the current JDK 25 build.
 * The rule stays: a blocking wait inside a monitor still serialises every other caller of that monitor,
 * and the ReentrantLock shape is cheaper and easier to reason about. JEP 444 is the historical reason
 * the two sites were fixed; the shape check is the reason the rule remains.
 */
class MonitorBlockingInventoryTest {

    /**
     * Broken-ruler floors, measured on the tree this rule landed on: 10 compiled modules, 334 classes,
     * 2215 methods. A scan that reaches almost none of them would report zero violations and look clean,
     * which is the vacuous-guard shape the other inventories floor against. The exact counts are printed.
     */
    private static final int MODULE_FLOOR = 8;

    private static final int CLASS_FLOOR = 300;
    private static final int METHOD_FLOOR = 2000;

    @Test
    void noBlockingWaitRunsInsideAMonitor() throws IOException {
        Scan scan = scanCompiledTree();
        System.out.println("[monitors] roots=" + scan.roots + " classes=" + scan.classes
                + " methods=" + scan.methods + " syncMethods=" + scan.syncMethods
                + " monitorBlocks=" + scan.monitorBlocks + " violations=" + scan.violations);
        assertTrue(
                scan.violations.isEmpty(),
                "a blocking wait inside a monitor serialises its callers; use a ReentrantLock"
                        + " or move the wait out: " + scan.violations);
    }

    @Test
    void theScanReadsTheCompiledTree() throws IOException {
        Scan scan = scanCompiledTree();
        assertTrue(
                scan.roots >= MODULE_FLOOR,
                "only " + scan.roots + " compiled modules were reached, below the floor of " + MODULE_FLOOR
                        + ": the walk, not the tree, is wrong");
        assertTrue(
                scan.classes >= CLASS_FLOOR,
                "only " + scan.classes + " classes were read, below the floor of " + CLASS_FLOOR
                        + ": a scan this small would report zero violations by finding nothing");
        assertTrue(
                scan.methods >= METHOD_FLOOR,
                "only " + scan.methods + " methods were read, below the floor of " + METHOD_FLOOR
                        + ": the visitor is not reaching method bodies");
    }

    @Test
    void everyParkFamilyShapeInsideEitherMonitorGrammarIsAViolation() {
        List<String> missed = new ArrayList<>();
        for (String[] call : BLOCKING_SAMPLES) {
            String owner = call[0];
            String name = call[1];
            String desc = call[2];
            int opcode = Integer.parseInt(call[3]);
            if (blockingCalls(monitorClass(true, owner, name, desc, opcode)).isEmpty()) {
                missed.add(owner + "." + name + " in a synchronized method");
            }
            if (blockingCalls(monitorClass(false, owner, name, desc, opcode)).isEmpty()) {
                missed.add(owner + "." + name + " in a synchronized block");
            }
        }
        assertTrue(
                missed.isEmpty(),
                "the reader stopped flagging a blocking wait inside a monitor, so the corpus claim is vacuous: "
                        + missed);
    }

    @Test
    void waitsThatReleaseTheMonitorOrNeverParkAreNotViolations() {
        List<String> wrong = new ArrayList<>();
        for (String[] call : FRIENDLY_SAMPLES) {
            String owner = call[0];
            String name = call[1];
            String desc = call[2];
            int opcode = Integer.parseInt(call[3]);
            if (!blockingCalls(monitorClass(true, owner, name, desc, opcode)).isEmpty()) {
                wrong.add(owner + "." + name + " in a synchronized method");
            }
            if (!blockingCalls(monitorClass(false, owner, name, desc, opcode)).isEmpty()) {
                wrong.add(owner + "." + name + " in a synchronized block");
            }
        }
        // The same park family outside any monitor is ordinary virtual-thread code and must stay legal.
        if (!blockingCalls(monitorClass(false, "java/lang/Thread", "sleep", "(J)V", Opcodes.INVOKESTATIC, false))
                .isEmpty()) {
            wrong.add("Thread.sleep with no monitor at all");
        }
        assertTrue(
                wrong.isEmpty(),
                "the reader flagged a wait that hands the carrier back or never parks; the set is too wide: " + wrong);
    }

    /**
     * One shape per blocking-set member, in both monitor grammars. The descriptor is load-bearing for the
     * timed queue/semaphore waits: the no-argument {@code poll}/{@code offer}/{@code tryAcquire} return
     * immediately and belong to the friendly table, the {@code (J, TimeUnit)} overloads park.
     */
    private static final String[][] BLOCKING_SAMPLES = {
        {"java/lang/Thread", "sleep", "(J)V", "184"},
        {"java/lang/Thread", "join", "()V", "182"},
        {"java/util/concurrent/CompletableFuture", "join", "()Ljava/lang/Object;", "182"},
        {"java/util/concurrent/CompletableFuture", "get", "()Ljava/lang/Object;", "182"},
        {"java/util/concurrent/Future", "get", "()Ljava/lang/Object;", "185"},
        {"java/util/concurrent/FutureTask", "get", "()Ljava/lang/Object;", "182"},
        {"java/util/concurrent/CountDownLatch", "await", "()V", "182"},
        {"java/util/concurrent/CyclicBarrier", "await", "()I", "182"},
        {"java/util/concurrent/locks/Condition", "await", "()V", "185"},
        {"java/util/concurrent/locks/LockSupport", "park", "()V", "184"},
        {"java/util/concurrent/Semaphore", "acquire", "()V", "182"},
        {"java/util/concurrent/Semaphore", "tryAcquire", "(JLjava/util/concurrent/TimeUnit;)Z", "182"},
        {"java/util/concurrent/BlockingQueue", "put", "(Ljava/lang/Object;)V", "185"},
        {"java/util/concurrent/BlockingQueue", "take", "()Ljava/lang/Object;", "185"},
        {"java/util/concurrent/BlockingQueue", "poll", "(JLjava/util/concurrent/TimeUnit;)Ljava/lang/Object;", "185"},
        {"java/util/concurrent/BlockingQueue", "offer", "(Ljava/lang/Object;JLjava/util/concurrent/TimeUnit;)Z", "185"},
        {"java/lang/Process", "waitFor", "()I", "182"},
        {"com/lightningpom/core/port/UnitOfWork", "run", "(Ljava/util/function/Supplier;)Ljava/lang/Object;", "185"},
    };

    /**
     * The two-sided half: waits that release the monitor ({@code Object.wait}), calls that never park
     * (no-argument queue reads, {@code getNow}, {@code String.join}, {@code Map.get}), all inside a monitor
     * and all legal. A reader that flags these has widened past the pinning hazard into ordinary code.
     */
    private static final String[][] FRIENDLY_SAMPLES = {
        {"java/lang/Object", "wait", "()V", "182"},
        {"java/lang/Object", "wait", "(J)V", "182"},
        {"java/util/concurrent/BlockingQueue", "poll", "()Ljava/lang/Object;", "185"},
        {"java/util/concurrent/BlockingQueue", "offer", "(Ljava/lang/Object;)Z", "185"},
        {"java/util/concurrent/Semaphore", "tryAcquire", "()Z", "182"},
        {"java/util/concurrent/CompletableFuture", "getNow", "(Ljava/lang/Object;)Ljava/lang/Object;", "182"},
        {"java/lang/String", "join", "(Ljava/lang/CharSequence;[Ljava/lang/CharSequence;)Ljava/lang/String;", "184"},
        {"java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", "185"},
    };

    private record Scan(
            int roots, int classes, int methods, int syncMethods, int monitorBlocks, List<String> violations) {}

    private static Scan scanCompiledTree() throws IOException {
        List<Path> roots = new ArrayList<>();
        for (Path root : repoRoots()) {
            try (Stream<Path> modules = Files.list(root)) {
                modules.map(module -> module.resolve("target").resolve("classes"))
                        .filter(Files::isDirectory)
                        .forEach(roots::add);
            }
        }
        int classes = 0;
        int methods = 0;
        int syncMethods = 0;
        int monitorBlocks = 0;
        List<String> violations = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path classFile : walk.filter(p -> p.toString().endsWith(".class"))
                        .sorted()
                        .toList()) {
                    String fileName = classFile.getFileName().toString();
                    if (fileName.equals("module-info.class") || fileName.equals("package-info.class")) {
                        continue;
                    }
                    classes++;
                    String location = root.getParent().getParent().getFileName() + "/" + root.relativize(classFile);
                    CountingVisitor counter = new CountingVisitor(location, violations);
                    new ClassReader(Files.readAllBytes(classFile))
                            .accept(counter, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    methods += counter.methods;
                    syncMethods += counter.syncMethods;
                    monitorBlocks += counter.monitorBlocks;
                }
            }
        }
        return new Scan(roots.size(), classes, methods, syncMethods, monitorBlocks, violations);
    }

    /**
     * The one reader, shared by the corpus walk and the synthetic witnesses so there is no second
     * implementation to drift. Monitor depth is tracked linearly; javac emits the exception-handler
     * {@code monitorexit} after the normal-path one, so the depth is clamped at zero rather than allowed
     * to go negative on the handler that releases the same monitor a second time.
     */
    private static final class CountingVisitor extends ClassVisitor {
        private final String location;
        private final List<String> violations;
        int methods;
        int syncMethods;
        int monitorBlocks;

        private CountingVisitor(String location, List<String> violations) {
            super(Opcodes.ASM9);
            this.location = location;
            this.violations = violations;
        }

        @Override
        public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
            methods++;
            boolean syncMethod = (access & Opcodes.ACC_SYNCHRONIZED) != 0;
            if (syncMethod) {
                syncMethods++;
            }
            String method = name + descriptor;
            return new MethodVisitor(Opcodes.ASM9) {
                private int depth;

                @Override
                public void visitInsn(int opcode) {
                    if (opcode == Opcodes.MONITORENTER) {
                        depth++;
                        monitorBlocks++;
                    } else if (opcode == Opcodes.MONITOREXIT) {
                        depth = Math.max(0, depth - 1);
                    }
                }

                @Override
                public void visitMethodInsn(
                        int opcode, String owner, String callName, String callDescriptor, boolean isInterface) {
                    if ((syncMethod || depth > 0) && isBlockingWait(owner, callName, callDescriptor)) {
                        violations.add(location + " " + method + " calls " + owner.replace('/', '.') + "." + callName);
                    }
                }
            };
        }
    }

    private static List<String> blockingCalls(byte[] bytecode) {
        List<String> violations = new ArrayList<>();
        new ClassReader(bytecode)
                .accept(new CountingVisitor("sample", violations), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return violations;
    }

    /**
     * The blocking set: waits that park without releasing the monitor. Owner- and descriptor-precise so
     * that the non-blocking namesakes ({@code Map.get}, {@code String.join}, no-argument queue reads) stay
     * out. {@code Object.wait} is absent on purpose — it releases the monitor while it waits.
     */
    private static boolean isBlockingWait(String owner, String name, String descriptor) {
        return switch (owner) {
            case "java/lang/Thread" -> name.equals("sleep") || name.equals("join");
            case "java/util/concurrent/CompletableFuture" -> name.equals("join") || name.equals("get");
            case "java/util/concurrent/Future", "java/util/concurrent/FutureTask" -> name.equals("get");
            case "java/util/concurrent/CountDownLatch", "java/util/concurrent/CyclicBarrier" -> name.equals("await");
            case "java/util/concurrent/locks/Condition" -> name.startsWith("await");
            case "java/util/concurrent/locks/LockSupport" -> name.startsWith("park");
            case "java/util/concurrent/Semaphore" ->
                name.startsWith("acquire") || (name.equals("tryAcquire") && timed(descriptor));
            case "java/util/concurrent/BlockingQueue" ->
                name.equals("put")
                        || name.equals("take")
                        || ((name.equals("offer") || name.equals("poll")) && timed(descriptor));
            case "java/lang/Process" -> name.equals("waitFor");
            // The production wiring wraps every unit of work in RetryingUnitOfWork, whose backoff sleeps.
            case "com/lightningpom/core/port/UnitOfWork" -> name.equals("run");
            default -> false;
        };
    }

    private static boolean timed(String descriptor) {
        return descriptor.contains("JLjava/util/concurrent/TimeUnit;");
    }

    private static byte[] monitorClass(boolean syncMethod, String owner, String name, String desc, int opcode) {
        return monitorClass(syncMethod, owner, name, desc, opcode, true);
    }

    /**
     * A minimal class whose single method makes one call, inside a monitor or not. The reader visits the
     * instruction stream without verifying it, so the sample needs no stack arguments or frames — only the
     * monitor opcodes and the invoke the reader is meant to judge.
     */
    private static byte[] monitorClass(
            boolean syncMethod, String owner, String name, String desc, int opcode, boolean monitored) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "sample/Shape", null, "java/lang/Object", null);
        int access = Opcodes.ACC_PUBLIC + (syncMethod ? Opcodes.ACC_SYNCHRONIZED : 0);
        MethodVisitor method = writer.visitMethod(access, "call", "()V", null, null);
        method.visitCode();
        boolean block = monitored && !syncMethod;
        if (block) {
            method.visitInsn(Opcodes.ACONST_NULL);
            method.visitInsn(Opcodes.MONITORENTER);
        }
        method.visitMethodInsn(opcode, owner, name, desc, opcode == Opcodes.INVOKEINTERFACE);
        if (block) {
            method.visitInsn(Opcodes.MONITOREXIT);
        }
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * A full gate runs this from the repository root, an isolated run from the archtests module itself,
     * and both must see the same compiled tree. Walking the parent is only correct while this directory is
     * a module: from the root the parent holds sibling projects whose classes are nobody's to judge here.
     */
    private static List<Path> repoRoots() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return List.of(here);
        }
        List<Path> roots = new ArrayList<>();
        roots.add(here);
        if (here.getParent() != null) {
            roots.add(here.getParent());
        }
        return roots.stream().filter(Files::isDirectory).toList();
    }
}
