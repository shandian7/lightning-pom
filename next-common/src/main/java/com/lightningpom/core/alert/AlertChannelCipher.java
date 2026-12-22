package com.lightningpom.core.alert;

import com.lightningpom.core.asset.SealedSecret;

/** Seals and opens one channel config. The envelope format is the implementation's business. */
public interface AlertChannelCipher {

    SealedSecret seal(AlertChannelConfig config);

    /** @throws IllegalStateException when this deployment's key cannot open the stored envelope */
    AlertChannelConfig open(SealedSecret sealed);
}
