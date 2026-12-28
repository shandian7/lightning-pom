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
package com.lightningpom.system.controlplane.upgrade;

import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseInfo;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Releases read from the deployment's own {@code upgrades/} directory - the air-gapped channel.
 *
 * <p>The directory is the air-gapped channel: an install that has no network still has a source - the
 * operator drops a signed package in, and "check for updates" finds it. The signature is read beside the
 * package ({@code <name>.sig}) and carried, never verified here - the executor that installs it is the only
 * place trust is decided.
 */
public final class LocalReleaseChannel implements ReleaseChannel {

    private static final String PLATFORM_PREFIX = "lightningpom-control-plane-";
    private static final String AGENT_PREFIX = "lightningpom-agent-";
    private static final String RUNNER_PREFIX = "lightningpom-runner-";

    private final Path directory;

    public LocalReleaseChannel(Path directory) {
        this.directory = directory;
    }

    @Override
    public Optional<ReleaseInfo> latest(String component) {
        return all(component).stream().max((left, right) -> compareVersions(left.version(), right.version()));
    }

    @Override
    public Optional<ReleaseInfo> byVersion(String component, String version) {
        return all(component).stream()
                .filter(info -> version.equals(info.version()))
                .findFirst();
    }

    private List<ReleaseInfo> all(String component) {
        Pattern pattern = pattern(component);
        if (pattern == null || !Files.isDirectory(directory)) {
            return List.of();
        }
        List<ReleaseInfo> found = new ArrayList<>();
        try (var entries = Files.list(directory)) {
            for (Path file : entries.filter(Files::isRegularFile).toList()) {
                Path fileName = file.getFileName();
                if (fileName == null) {
                    continue;
                }
                String name = fileName.toString();
                Matcher matcher = pattern.matcher(name);
                if (!matcher.matches()) {
                    continue;
                }
                Path signature = directory.resolve(name + ".sig");
                try {
                    found.add(new ReleaseInfo(
                            component,
                            matcher.group(1),
                            name,
                            sha256(file),
                            Files.size(file),
                            Files.isRegularFile(signature) ? readSignature(signature) : "",
                            file.toUri().toString(),
                            "",
                            Files.getLastModifiedTime(file).toInstant()));
                } catch (IOException bestEffortFailure) {
                    // A package that cannot be read is not a release this channel can offer.

                    System.getLogger(LocalReleaseChannel.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            }
        } catch (IOException _) {
            return List.of();
        }
        return found;
    }

    private static Pattern pattern(String component) {
        String prefix = switch (component) {
            case "platform" -> PLATFORM_PREFIX;
            case "agent" -> AGENT_PREFIX;
            case "runner" -> RUNNER_PREFIX;
            default -> null;
        };
        return prefix == null ? null : Pattern.compile(Pattern.quote(prefix) + "(.+)\\.tar\\.gz");
    }

    /** Sorts by numeric dotted version; a non-numeric segment sorts last rather than throwing. */
    private static int compareVersions(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        for (int index = 0; index < Math.min(a.length, b.length); index++) {
            int comparison = Integer.compare(numeric(a[index]), numeric(b[index]));
            if (comparison != 0) {
                return comparison;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    private static int numeric(String part) {
        try {
            return Integer.parseInt(part);
        } catch (NumberFormatException _) {
            return Integer.MAX_VALUE;
        }
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException noSha) {
            throw new IOException("SHA-256 is unavailable", noSha);
        }
    }

    private static String readSignature(Path file) throws IOException {
        return Files.readString(file).trim();
    }
}
