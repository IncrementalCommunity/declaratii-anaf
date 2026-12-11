/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.ByteArrayOutputStream;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Security;
import java.security.Signature;
import java.security.SignatureException;
import java.security.SignatureSpi;

/**
 * SHA-x with RSA for keys on a card that only signs raw PKCS#1 blocks (CKM_RSA_PKCS): the hash is made here, wrapped
 * in its DigestInfo and signed on the card with NONEwithRSA, which gives exactly the bytes SHAxwithRSA would. The same
 * fallback the PDF signing uses (pdf.Sign); here for the TLS handshake of SPV. Keys of other providers are refused, so
 * the JDK's own implementations keep everything else.
 */
final class CardRsa extends Provider {

    private static final byte[] SHA1 = hex("3021300906052b0e03021a05000414");
    private static final byte[] SHA256 = hex("3031300d060960864801650304020105000420");
    private static final byte[] SHA384 = hex("3041300d060960864801650304020205000430");
    private static final byte[] SHA512 = hex("3051300d060960864801650304020305000440");

    private CardRsa() {
        super("CardRsa", "1.0", "SHA-x with RSA on cards that only sign raw PKCS#1");
        put("Signature.SHA1withRSA", Sha1.class.getName());
        put("Signature.SHA256withRSA", Sha256.class.getName());
        put("Signature.SHA384withRSA", Sha384.class.getName());
        put("Signature.SHA512withRSA", Sha512.class.getName());
    }

    /** The provider of the open SPV session's card (SunPKCS11, configured for it, not registered). */
    static volatile Provider card;

    static synchronized void install() {
        if (Security.getProvider("CardRsa") == null) Security.insertProviderAt(new CardRsa(), 1);
    }

    abstract static class Base extends SignatureSpi {
        private final String digest;
        private final byte[] prefix;
        private PrivateKey key;
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();

        Base(String digest, byte[] prefix) {
            this.digest = digest;
            this.prefix = prefix;
        }

        @Override
        protected void engineInitSign(PrivateKey privateKey) throws InvalidKeyException {
            if (privateKey == null || !privateKey.getClass().getName().startsWith("sun.security.pkcs11.")) {
                throw new InvalidKeyException("not a card key");
            }
            key = privateKey;
            data.reset();
        }

        @Override
        protected void engineInitVerify(PublicKey publicKey) throws InvalidKeyException {
            throw new InvalidKeyException("signing only");
        }

        @Override
        protected void engineUpdate(byte b) {
            data.write(b);
        }

        @Override
        protected void engineUpdate(byte[] b, int off, int len) {
            data.write(b, off, len);
        }

        @Override
        protected byte[] engineSign() throws SignatureException {
            try {
                byte[] hash = MessageDigest.getInstance(digest).digest(data.toByteArray());
                byte[] info = new byte[prefix.length + hash.length];
                System.arraycopy(prefix, 0, info, 0, prefix.length);
                System.arraycopy(hash, 0, info, prefix.length, hash.length);
                Provider card = CardRsa.card;
                if (card == null) throw new SignatureException("no card session");
                Signature raw = Signature.getInstance("NONEwithRSA", card);
                raw.initSign(key);
                raw.update(info);
                return raw.sign();
            } catch (Exception e) {
                throw new SignatureException(e);
            } finally {
                data.reset();
            }
        }

        @Override
        protected boolean engineVerify(byte[] sig) {
            return false;
        }

        @Override
        @Deprecated
        protected void engineSetParameter(String param, Object value) {
        }

        @Override
        @Deprecated
        protected Object engineGetParameter(String param) {
            return null;
        }
    }

    public static final class Sha1 extends Base { public Sha1() { super("SHA-1", SHA1); } }
    public static final class Sha256 extends Base { public Sha256() { super("SHA-256", SHA256); } }
    public static final class Sha384 extends Base { public Sha384() { super("SHA-384", SHA384); } }
    public static final class Sha512 extends Base { public Sha512() { super("SHA-512", SHA512); } }

    private static byte[] hex(String s) {
        return java.util.HexFormat.of().parseHex(s);
    }
}
