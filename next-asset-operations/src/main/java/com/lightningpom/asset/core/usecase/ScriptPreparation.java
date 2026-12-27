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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptCommand;
import com.lightningpom.asset.core.script.ScriptSecretNotInjectableException;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.command.CommandSpecFactory;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptTemplate;
import com.lightningpom.core.script.ScriptTemplateException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.protocol.CommandExecutionSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The gate, the script, the expanded argv and the dispatch spec, in the order both {@link RunScriptUseCase} entry
 * points need them.
 *
 * <p>Extracted from {@link RunScriptUseCase}; expansion stays synchronous on purpose: an unknown placeholder or
 * a missing asset is a caller mistake that must be answered before a run row exists, and decrypting a secret is
 * not work to defer behind a 202.
 */
final class ScriptPreparation {

    private final ScriptStore scripts;
    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final TenantVariableResolver tenantVariables;

    ScriptPreparation(
            ScriptStore scripts, AssetStore assets, AssetSecretCipher cipher, TenantVariableResolver tenantVariables) {
        this.scripts = scripts;
        this.assets = assets;
        this.cipher = cipher;
        this.tenantVariables = tenantVariables;
    }

    Prepared prepare(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            CommandOutputSink outputSink) {
        long timeout = timeout(timeoutMillis);
        Script script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.DISPATCH_COMMAND, ResourceType.SCRIPT, script.id(), script.createdBy());
        // Decode the template before any credential is opened: an invalid body costs no decryption.
        List<String> templateArgv = script.kind() == ScriptKind.ARGV ? ScriptCommand.decode(script.body()) : List.of();
        Map<String, String> plaintext = resolveSecrets(caller.tenant(), secretRefs);
        Map<String, String> values = valuesFor(caller.tenant(), variables, secretRefs, plaintext);
        List<String> argv;
        if (script.kind() == ScriptKind.ARGV) {
            argv = ScriptTemplate.renderArgv(templateArgv, values, Map.of());
        } else {
            argv = List.of("sh", "-c", ScriptTemplate.render(script.body(), values, Map.of()));
        }
        CommandExecutionSpec spec = CommandSpecFactory.buildScript(argv, environment, timeout);
        return new Prepared(caller, script, agentId, spec, variables, secretRefs, outputSink);
    }

    /**
     * The one merge point. Precedence is fixed and visible here: the tenant's variables are the floor,
     * a run parameter replaces one by name, and a secret reference replaces both - the caller who named a value
     * for this run meant it. Two maps the caller supplied with one name are still refused, because that
     * ambiguity is the caller's mistake rather than a precedence question.
     */
    private Map<String, String> valuesFor(
            TenantId tenant,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Map<String, String> plaintext) {
        if (variables != null && secretRefs != null) {
            for (String name : variables.keySet()) {
                if (secretRefs.containsKey(name)) {
                    throw new ScriptTemplateException("'" + name + "' is supplied as both a variable and a"
                            + " secret reference; one placeholder cannot mean two values");
                }
            }
        }
        Map<String, String> values = new LinkedHashMap<>(tenantVariables.values(tenant));
        if (variables != null) {
            values.putAll(variables);
        }
        values.putAll(plaintext);
        return values;
    }

    /** Decrypts one password per reference; a missing or key-only asset is refused before anything is sent. */
    private Map<String, String> resolveSecrets(TenantId tenant, Map<String, String> secretRefs) {
        if (secretRefs == null || secretRefs.isEmpty()) {
            return Map.of();
        }
        Map<String, String> plaintext = new LinkedHashMap<>();
        secretRefs.forEach((placeholder, assetId) -> {
            UUID id;
            try {
                id = UUID.fromString(assetId);
            } catch (IllegalArgumentException | NullPointerException _) {
                throw new IllegalArgumentException("secretRefs." + placeholder + " is not an asset id");
            }
            Asset asset = assets.find(tenant, id).orElseThrow(AssetNotFoundException::new);
            if (asset.authType() != AssetAuthType.PASSWORD) {
                throw new ScriptSecretNotInjectableException("asset '" + asset.name() + "' stores a private key;"
                        + " a script secret must point at a password credential");
            }
            AssetCredentials credentials = cipher.open(asset.secret());
            plaintext.put(placeholder, credentials.password());
        });
        return plaintext;
    }

    static long timeout(Long requested) {
        if (requested == null) {
            return RunScriptUseCase.DEFAULT_TIMEOUT_MILLIS;
        }
        if (requested <= 0 || requested > RunScriptUseCase.MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException(
                    "timeoutMillis must be between 1 and " + RunScriptUseCase.MAX_TIMEOUT_MILLIS);
        }
        return requested;
    }

    /** The synchronous facts one background dispatch needs; the maps stay in memory, never in the row. */
    record Prepared(
            Principal caller,
            Script script,
            AgentId agentId,
            CommandExecutionSpec spec,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            CommandOutputSink outputSink) {}
}
