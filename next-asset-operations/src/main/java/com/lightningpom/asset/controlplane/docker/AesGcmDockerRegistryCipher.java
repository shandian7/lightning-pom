package com.lightningpom.asset.controlplane.docker;

import com.lightningpom.controlplane.crypto.CredentialEnvelopes;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import java.util.Map;

/**
 * The registry half of the shared envelope: it delegates to the platform's common cipher so the asset
 * service and the key-rotation pass cannot drift apart on the format.
 */
public final class AesGcmDockerRegistryCipher implements DockerRegistryCipher {

    private final CredentialEnvelopes.DockerRegistry delegate;

    public AesGcmDockerRegistryCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmDockerRegistryCipher(CredentialKeyring keys) {
        this.delegate = new CredentialEnvelopes.DockerRegistry(keys);
    }

    @Override
    public SealedSecret seal(DockerRegistryCredentials credentials) {
        return delegate.seal(credentials);
    }

    @Override
    public DockerRegistryCredentials open(SealedSecret sealed) {
        return delegate.open(sealed);
    }
}
