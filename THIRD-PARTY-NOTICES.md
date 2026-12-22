# Third-Party Notices

LightningPom is distributed under the Apache License, Version 2.0. This file lists the
third-party components bundled with a distribution and the licenses they carry.

Generated from the dependency manifests:

```bash
# Java dependencies (aggregated across all modules; -Pcluster includes the cluster profile,
# test/provided scopes excluded because they are not bundled)
./mvnw -B -ntp -Pcluster org.codehaus.mojo:license-maven-plugin:2.4.0:aggregate-download-licenses -Dlicense.excludedScopes=test,provided
# Console dependencies
cd ui && pnpm licenses list --json
```

> If you redistribute LightningPom, keep this file and the license texts of the bundled
> components with your distribution. This file is informational and does not change the
> terms of the Apache License, Version 2.0.

## License summary

| License | Components |
|---|---|
| `Apache-2.0` | 160 |
| `MIT` | 154 |
| `BSD-3-Clause` | 3 |
| `BSD-2-Clause` | 2 |
| `EPL-2.0` | 3 |
| `EPL-2.0, LGPL-2.1-only` | 2 |
| `ISC` | 2 |
| `MIT OR Apache-2.0` | 2 |
| `MPL-2.0` | 2 |
| `0BSD` | 1 |
| `Apache-2.0, LGPL-2.1-or-later` | 1 |
| `BSD-2-Clause, CC0-1.0` | 1 |
| `BlueOak-1.0.0` | 1 |
| `Bouncy Castle License` | 1 |
| `EPL-2.0, GPL-2.0-with-classpath-exception` | 1 |
| `GPL-2.0-with-classpath-exception` | 1 |
| **Total** | **337** |

## Java dependencies (164)

