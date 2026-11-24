package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.security.AesGcmMfaSecretCipher;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.usecase.BeginMfaEnrollmentUseCase;
import com.lightningpom.core.usecase.ConfirmMfaEnrollmentUseCase;
import com.lightningpom.core.usecase.DisableMfaUseCase;
import com.lightningpom.core.usecase.MfaStatusUseCase;
import com.lightningpom.core.usecase.ResetMemberMfaUseCase;
import com.lightningpom.core.usecase.VerifyMfaLoginUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The second factor's wiring: the cipher, the live status read, and the use cases behind the five routes.
 *
 * <p>The key is read from {@code LIGHTNINGPOM_MFA_KEY} (relaxed to {@code lightningpom.mfa.key}) and is never generated
 * automatically. Unlike the asset credential key, there is no standalone fallback file: a TOTP secret that lands
 * in a table the same deployment can always reopen is not a second factor if the box is lost, and a secret key
 * created on the fly would make "which key sealed this row" depend on which machine booted first.
 */
@Configuration(proxyBeanMethods = false)
public class MfaConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MfaConfiguration.class);

    @Bean
    MfaSecretCipher mfaSecretCipher(@Value("${lightningpom.mfa.key:}") String base64Key) {
        AesGcmMfaSecretCipher cipher = new AesGcmMfaSecretCipher(base64Key);
        if (!cipher.available()) {
            log.error(
                    "MFA is not usable on this deployment: {}. Sign-in for an account without a second factor"
                            + " still works, but OWNER/OPERATOR enrollment and every enrolled account will be refused"
                            + " with MFA_UNAVAILABLE until the key is set.",
                    cipher.problem());
        }
        return cipher;
    }

    /**
     * The enforcement switch is a test seam, and the log says so at ERROR when it is off: with it off an OWNER who
     * never enrolled signs in with a password alone and nothing else in the product complains. The property stays
     * because the tests need it, but a deployment that sets it will find the sentence in its own log rather than in
     * a document nobody read.
     */
    @Bean
    MfaStatusUseCase mfaStatusUseCase(
            MfaStore store, @Value("${lightningpom.mfa.enforce-required-roles:true}") boolean enforceRequiredRoles) {
        if (!enforceRequiredRoles) {
            log.error("MFA enforcement is DISABLED (lightningpom.mfa.enforce-required-roles=false): OWNER and OPERATOR"
                    + " accounts without a second factor will sign in with a password alone. This switch exists for"
                    + " tests; do not set it on a deployment.");
        }
        return new MfaStatusUseCase(store, enforceRequiredRoles);
    }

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

    @Bean
    DisableMfaUseCase disableMfaUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            UserStore users) {
        return new DisableMfaUseCase(store, cipher, audit, unitOfWork, sessions, users);
    }

    @Bean
    ResetMemberMfaUseCase resetMemberMfaUseCase(
            UserStore users, MfaStore store, AuditRecorder audit, UnitOfWork unitOfWork, SessionRegistry sessions) {
        return new ResetMemberMfaUseCase(users, store, audit, unitOfWork, sessions);
    }

    @Bean
    VerifyMfaLoginUseCase verifyMfaLoginUseCase(MfaStore store, MfaSecretCipher cipher) {
        return new VerifyMfaLoginUseCase(store, cipher);
    }
}
