package com.lightningpom.gateway.config;

import com.lightningpom.gateway.session.GatewayReadOnlySessionRepository;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;

/**
 * Turns this process's shared session store into a read-only view of identity's rows.
 *
 * <p>Wrapped after initialization rather than replaced at definition so the store keeps every capability it has -
 * schema, serializer, index - and only its {@code save} is withdrawn. See
 * {@link GatewayReadOnlySessionRepository} for why an edge that answers from the shared session must not rewrite it.
 */
@Configuration(proxyBeanMethods = false)
public class GatewaySessionStoreConfiguration {

    @Bean
    static BeanPostProcessor readOnlySharedSessionRepository() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof JdbcIndexedSessionRepository repository) {
                    return new GatewayReadOnlySessionRepository(repository);
                }
                return bean;
            }
        };
    }
}
