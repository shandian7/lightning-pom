package com.lightningpom.asset.core.service;

import com.lightningpom.core.asset.SealedSecret;
import java.util.Map;

/**
 * Seals and opens one service's environment variables. The envelope format is the implementation's business;
 * an empty map is not sealed at all (the caller stores null), so a service with no variables carries no envelope.
 */
public interface ServiceEnvironmentCipher {

    SealedSecret seal(Map<String, String> environment);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    Map<String, String> open(SealedSecret sealed);
}
