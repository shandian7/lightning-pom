package com.lightningpom.pipeline.controlplane.config;

import com.lightningpom.core.pipeline.PipelineFeatures;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
public class PipelineConfiguration {

    @Bean
    PipelineFeatures pipelineFeatures(Environment environment) {
        return new PipelineFeatures(
                enabled(environment, "orchestration"),
                enabled(environment, "dag"),
                enabled(environment, "joins"),
                enabled(environment, "conditions"),
                enabled(environment, "matrix"),
                enabled(environment, "loops"),
                enabled(environment, "subpipelines"),
                enabled(environment, "chains"),
                enabled(environment, "cross-tenant"),
                enabled(environment, "cross-tenant.templates"),
                enabled(environment, "graph-editor"));
    }

    private static boolean enabled(Environment environment, String capability) {
        return Boolean.parseBoolean(
                environment.getProperty("lightningpom.pipeline." + capability + ".enabled", "false"));
    }
}
