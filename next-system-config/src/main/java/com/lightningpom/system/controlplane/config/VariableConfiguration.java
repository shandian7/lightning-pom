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
