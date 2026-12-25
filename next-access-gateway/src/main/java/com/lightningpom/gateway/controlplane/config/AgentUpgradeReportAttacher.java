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
package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import org.springframework.stereotype.Component;

/** Attaches the report inbox after both beans exist, without adding a bean method to a configuration class. */
@Component
public class AgentUpgradeReportAttacher {

    AgentUpgradeReportAttacher(AgentSessionHandler handler, AgentUpgradeReports reports) {
        handler.setUpgradeReports(reports);
    }
}
