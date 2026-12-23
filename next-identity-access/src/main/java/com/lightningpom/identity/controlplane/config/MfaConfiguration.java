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
