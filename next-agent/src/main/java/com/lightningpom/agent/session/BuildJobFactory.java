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
package com.lightningpom.agent.session;

import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.build.SvnBuildJob;
import com.lightningpom.core.build.SvnInfoJob;
import com.lightningpom.protocol.BuildAuth;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;

/**
 * Turns one open frame into the job the daemon runs. The three shapes differ only in what they name - branch
 * or revision, shell or container - and the credential reads are shared: a null auth means no override, never
 * an empty one.
 */
final class BuildJobFactory {

    private BuildJobFactory() {}

    static BuildJob git(BuildOpen open) {
        return new BuildJob(
                open.configId(),
                open.buildNo(),
                open.repositoryUrl(),
                open.branch(),
                username(open.auth()),
                password(open.auth()),
                privateKey(open.auth()),
                open.buildCommand(),
                open.timeoutMillis(),
                open.expectedCommit(),
                open.artifactPaths(),
                open.retentionDays());
    }

    static BuildJob docker(DockerBuildOpen open) {
        return new BuildJob(
                open.configId(),
                open.buildNo(),
                open.repositoryUrl(),
                open.branch(),
                username(open.auth()),
                password(open.auth()),
                privateKey(open.auth()),
                null,
                new BuildJob.DockerBuild(
                        open.dockerfile(),
                        open.imageTag(),
                        open.pushRegistryHost(),
                        open.pushAuth() == null ? null : open.pushAuth().username(),
                        open.pushAuth() == null ? null : open.pushAuth().secret()),
                open.timeoutMillis(),
                open.expectedCommit(),
                open.artifactPaths(),
                open.retentionDays());
    }

    static SvnBuildJob svn(SvnBuildOpen open) {
        return new SvnBuildJob(
                open.configId(),
                open.buildNo(),
                open.repositoryUrl(),
                open.revision(),
                username(open.auth()),
                password(open.auth()),
                privateKey(open.auth()),
                open.buildCommand(),
                open.timeoutMillis(),
                open.expectedRevision(),
                open.artifactPaths(),
                open.retentionDays(),
                open.depth(),
                open.trustAnchor());
    }

    static SvnInfoJob info(SvnInfoRequest request) {
        return new SvnInfoJob(
                request.repositoryUrl(),
                request.revision(),
                request.auth() == null ? null : request.auth().username(),
                request.auth() == null ? null : request.auth().password(),
                request.auth() == null ? null : request.auth().privateKey(),
                request.trustAnchor(),
                request.timeoutMillis());
    }

    private static String username(BuildAuth auth) {
        return auth == null ? null : auth.username();
    }

    private static String password(BuildAuth auth) {
        return auth == null ? null : auth.password();
    }

    private static String privateKey(BuildAuth auth) {
        return auth == null ? null : auth.privateKey();
    }
}
