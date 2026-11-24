package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.variable.AesGcmTenantVariableCipher;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.DeleteTenantVariableUseCase;
import com.lightningpom.core.usecase.ListTenantVariablesUseCase;
import com.lightningpom.core.usecase.SetTenantVariableUseCase;
import com.lightningpom.core.variable.StoredTenantVariables;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.core.variable.TenantVariableStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Tenant variables (M15-5): the envelope, the run-time resolver and the three console use cases.
 *
 * <p>The resolver is a bean of its own because two very different callers share it - the script run path and
 * the build start - and neither should grow its own reading of the table.
 */
@Configuration(proxyBeanMethods = false)
public class VariableConfiguration {

    @Bean
    TenantVariableCipher tenantVariableCipher(CredentialKeyring keyring) {
        return new AesGcmTenantVariableCipher(keyring);
    }

    @Bean
    TenantVariableResolver tenantVariableResolver(TenantVariableStore store, TenantVariableCipher cipher) {
        return new StoredTenantVariables(store, cipher);
    }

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
