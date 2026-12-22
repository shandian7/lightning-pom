package com.lightningpom.credential;

import com.lightningpom.protocol.OpaqueBytes;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;

/**
 * Ed25519 through the JDK provider only. Public keys travel in their X.509 SubjectPublicKeyInfo
 * encoding so no hand-rolled key format is introduced.
 */
public final class Ed25519 {

    private static final String ALGORITHM = "Ed25519";
    private static final String SIGNATURE = "Ed25519";

    private Ed25519() {}

    public static KeyPair generate() {
        try {
            return KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Ed25519 unavailable on this JVM", e);
        }
    }

    public static OpaqueBytes sign(PrivateKey privateKey, byte[] input) {
        try {
            Signature signature = Signature.getInstance(SIGNATURE);
            signature.initSign(privateKey);
            signature.update(input);
            return OpaqueBytes.of(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("signing failed", e);
        }
    }

    public static boolean verify(OpaqueBytes encodedPublicKey, OpaqueBytes signature, byte[] input) {
        try {
            PublicKey publicKey =
                    KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(encodedPublicKey.bytes()));
            Signature verifier = Signature.getInstance(SIGNATURE);
            verifier.initVerify(publicKey);
            verifier.update(input);
            return verifier.verify(signature.bytes());
        } catch (GeneralSecurityException _) {
            // A malformed key or signature is a verification failure, not a crash: an agent must
            // not be able to make the control plane throw with garbage on the wire.
            return false;
        }
    }

    public static OpaqueBytes encode(PublicKey publicKey) {
        return OpaqueBytes.of(publicKey.getEncoded());
    }

    /**
     * Canonical bytes an answer signs over. The label and the session id are included so a
     * signature captured for one session cannot be replayed into another.
     */
    public static byte[] signingInput(String sessionId, OpaqueBytes nonce) {
        byte[] label = "lightningpom-v1|".getBytes(StandardCharsets.UTF_8);
        byte[] session = sessionId.getBytes(StandardCharsets.UTF_8);
        byte[] nonceBytes = nonce.bytes();
        byte[] out = new byte[label.length + session.length + 1 + nonceBytes.length];
        int pos = 0;
        System.arraycopy(label, 0, out, pos, label.length);
        pos += label.length;
        System.arraycopy(session, 0, out, pos, session.length);
        pos += session.length;
        out[pos++] = '|';
        System.arraycopy(nonceBytes, 0, out, pos, nonceBytes.length);
        return out;
    }
}