| Component | Version | License |
|---|---|---|
| `ch.qos.logback:logback-classic` | 1.5.38 | `EPL-2.0, LGPL-2.1-only` |
| `ch.qos.logback:logback-core` | 1.5.38 | `EPL-2.0, LGPL-2.1-only` |
| `com.alibaba.cloud:spring-alibaba-nacos-config` | 2025.1.0.0 | `Apache-2.0` |
| `com.alibaba.cloud:spring-cloud-alibaba-commons` | 2025.1.0.0 | `Apache-2.0` |
| `com.alibaba.cloud:spring-cloud-alibaba-sentinel-datasource` | 2025.1.0.0 | `Apache-2.0` |
| `com.alibaba.cloud:spring-cloud-circuitbreaker-sentinel` | 2025.1.0.0 | `Apache-2.0` |
| `com.alibaba.cloud:spring-cloud-starter-alibaba-nacos-config` | 2025.1.0.0 | `Apache-2.0` |
| `com.alibaba.cloud:spring-cloud-starter-alibaba-sentinel` | 2025.1.0.0 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-annotation-aspectj` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-cluster-client-default` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-cluster-common-default` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-cluster-server-default` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-core` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-datasource-extension` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-parameter-flow-control` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-reactor-adapter` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-spring-webflux-adapter` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-spring-webmvc-v6x-adapter` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-transport-common` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-transport-simple-http` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.csp:sentinel-web-adapter-common` | 1.8.9 | `Apache-2.0` |
| `com.alibaba.fastjson2:fastjson2` | 2.0.58 | `Apache-2.0` |
| `com.alibaba.fastjson2:fastjson2-extension` | 2.0.58 | `Apache-2.0` |
| `com.alibaba.nacos:logback-adapter` | 1.1.4 | `Apache-2.0` |
| `com.alibaba.nacos:nacos-auth-plugin` | 3.1.1 | `Apache-2.0` |
| `com.alibaba.nacos:nacos-client` | 3.1.1 | `Apache-2.0` |
| `com.alibaba.nacos:nacos-client-basic` | 3.1.1 | `Apache-2.0` |
| `com.alibaba.nacos:nacos-encryption-plugin` | 3.1.1 | `Apache-2.0` |
| `com.alibaba.nacos:nacos-log4j2-adapter` | 3.1.1 | `Apache-2.0` |
| `com.alibaba.nacos:nacos-logback-adapter-12` | 3.1.1 | `Apache-2.0` |
| `com.alibaba:fastjson` | 2.0.58 | `Apache-2.0` |
| `com.fasterxml.jackson.core:jackson-annotations` | 2.21 | `Apache-2.0` |
| `com.fasterxml.jackson.core:jackson-core` | 2.21.8 | `Apache-2.0` |
| `com.fasterxml.jackson.core:jackson-databind` | 2.21.8 | `Apache-2.0` |
| `com.github.docker-java:docker-java-api` | 3.7.1 | `Apache-2.0` |
| `com.github.docker-java:docker-java-core` | 3.7.1 | `Apache-2.0` |
| `com.github.docker-java:docker-java-transport` | 3.7.1 | `Apache-2.0` |
| `com.github.docker-java:docker-java-transport-httpclient5` | 3.7.1 | `Apache-2.0` |
| `com.google.errorprone:error_prone_annotations` | 2.52.0 | `Apache-2.0` |
| `com.google.guava:failureaccess` | 1.0.3 | `Apache-2.0` |
| `com.google.guava:guava` | 33.8.0-jre | `Apache-2.0` |
| `com.google.guava:listenablefuture` | 9999.0-empty-to-avoid-conflict-with-guava | `Apache-2.0` |
| `com.google.j2objc:j2objc-annotations` | 3.1 | `Apache-2.0` |
| `com.googlecode.concurrentlinkedhashmap:concurrentlinkedhashmap-lru` | 1.4.2 | `Apache-2.0` |
| `com.lightningpom:next-access-gateway` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-agent` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-aigc` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-asset-operations` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-audit-service` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-cloud-alibaba` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-common` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-identity-access` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-observability` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-pipeline-build` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-platform-starter` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-runner` | 1.0.0 | `Apache-2.0` |
| `com.lightningpom:next-system-config` | 1.0.0 | `Apache-2.0` |
| `com.mysql:mysql-connector-j` | 26.10.0 | `GPL-2.0-with-classpath-exception` |
| `com.zaxxer:HikariCP` | 7.0.2 | `Apache-2.0` |
| `commons-codec:commons-codec` | 1.21.0 | `Apache-2.0` |
| `commons-io:commons-io` | 2.22.0 | `Apache-2.0` |
| `commons-logging:commons-logging` | 1.4.0 | `Apache-2.0` |
| `io.micrometer:micrometer-commons` | 1.17.3 | `Apache-2.0` |
| `io.micrometer:micrometer-core` | 1.17.3 | `Apache-2.0` |
| `io.micrometer:micrometer-jakarta9` | 1.17.3 | `Apache-2.0` |
| `io.micrometer:micrometer-observation` | 1.17.3 | `Apache-2.0` |
| `io.micrometer:micrometer-registry-prometheus` | 1.17.3 | `Apache-2.0` |
| `io.netty:netty-buffer` | 4.2.20.Final | `Apache-2.0` |
| `io.netty:netty-codec-base` | 4.2.20.Final | `Apache-2.0` |
| `io.netty:netty-common` | 4.2.20.Final | `Apache-2.0` |
| `io.netty:netty-handler` | 4.2.20.Final | `Apache-2.0` |
| `io.netty:netty-resolver` | 4.2.20.Final | `Apache-2.0` |
| `io.netty:netty-transport` | 4.2.20.Final | `Apache-2.0` |
| `io.netty:netty-transport-native-unix-common` | 4.2.20.Final | `Apache-2.0` |
| `io.prometheus:prometheus-metrics-config` | 1.7.0 | `Apache-2.0` |
| `io.prometheus:prometheus-metrics-core` | 1.7.0 | `Apache-2.0` |
| `io.prometheus:prometheus-metrics-exposition-formats` | 1.7.0 | `Apache-2.0` |
| `io.prometheus:prometheus-metrics-exposition-textformats` | 1.7.0 | `Apache-2.0` |
| `io.prometheus:prometheus-metrics-model` | 1.7.0 | `Apache-2.0` |
| `io.prometheus:prometheus-metrics-tracer-common` | 1.7.0 | `Apache-2.0` |
| `io.prometheus:simpleclient` | 0.16.0 | `Apache-2.0` |
| `io.prometheus:simpleclient_tracer_common` | 0.16.0 | `Apache-2.0` |
| `io.prometheus:simpleclient_tracer_otel` | 0.16.0 | `Apache-2.0` |
| `io.prometheus:simpleclient_tracer_otel_agent` | 0.16.0 | `Apache-2.0` |
| `jakarta.annotation:jakarta.annotation-api` | 3.0.0 | `EPL-2.0, GPL-2.0-with-classpath-exception` |
| `net.java.dev.jna:jna` | 5.19.1 | `Apache-2.0, LGPL-2.1-or-later` |
| `org.apache.commons:commons-compress` | 1.28.0 | `Apache-2.0` |
| `org.apache.commons:commons-lang3` | 3.20.0 | `Apache-2.0` |
| `org.apache.httpcomponents.client5:httpclient5` | 5.6.5 | `Apache-2.0` |
| `org.apache.httpcomponents.core5:httpcore5` | 5.4.4 | `Apache-2.0` |
| `org.apache.httpcomponents.core5:httpcore5-h2` | 5.4.4 | `Apache-2.0` |
| `org.apache.logging.log4j:log4j-api` | 2.25.5 | `Apache-2.0` |
| `org.apache.logging.log4j:log4j-to-slf4j` | 2.25.5 | `Apache-2.0` |
| `org.apache.sshd:sshd-common` | 2.20.1 | `Apache-2.0` |
| `org.apache.sshd:sshd-core` | 2.20.1 | `Apache-2.0` |
| `org.apache.sshd:sshd-sftp` | 2.20.1 | `Apache-2.0` |
| `org.apache.tomcat.embed:tomcat-embed-core` | 11.0.27 | `Apache-2.0` |
| `org.apache.tomcat.embed:tomcat-embed-el` | 11.0.27 | `Apache-2.0` |
| `org.apache.tomcat.embed:tomcat-embed-websocket` | 11.0.27 | `Apache-2.0` |
| `org.apiguardian:apiguardian-api` | 1.1.2 | `Apache-2.0` |
| `org.aspectj:aspectjweaver` | 1.9.27 | `EPL-2.0` |
| `org.bouncycastle:bcprov-jdk18on` | 1.87 | `Bouncy Castle License` |
| `org.flywaydb:flyway-core` | 12.4.0 | `Apache-2.0` |
| `org.flywaydb:flyway-mysql` | 12.4.0 | `Apache-2.0` |
| `org.hdrhistogram:HdrHistogram` | 2.2.2 | `BSD-2-Clause, CC0-1.0` |
| `org.jspecify:jspecify` | 1.0.1 | `Apache-2.0` |
| `org.junit.jupiter:junit-jupiter-api` | 6.0.3 | `EPL-2.0` |
| `org.junit.platform:junit-platform-commons` | 6.0.3 | `EPL-2.0` |
| `org.opentest4j:opentest4j` | 1.3.0 | `Apache-2.0` |
| `org.slf4j:jul-to-slf4j` | 2.0.20 | `MIT` |
| `org.slf4j:slf4j-api` | 2.0.20 | `MIT` |
| `org.springframework.boot:spring-boot` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-actuator` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-actuator-autoconfigure` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-autoconfigure` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-health` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-http-converter` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-jackson` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-jdbc` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-micrometer-metrics` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-micrometer-observation` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-persistence` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-security` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-servlet` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-session` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-session-jdbc` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-sql` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-actuator` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-jackson` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-jdbc` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-logging` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-micrometer-metrics` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-security` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-session-jdbc` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-tomcat` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-tomcat-runtime` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-web` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-webmvc` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-starter-websocket` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-tomcat` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-transaction` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-web-server` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-webmvc` | 4.1.3 | `Apache-2.0` |
| `org.springframework.boot:spring-boot-websocket` | 4.1.3 | `Apache-2.0` |
| `org.springframework.cloud:spring-cloud-commons` | 5.0.5 | `Apache-2.0` |
| `org.springframework.cloud:spring-cloud-context` | 5.0.5 | `Apache-2.0` |
| `org.springframework.security:spring-security-config` | 7.1.3 | `Apache-2.0` |
| `org.springframework.security:spring-security-core` | 7.1.3 | `Apache-2.0` |
| `org.springframework.security:spring-security-crypto` | 7.1.3 | `Apache-2.0` |
| `org.springframework.security:spring-security-web` | 7.1.3 | `Apache-2.0` |
| `org.springframework.session:spring-session-core` | 4.1.2 | `Apache-2.0` |
| `org.springframework.session:spring-session-jdbc` | 4.1.2 | `Apache-2.0` |
| `org.springframework:spring-aop` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-beans` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-context` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-core` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-expression` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-jdbc` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-messaging` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-tx` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-web` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-webmvc` | 7.0.11 | `Apache-2.0` |
| `org.springframework:spring-websocket` | 7.0.11 | `Apache-2.0` |
| `org.yaml:snakeyaml` | 2.6 | `Apache-2.0` |
| `tools.jackson.core:jackson-core` | 3.1.8 | `Apache-2.0` |
| `tools.jackson.core:jackson-databind` | 3.1.8 | `Apache-2.0` |

