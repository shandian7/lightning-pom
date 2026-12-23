package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.platform.controlplane.crypto.CredentialKeyResolver;
import org.springframework.core.env.Environment;

/**
 * Finds the key that seals asset credentials.
 *
 * <p>The resolution rules live in {@link CredentialKeyResolver} so the identity service's key-rotation
 * pass reads the same deployment key this service seals with; this name stays for this module's
 * callers and tests.
 */
public final class AssetCredentialKey {

    public static final String KEY_PROPERTY = CredentialKeyResolver.KEY_PROPERTY;
    public static final String FILE_PROPERTY = CredentialKeyResolver.FILE_PROPERTY;
    public static final String DEFAULT_FILE = CredentialKeyResolver.DEFAULT_FILE;

    private AssetCredentialKey() {}

    public static byte[] resolve(Environment environment, String configured, String file, String datasourceUrl) {
        return CredentialKeyResolver.resolve(environment, configured, file, datasourceUrl);
    }
}
