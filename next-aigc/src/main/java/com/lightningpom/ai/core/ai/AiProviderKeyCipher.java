package com.lightningpom.ai.core.ai;

import com.lightningpom.core.asset.SealedSecret;

/** Opens and seals one tenant provider key using the deployment credential keyring. */
public interface AiProviderKeyCipher {
    SealedSecret seal(String apiKey);

    String open(SealedSecret sealed);
}
