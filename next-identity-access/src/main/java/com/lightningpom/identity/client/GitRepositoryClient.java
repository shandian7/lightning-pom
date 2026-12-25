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
package com.lightningpom.identity.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.UUID;

/**
 * The build's git repositories, as the pipeline-build service owns them.
 *
 * <p>Every read and write crosses here: the rows and the credential envelope live in the owning service,
 * so the console's door in identity asks rather than reaching into the table.
 */
public interface GitRepositoryClient {

    /** One page of the tenant's repositories, without reading any credential back. */
    PageResult<GitRepository> pageGitRepositories(Principal caller, TenantId tenant, PageRequest request);

    /** Creates one repository and answers with the row the owning service stored. */
    GitRepository createGitRepository(
            Principal caller,
            TenantId tenant,
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth,
            Instant now);

    /** Removes one repository; the answer says whether there was one to remove. */
    void deleteGitRepository(Principal caller, TenantId tenant, UUID repositoryId, Instant now);
}
