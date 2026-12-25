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
package com.lightningpom.system.controlplane.config;

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.DeleteTenantVariableUseCase;
import com.lightningpom.core.usecase.ListTenantVariablesUseCase;
import com.lightningpom.core.usecase.SetTenantVariableUseCase;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class VariableConfiguration {

    @Bean
    ListTenantVariablesUseCase listTenantVariablesUseCase(TenantVariableStore store) {
        return new ListTenantVariablesUseCase(store);
    }

    @Bean
    SetTenantVariableUseCase setTenantVariableUseCase(
            TenantVariableStore store, TenantVariableCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new SetTenantVariableUseCase(store, cipher, audit, unitOfWork);
    }

    @Bean
    DeleteTenantVariableUseCase deleteTenantVariableUseCase(
            TenantVariableStore store, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteTenantVariableUseCase(store, audit, unitOfWork);
    }
}
