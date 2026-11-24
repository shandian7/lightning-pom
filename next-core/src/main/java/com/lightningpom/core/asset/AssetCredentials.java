package com.lightningpom.core.asset;

/**
 * What an operator supplied to reach a host: exactly one of a password or a private key, with an
 * optional passphrase that only applies to the key.
 *
 * <p>The record exists rather than two nullable columns on {@link Asset} so "which of the two" is
 * answered once, and so a future credential shape has one place to land instead of a third nullable
 * field every reader has to remember.
 */
public record AssetCredentials(String password, String privateKey, String passphrase) {

    public AssetCredentials {
        boolean byPassword = password != null && !password.isBlank();
        boolean byKey = privateKey != null && !privateKey.isBlank();
        if (byPassword == byKey) {
            throw new IllegalArgumentException("credentials carry exactly one of a password or a private key");
        }
        if (passphrase != null && !byKey) {
            throw new IllegalArgumentException("a passphrase only applies to a private key");
        }
    }

    public static AssetCredentials password(String password) {
        return new AssetCredentials(password, null, null);
    }

    public static AssetCredentials privateKey(String privateKey, String passphrase) {
        return new AssetCredentials(null, privateKey, passphrase);
    }

    public AssetAuthType authType() {
        return password != null ? AssetAuthType.PASSWORD : AssetAuthType.KEY;
    }

    @Override
    public String toString() {
        return "AssetCredentials[redacted, " + authType() + "]";
    }
}
