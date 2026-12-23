package com.lightningpom.core.agent;

import com.lightningpom.protocol.OpaqueBytes;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

/** The one accepted public-key encoding at the enrollment boundary. */
public final class AgentPublicKeys {

    private static final String ALGORITHM = "Ed25519";
    private static final int SPKI_BYTES = 44;
    private static final byte[] SPKI_PREFIX = {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00};

    private AgentPublicKeys() {}

    /** Returns the canonical lower-case hex form, or refuses the key without echoing it. */
    public static String parse(String encoded) {
        try {
            OpaqueBytes bytes = OpaqueBytes.fromHex(encoded);
            byte[] der = bytes.bytes();
            if (der.length != SPKI_BYTES
                    || !Arrays.equals(der, 0, SPKI_PREFIX.length, SPKI_PREFIX, 0, SPKI_PREFIX.length)) {
                throw new InvalidAgentPublicKeyException();
            }
            PublicKey key = KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(der));
            if (!Arrays.equals(der, key.getEncoded())) {
                throw new InvalidAgentPublicKeyException();
            }
            return bytes.toHex();
        } catch (IllegalArgumentException | GeneralSecurityException malformed) {
            if (malformed instanceof InvalidAgentPublicKeyException invalid) {
                throw invalid;
            }
            throw new InvalidAgentPublicKeyException();
        }
    }
}
