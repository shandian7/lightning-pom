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
package com.lightningpom.identity.controlplane.config;

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.usecase.BeginMfaEnrollmentUseCase;
import com.lightningpom.core.usecase.ConfirmMfaEnrollmentUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class MfaConfiguration {

    @Bean
    BeginMfaEnrollmentUseCase beginMfaEnrollmentUseCase(MfaStore store, MfaSecretCipher cipher, UserStore users) {
        return new BeginMfaEnrollmentUseCase(store, cipher, users);
    }

    @Bean
    ConfirmMfaEnrollmentUseCase confirmMfaEnrollmentUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        return new ConfirmMfaEnrollmentUseCase(store, cipher, audit, unitOfWork, sessions);
    }
}
