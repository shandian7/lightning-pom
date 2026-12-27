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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** JDBC persistence for the pipeline aggregate. All multi-row mutations run inside the caller's unit of work. */
public class JdbcPipelineStore extends PipelineStoreSupport implements PipelineStore {

    public JdbcPipelineStore(JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        super(jdbc, vendor, transactionManager);
    }
}