## Console dependencies (173)

| Package | Version | License |
|---|---|---|
| `@ant-design/colors` | 8.0.1 | `MIT` |
| `@ant-design/cssinjs` | 2.1.2 | `MIT` |
| `@ant-design/cssinjs-utils` | 2.1.2 | `MIT` |
| `@ant-design/fast-color` | 3.0.1 | `MIT` |
| `@ant-design/icons` | 6.3.4 | `MIT` |
| `@ant-design/icons-svg` | 4.6.0 | `MIT` |
| `@ant-design/react-slick` | 2.0.0 | `MIT` |
| `@babel/code-frame` | 7.29.7 | `MIT` |
| `@babel/helper-string-parser` | 7.29.14 | `MIT` |
| `@babel/helper-validator-identifier` | 7.29.7 | `MIT` |
| `@babel/parser` | 7.29.14 | `MIT` |
| `@babel/runtime` | 7.29.13, 8.1.0 | `MIT` |
| `@babel/types` | 7.29.14 | `MIT` |
| `@bcoe/v8-coverage` | 1.0.2 | `MIT` |
| `@biomejs/biome` | 2.6.6 | `MIT OR Apache-2.0` |
| `@biomejs/cli-darwin-arm64` | 2.6.6 | `MIT OR Apache-2.0` |
| `@emotion/hash` | 0.8.0 | `MIT` |
| `@emotion/unitless` | 0.7.5 | `MIT` |
| `@exodus/bytes` | 1.16.0 | `MIT` |
| `@jridgewell/resolve-uri` | 3.1.2 | `MIT` |
| `@jridgewell/sourcemap-codec` | 1.6.0 | `MIT` |
| `@jridgewell/trace-mapping` | 0.3.31 | `MIT` |
| `@oxc-project/types` | 0.156.0 | `MIT` |
| `@rc-component/async-validator` | 6.0.0 | `MIT` |
| `@rc-component/cascader` | 1.26.0 | `MIT` |
| `@rc-component/checkbox` | 2.0.0 | `MIT` |
| `@rc-component/collapse` | 1.3.0 | `MIT` |
| `@rc-component/color-picker` | 3.1.1 | `MIT` |
| `@rc-component/context` | 2.0.2 | `MIT` |
| `@rc-component/dialog` | 1.10.0 | `MIT` |
| `@rc-component/drawer` | 1.4.2 | `MIT` |
| `@rc-component/dropdown` | 2.0.1 | `MIT` |
| `@rc-component/form` | 1.8.6 | `MIT` |
| `@rc-component/image` | 1.10.0 | `MIT` |
| `@rc-component/input` | 1.4.1 | `MIT` |
| `@rc-component/input-number` | 1.8.0 | `MIT` |
| `@rc-component/listy` | 1.4.0 | `MIT` |
| `@rc-component/mentions` | 1.14.1 | `MIT` |
| `@rc-component/menu` | 1.6.1 | `MIT` |
| `@rc-component/mini-decimal` | 1.1.4 | `MIT` |
| `@rc-component/motion` | 1.3.3 | `MIT` |
| `@rc-component/mutate-observer` | 2.0.1 | `MIT` |
| `@rc-component/notification` | 2.1.1 | `MIT` |
| `@rc-component/overflow` | 1.0.1 | `MIT` |
| `@rc-component/pagination` | 1.7.0 | `MIT` |
| `@rc-component/picker` | 1.17.0 | `MIT` |
| `@rc-component/portal` | 2.2.1 | `MIT` |
| `@rc-component/progress` | 1.1.0 | `MIT` |
| `@rc-component/qrcode` | 2.0.0 | `MIT` |
| `@rc-component/rate` | 1.0.1 | `MIT` |
| `@rc-component/resize-observer` | 1.1.2 | `MIT` |
| `@rc-component/segmented` | 1.4.0 | `MIT` |
| `@rc-component/select` | 1.12.0 | `MIT` |
| `@rc-component/slider` | 1.2.1 | `MIT` |
| `@rc-component/steps` | 1.2.3 | `MIT` |
| `@rc-component/switch` | 1.0.3 | `MIT` |
| `@rc-component/table` | 1.12.0 | `MIT` |
| `@rc-component/tabs` | 2.0.0 | `MIT` |
| `@rc-component/tooltip` | 1.5.2 | `MIT` |
| `@rc-component/tour` | 2.4.0 | `MIT` |
| `@rc-component/tree` | 1.5.3 | `MIT` |
| `@rc-component/tree-select` | 1.19.0 | `MIT` |
| `@rc-component/trigger` | 3.10.1 | `MIT` |
| `@rc-component/upload` | 1.1.1 | `MIT` |
| `@rc-component/util` | 1.14.1 | `MIT` |
| `@rc-component/virtual-list` | 1.6.0 | `MIT` |
| `@rolldown/binding-darwin-arm64` | 1.2.16 | `MIT` |
| `@rolldown/pluginutils` | 1.0.1 | `MIT` |
| `@testing-library/dom` | 10.4.2 | `MIT` |
| `@testing-library/react` | 16.3.3 | `MIT` |
| `@testing-library/user-event` | 14.6.8 | `MIT` |
| `@types/aria-query` | 5.0.4 | `MIT` |
| `@types/chai` | 5.2.3 | `MIT` |
| `@types/deep-eql` | 4.0.2 | `MIT` |
| `@types/estree` | 1.0.10 | `MIT` |
| `@types/node` | 25.9.9 | `MIT` |
| `@types/react` | 19.3.0 | `MIT` |
| `@types/react-dom` | 19.3.0 | `MIT` |
| `@typescript/typescript-darwin-arm64` | 7.0.2 | `Apache-2.0` |
| `@vitejs/plugin-react` | 6.2.1 | `MIT` |
| `@vitest/coverage-v8` | 5.1.0 | `MIT` |
| `@vitest/istanbul-lib-coverage` | 2.1.0 | `MIT` |
| `@vitest/istanbul-lib-report` | 2.1.0 | `MIT` |
| `@vitest/mocker` | 5.1.0 | `MIT` |
| `@vitest/spy` | 5.1.0 | `MIT` |
| `@xterm/addon-fit` | 0.11.0 | `MIT` |
| `@xterm/xterm` | 6.0.0 | `MIT` |
| `ansi-regex` | 5.0.1 | `MIT` |
| `ansi-styles` | 5.2.0 | `MIT` |
| `antd` | 6.7.0 | `MIT` |
| `aria-query` | 5.3.0 | `Apache-2.0` |
| `assertion-error` | 2.0.1 | `MIT` |
| `ast-v8-to-istanbul` | 1.0.8 | `MIT` |
| `bcp-47` | 2.1.2 | `MIT` |
| `bcp-47-match` | 2.0.3 | `MIT` |
| `chai` | 6.3.0 | `MIT` |
| `clsx` | 2.1.1 | `MIT` |
| `compute-scroll-into-view` | 3.1.1 | `MIT` |
| `csstype` | 3.2.3 | `MIT` |
| `data-urls` | 8.0.0 | `MIT` |
| `dayjs` | 1.11.23 | `MIT` |
| `decimal.js` | 10.6.0 | `MIT` |
| `dequal` | 2.0.3 | `MIT` |
| `detect-libc` | 2.1.2 | `Apache-2.0` |
| `dom-accessibility-api` | 0.5.16 | `MIT` |
| `echarts` | 6.1.0 | `Apache-2.0` |
| `entities` | 9.0.0 | `BSD-2-Clause` |
| `es-module-lexer` | 2.3.2 | `MIT` |
| `estree-walker` | 3.0.3 | `MIT` |
| `expect-type` | 1.4.0 | `Apache-2.0` |
| `fdir` | 6.5.0 | `MIT` |
| `fsevents` | 2.3.3 | `MIT` |
| `html-encoding-sniffer` | 7.0.0 | `MIT` |
| `is-alphabetical` | 2.0.1 | `MIT` |
| `is-alphanumerical` | 2.0.1 | `MIT` |
| `is-decimal` | 2.0.1 | `MIT` |
| `is-mobile` | 5.0.0 | `MIT` |
| `is-potential-custom-element-name` | 1.0.1 | `MIT` |
| `js-tokens` | 4.0.0, 10.0.0 | `MIT` |
| `jscpd` | 5.4.3 | `MIT` |
| `jscpd-darwin-arm64` | 5.4.3 | `MIT` |
| `jsdom` | 31.0.0 | `MIT` |
| `json2mq` | 0.2.0 | `MIT` |
| `lightningcss` | 1.33.0 | `MPL-2.0` |
| `lightningcss-darwin-arm64` | 1.33.0 | `MPL-2.0` |
| `lru-cache` | 11.5.3 | `BlueOak-1.0.0` |
| `lz-string` | 1.5.0 | `MIT` |
| `magic-string` | 1.4.5 | `MIT` |
| `magicast` | 0.5.5 | `MIT` |
| `nanoid` | 3.3.20 | `MIT` |
| `obug` | 3.0.0 | `MIT` |
| `parse5` | 8.1.1 | `MIT` |
| `parse5-parser-stream` | 8.1.1 | `MIT` |
| `picocolors` | 1.1.1 | `ISC` |
| `picomatch` | 4.0.7 | `MIT` |
| `playwright-core` | 1.65.0 | `Apache-2.0` |
| `postcss` | 8.5.32 | `MIT` |
| `pretty-format` | 27.5.1 | `MIT` |
| `punycode` | 2.3.1 | `MIT` |
| `react` | 19.3.1 | `MIT` |
| `react-dom` | 19.3.1 | `MIT` |
| `react-is` | 17.0.2, 19.3.1 | `MIT` |
| `rolldown` | 1.2.16 | `MIT` |
| `saxes` | 6.0.0 | `ISC` |
| `scheduler` | 0.28.0 | `MIT` |
| `scroll-into-view-if-needed` | 3.1.0 | `MIT` |
| `source-map-js` | 1.2.2 | `BSD-3-Clause` |
| `std-env` | 4.3.0 | `MIT` |
| `string-convert` | 0.2.1 | `MIT` |
| `stylis` | 4.4.0 | `MIT` |
| `throttle-debounce` | 5.0.2 | `MIT` |
| `tinybench` | 6.2.3 | `MIT` |
| `tinyexec` | 1.3.1 | `MIT` |
| `tinyglobby` | 0.2.17 | `MIT` |
| `tinyrainbow` | 3.2.0 | `MIT` |
| `tldts` | 7.4.19 | `MIT` |
| `tldts-core` | 7.4.20 | `MIT` |
| `tough-cookie` | 6.1.0 | `BSD-3-Clause` |
| `tr46` | 7.0.0 | `MIT` |
| `tslib` | 2.3.0 | `0BSD` |
| `typescript` | 7.0.2 | `Apache-2.0` |
| `undici` | 8.12.4 | `MIT` |
| `undici-types` | 7.24.6 | `MIT` |
| `vite` | 8.3.6 | `MIT` |
| `vitest` | 5.1.0 | `MIT` |
| `w3c-xmlserializer` | 6.0.0 | `MIT` |
| `webidl-conversions` | 8.0.1 | `BSD-2-Clause` |
| `whatwg-mimetype` | 5.0.0 | `MIT` |
| `whatwg-url` | 17.3.0 | `MIT` |
| `why-is-node-running` | 3.2.1 | `MIT` |
| `xml-name-validator` | 5.0.0 | `Apache-2.0` |
| `xmlchars` | 2.2.0 | `MIT` |
| `zrender` | 6.1.0 | `BSD-3-Clause` |

## Notes on specific components

- **`com.mysql:mysql-connector-j` — GPL-2.0-with-classpath-exception.** Declared in the
  `cluster` profile and shipped in the service runtime classpaths
  (`next-platform-starter/pom.xml` and every service that holds a MySQL-conditional suite). The FOSS
  Exception covers linking this library; include this
  notice and the license text with any redistribution.
- **`ch.qos.logback:logback-classic` / `logback-core` — EPL-2.0 and LGPL-2.1-only.** Dual
  licensed; you may choose either. Notified under both.
- **`jakarta.annotation:jakarta.annotation-api` — EPL-2.0 and GPL-2.0-with-classpath-exception.**
  Dual licensed; the classpath exception applies to the GPL half.
- **`net.java.dev.jna:jna` — Apache-2.0 and LGPL-2.1-or-later.** Dual licensed; you may choose
  either.
- **BouncyCastle — Bouncy Castle License.** A permissive BSD-style license.
- **Console packages under `MPL-2.0`, `BSD-3-Clause`, `ISC`, `0BSD`, `BlueOak-1.0.0`** are
  permissive or weak-copyleft; see the table above.
