package com.lightningpom.asset.core.script;

/**
 * A {@code secretRefs} entry points at an asset whose credential is a private key, not a password.
 *
 * <p>A script secret is injected as one quoted word into a shell command; a private key is a multi-line
 * document whose only legitimate consumer here is an SSH handshake. Refusing by the asset's name tells the
 * operator which reference to change instead of silently injecting a key into a command that cannot use it.
 */
public class ScriptSecretNotInjectableException extends IllegalArgumentException {

    public ScriptSecretNotInjectableException(String message) {
        super(message);
    }
}
