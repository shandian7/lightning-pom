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
package com.lightningpom.agent.exec;

import com.lightningpom.core.security.Digests;
import com.lightningpom.core.support.BestEffort;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandOutputStream;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Output pipes, teardown and capture bookkeeping of {@link CommandRunner}. */
final class CommandRunPipes {

    private final int maxOutputBytes;

    CommandRunPipes(int maxOutputBytes) {
        this.maxOutputBytes = maxOutputBytes;
    }

    void kill(Process process) {
        // A command may spawn children, and a service-style script leaves them behind: killing only the
        // direct child would strand them on the customer's machine, still running and still holding the
        // pipes this runner is about to close. The descendants are collected and destroyed before the
        // child itself, and swept again after the destroy - a second generation forked between the first
        // collection and the death would otherwise be adopted by init and survive it.
        //
        // That second sweep is a best effort, not a guarantee: a grandchild forked after it is adopted by
        // init and outlives everything here. The complete answer is a process group the child owns -
        // start under setsid on POSIX, kill the negative pgid, a Job Object on Windows - with the
        // descendant walk as the fallback; this shape keeps the sweep without asking the deployment for
        // anything the JVM cannot do by itself.
        List<ProcessHandle> first = process.toHandle().descendants().toList();
        for (ProcessHandle descendant : first) {
            descendant.destroyForcibly();
        }
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (ProcessHandle descendant : process.toHandle().descendants().toList()) {
            if (!first.contains(descendant)) {
                descendant.destroyForcibly();
            }
        }
    }

    void closePipes(Process process) {
        BestEffort.close(process.getInputStream(), "command process stdout");
        BestEffort.close(process.getErrorStream(), "command process stderr");
        BestEffort.close(process.getOutputStream(), "command process stdin");
    }

    void awaitReaders(ExecutorService readers) {
        try {
            readers.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    int sized(long bytes) {
        return bytes > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) bytes;
    }

    /**
     * The reader's answer, or the honest admission that it never answered. Every failure path here used to
     * say "empty output" - a zero-byte capture with a real digest of nothing - which reads exactly like a
     * command that printed nothing and is a lie the operator cannot see through. Whatever this method
     * returns, {@code incomplete} is the caller's instruction to say "the end never arrived".
     */
    CommandRunner.Captured join(
            Future<CommandRunner.Captured> future, AtomicReference<CommandRunner.Captured> latest, long deadlineNanos) {
        // A reader that already answered still answers when the budget is spent: get(0) returns a
        // completed future's value instead of throwing, so only a reader that is genuinely still blocked
        // on the pipe is reported as incomplete.
        long remaining = Math.max(0L, deadlineNanos - System.nanoTime());
        try {
            return future.get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unseenOr(latest);
        } catch (ExecutionException | TimeoutException e) {
            return unseenOr(latest);
        }
    }

    /**
     * The join gave up; what the reader had already captured is reported rather than discarded, marked
     * incomplete because its end never arrived. {@code UNSEEN} stands in only when the reader had read
     * nothing at all - an empty capture that says so.
     */
    CommandRunner.Captured unseenOr(AtomicReference<CommandRunner.Captured> latest) {
        CommandRunner.Captured seen = latest.get();
        if (seen == null) {
            return CommandRunner.Captured.UNSEEN;
        }
        return new CommandRunner.Captured(seen.digest(), seen.totalBytes(), seen.truncated(), true);
    }

    CommandRunner.Captured read(
            InputStream stream,
            Consumer<CommandRunner.Captured> progress,
            AtomicBoolean tearingDown,
            Consumer<CommandOutput> output,
            String commandId,
            AtomicLong outputSeq,
            CommandOutputStream outputStream) {
        MessageDigest digest = Digests.newSha256();
        var decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        byte[] buffer = new byte[8_192];
        CharBuffer chars = CharBuffer.allocate(CommandOutput.MAX_TEXT_CHARS * 4);
        long total = 0L;
        long retained = 0L;
        try {
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                total += read;
                if (retained < maxOutputBytes) {
                    int keep = Math.min(read, maxOutputBytes - (int) retained);
                    digest.update(buffer, 0, keep);
                    retained += keep;
                }
                decoder.decode(ByteBuffer.wrap(buffer, 0, read), chars, false);
                chars.flip();
                emit(output, commandId, outputSeq, outputStream, chars);
                chars.clear();
                // Published as it grows, so a join that gives up waiting still reports what was seen.
                // The snapshot is cloned rather than digesting the retained bytes again: memory stays
                // O(1) no matter how much a command prints, and the progress digest still covers
                // exactly the prefix the final result will name.
                progress.accept(capture(digest, total, false));
            }
            decoder.decode(ByteBuffer.allocate(0), chars, true);
            chars.flip();
            emit(output, commandId, outputSeq, outputStream, chars);
        } catch (IOException e) {
            // The stream was ended from outside us - the process died, or this runner closed the pipe
            // after the command had already exited. Whatever was captured stays valid, but the EOF was
            // not the command's own, so its completeness is the caller's to be told about, not assumed.
            return capture(digest, total, true);
        }
        // The loop ended the way a stream ends - but whose end was it? A natural EOF is the command's
        // own; a wake that our teardown's close caused answers with a -1 that looks identical on the
        // platforms where close wakes a reader. Only the command's own end vouches for completeness.
        return capture(digest, total, tearingDown.get());
    }

    void emit(
            Consumer<CommandOutput> output,
            String commandId,
            AtomicLong outputSeq,
            CommandOutputStream stream,
            CharBuffer chars) {
        if (!chars.hasRemaining()) {
            return;
        }
        output.accept(new CommandOutput(commandId, outputSeq.incrementAndGet(), stream, chars.toString(), false));
    }

    /**
     * What the digest holds after the bytes seen so far. The digest itself is cloned for the snapshot,
     * so the caller's copy is independent and the running digest keeps feeding; {@code digest()} on the
     * clone resets only the clone.
     */
    private CommandRunner.Captured capture(MessageDigest digest, long totalBytes, boolean incomplete) {
        MessageDigest snapshot;
        try {
            snapshot = (MessageDigest) digest.clone();
        } catch (CloneNotSupportedException e) {
            // Every JDK provider supports clone(); if one does not, the honest answer is to fail the
            // reader rather than report a digest that covers nothing.
            throw new IllegalStateException("the SHA-256 provider does not support clone()", e);
        }
        return new CommandRunner.Captured(
                OpaqueBytes.of(snapshot.digest()), totalBytes, totalBytes > maxOutputBytes, incomplete);
    }

    /**
     * What one reader made of one stream. {@code truncated} is the cap's own fact; {@code incomplete} is
     * the join's - the stream never showed an EOF inside the deadline, so even the bytes that did land
     * cannot be vouched for as the whole of what the command wrote.
     */
}
