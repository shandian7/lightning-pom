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
package com.lightningpom.audit.controlplane.audit;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchor;
import com.lightningpom.core.audit.AuditAnchorSink;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Anchors on disk, in a directory the database does not own.
 *
 * <p>One file per tenant, one line per anchor, appended and forced to the device before {@link #publish}
 * returns. The format is deliberately plain text - {@code seq<TAB>hash<TAB>epochMillis} under a comment line that
 * says what it is - because the audience for this file is an auditor with a shell and no build of this project,
 * and a format that needs a decoder is a format that gets skipped during an incident.
 *
 * <p>The trust this buys is exactly the separation of the two surfaces. A database administrator who rewrites the
 * chain has the database; unless the anchor directory is also theirs, the rewrite no longer matches the last
 * line here, and {@code AuditAnchorKeeper.verify} says so. It does not defend against someone who owns the host:
 * the same account can edit both. That boundary is stated in the runbook rather than implied away, and moving
 * the directory to a write-once volume or shipping it off-host is what turns this into the stronger claim.
 *
 * <p>Nothing is overwritten. A line that would contradict an earlier one - lower sequence, or a different hash
 * at a sequence already recorded - is refused before it is written, so the log can never be made to agree with a
 * rewrite by appending to it.
 */
public final class FileAuditAnchorLog implements AuditAnchorSink {

    private static final String HEADER = "# lightningpom audit anchor log v1: seq<TAB>hash<TAB>epochMillis";
    private static final String SUFFIX = ".anchor";

    private final Path directory;

    public FileAuditAnchorLog(Path directory) {
        this.directory = directory;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public synchronized void publish(AuditAnchor anchor) {
        Path file = fileFor(anchor.tenant());
        Optional<AuditAnchor> previous = readLatest(file, anchor.tenant());
        if (previous.isPresent()) {
            AuditAnchor last = previous.get();
            if (anchor.seq() < last.seq()) {
                throw new IllegalStateException("refusing to anchor tenant " + anchor.tenant() + " at sequence "
                        + anchor.seq() + " after " + last.seq()
                        + ": a head behind the last witness is a removal, not an anchor");
            }
            if (anchor.seq() == last.seq()) {
                if (!anchor.hash().equals(last.hash())) {
                    throw new IllegalStateException("refusing to anchor tenant " + anchor.tenant() + " at sequence "
                            + anchor.seq() + " with a different hash: the value already recorded is "
                            + last.hash() + " and the chain now says " + anchor.hash());
                }
                return;
            }
        }
        try {
            Files.createDirectories(directory);
            boolean fresh = !Files.exists(file);
            StringBuilder line = new StringBuilder();
            if (fresh) {
                line.append(HEADER).append('\n');
            }
            line.append(anchor.seq())
                    .append('\t')
                    .append(anchor.hash())
                    .append('\t')
                    .append(anchor.publishedAt().toEpochMilli())
                    .append('\n');
            try (var channel = FileChannel.open(
                    file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                channel.write(StandardCharsets.UTF_8.encode(line.toString()));
                // The force is the whole point: a line still sitting in the page cache when the host loses power
                // is an anchor that never existed, and the gap is invisible until someone needs the file.
                channel.force(true);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot append an audit anchor to " + file, e);
        }
    }

    @Override
    public Optional<AuditAnchor> latest(TenantId tenant) {
        return readLatest(fileFor(tenant), tenant);
    }

    private static Optional<AuditAnchor> readLatest(Path file, TenantId tenant) {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int at = lines.size() - 1; at >= 0; at--) {
                String line = lines.get(at).strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                return Optional.of(parse(file, tenant, line));
            }
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the audit anchor log " + file, e);
        }
    }

    /**
     * A line that cannot be read is refused rather than skipped: the newest line is the one the comparison
     * depends on, and a reader that silently fell back to an older one would report "intact" about a file whose
     * tail it could not understand.
     */
    private static AuditAnchor parse(Path file, TenantId tenant, String line) {
        String[] parts = line.split("\t");
        if (parts.length != 3) {
            throw new IllegalStateException(file + " holds an anchor line this reader cannot parse: " + line);
        }
        try {
            return new AuditAnchor(
                    tenant, Long.parseLong(parts[0]), parts[1], Instant.ofEpochMilli(Long.parseLong(parts[2])));
        } catch (NumberFormatException e) {
            throw new IllegalStateException(file + " holds an anchor line with unreadable numbers: " + line, e);
        }
    }

    private Path fileFor(TenantId tenant) {
        // The tenant id is the file name, with anything that is not a plain name character replaced, so a tenant
        // whose text one day carries a separator cannot address a path outside this directory.
        String name = tenant.toString().replaceAll("[^A-Za-z0-9-]", "_") + SUFFIX;
        return directory.resolve(name);
    }
}
