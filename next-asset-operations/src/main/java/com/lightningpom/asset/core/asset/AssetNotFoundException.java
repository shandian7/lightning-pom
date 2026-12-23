package com.lightningpom.asset.core.asset;

/** The named asset is not in the caller's tenant. The answer must not distinguish "absent" from "elsewhere". */
public class AssetNotFoundException extends RuntimeException {

    public AssetNotFoundException() {
        super("no such asset");
    }
}
