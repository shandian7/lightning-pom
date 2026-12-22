package com.lightningpom.core.asset;

/**
 * How an asset proves who it is. The type is stored beside the sealed secret so a reader can show the
 * operator which shape they saved without ever opening the secret.
 */
public enum AssetAuthType {
    PASSWORD,
    KEY
}
