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
package com.lightningpom.runner;

import com.lightningpom.core.port.BuildDaemon.Output;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

/** The bodies of the drain threads a build child owns: its merged output streams to the transcript and the tail. */
final class BuildDrains {

    private static final System.Logger LOG = System.getLogger(SystemBuildDaemon.class.getName());

    private BuildDrains() {}

    static void cloneOutput(Process process, Output output) {
        try (Reader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[8_192];
            int read;
            while ((read = reader.read(buffer)) >= 0) {
                if (read > 0) {
                    output.line(BuildLogStream.STDOUT, new String(buffer, 0, read));
                }
            }
        } catch (IOException bestEffortFailure) {
            // The clone died mid-read; its exit code below is the answer.

            LOG.log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    static void svnCheckout(Process process, BoundedCapture capture, Output output) {
        try (Reader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[8_192];
            int read;
            while ((read = reader.read(buffer)) >= 0) {
                if (read > 0) {
                    capture.append(buffer, 0, read);
                    output.line(BuildLogStream.STDOUT, new String(buffer, 0, read));
                }
            }
        } catch (IOException bestEffortFailure) {
            // The process died mid-read; the exit code below is the answer.

            LOG.log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    static void svnInfo(Process process, BoundedCapture capture) {
        try (Reader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[8_192];
            int read;
            while ((read = reader.read(buffer)) >= 0) {
                if (read > 0) {
                    capture.append(buffer, 0, read);
                }
            }
        } catch (IOException bestEffortFailure) {
            // The process died mid-read; the exit code below is the answer.

            LOG.log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
