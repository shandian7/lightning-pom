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
package com.lightningpom.platform.config;

import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.platform.controlplane.crypto.CredentialKeyResolver;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * The credential keyring every cipher is sealed with.
 *
 * <p>Resolved once so the ciphers of a service share one key: standalone may create the key file on first
 * boot, and two beans each asking for a file that does not exist yet would each generate one. The ring is
 * read from the deployment's own configuration, so every service that opens the same rows opens them with
 * the same key.
 */
@Configuration(proxyBeanMethods = false)
public class CredentialKeyringConfiguration {

    @Bean
    @ConditionalOnMissingBean
    CredentialKeyring credentialKeyring(
            Environment environment,
            @Value("${lightningpom.asset.credential-key:}") String configured,
            @Value("${lightningpom.asset.credential-key-file:}") String keyFile,
            @Value("${lightningpom.asset.credential-key-version:1}") int version,
            @Value("${lightningpom.asset.credential-key-previous:}") String previous,
            @Value("${spring.datasource.url:}") String datasourceUrl) {
        if (version < 1) {
            throw new IllegalStateException("lightningpom.asset.credential-key-version must be at least 1");
        }
        byte[] active = CredentialKeyResolver.resolve(environment, configured, keyFile, datasourceUrl);
        Map<Integer, byte[]> keys = new LinkedHashMap<>();
        keys.put(version, active);
        for (String entry : previous.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int split = trimmed.indexOf(':');
            if (split <= 0) {
                throw new IllegalStateException(
                        "lightningpom.asset.credential-key-previous entries are version:base64, got " + trimmed);
            }
            int oldVersion = Integer.parseInt(trimmed.substring(0, split));
            if (oldVersion < 1 || oldVersion >= version) {
                throw new IllegalStateException("a previous key version must be positive and below the active"
                        + " version " + version + ", got " + oldVersion);
            }
            keys.put(oldVersion, Base64.getDecoder().decode(trimmed.substring(split + 1)));
        }
        return new CredentialKeyring(keys, version);
    }
}
