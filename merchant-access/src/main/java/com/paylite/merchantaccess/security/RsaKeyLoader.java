package com.paylite.merchantaccess.security;

import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

final class RsaKeyLoader {

    private RsaKeyLoader() {
    }

    static KeyPair load(ResourceLoader resources, String privateLocation, String publicLocation) {
        try {
            KeyFactory factory = KeyFactory.getInstance("RSA");
            var publicKey = (RSAPublicKey) factory.generatePublic(
                    new X509EncodedKeySpec(readPem(resources, publicLocation, "PUBLIC KEY")));
            byte[] privateBytes = readPem(resources, privateLocation, "PRIVATE KEY");
            try {
                var privateKey = (RSAPrivateKey) factory.generatePrivate(new PKCS8EncodedKeySpec(privateBytes));
                verifyPair(publicKey, privateKey);
                return new KeyPair(publicKey, privateKey);
            } finally {
                Arrays.fill(privateBytes, (byte) 0);
            }
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Configure readable, matching PKCS#8 and SPKI RSA keys of at least 2048 bits");
        }
    }

    private static byte[] readPem(ResourceLoader resources, String location, String type) throws IOException {
        if (location == null || location.isBlank()) {
            throw new IOException();
        }
        String begin = "-----BEGIN " + type + "-----";
        String end = "-----END " + type + "-----";
        try (var stream = resources.getResource(location).getInputStream()) {
            String pem = new String(stream.readNBytes(16_385), StandardCharsets.US_ASCII).strip();
            if (pem.length() > 16_384 || !pem.startsWith(begin) || !pem.endsWith(end)) {
                throw new IOException();
            }
            return Base64.getDecoder().decode(pem.substring(begin.length(), pem.length() - end.length())
                    .replaceAll("[ \\t\\r\\n]", ""));
        }
    }

    private static void verifyPair(RSAPublicKey publicKey, RSAPrivateKey privateKey) throws GeneralSecurityException {
        if (publicKey.getModulus().bitLength() < 2048 || !publicKey.getModulus().equals(privateKey.getModulus())) {
            throw new GeneralSecurityException();
        }
        byte[] probe = "PayLite RSA key pair check".getBytes(StandardCharsets.US_ASCII);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(probe);
        byte[] signed = signature.sign();
        signature.initVerify(publicKey);
        signature.update(probe);
        if (!signature.verify(signed)) {
            throw new GeneralSecurityException();
        }
    }
}
