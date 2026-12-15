

import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;

public class ExportRotatedPrivateKey {
    public static void main(String[] args) throws Exception {
        Console console = System.console();

        if (console == null) {
            throw new IllegalStateException(
                    "Run this program directly from CMD.");
        }

        char[] password = console.readPassword(
                "Enter new keystore password: ");

        byte[] encoded = null;

        try {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");

            try (var input = Files.newInputStream(
                    Path.of("local-testing/paylite-rotated.p12"))) {
                keyStore.load(input, password);
            }

            PrivateKey privateKey = (PrivateKey)
                    keyStore.getKey("paylite-rotated", password);

            Certificate certificate =
                    keyStore.getCertificate("paylite-rotated");

            RSAPrivateKey rsaPrivate = (RSAPrivateKey) privateKey;
            RSAPublicKey rsaPublic =
                    (RSAPublicKey) certificate.getPublicKey();

            if (!rsaPrivate.getModulus().equals(rsaPublic.getModulus())
                    || rsaPublic.getModulus().bitLength() < 2048) {
                throw new IllegalStateException(
                        "RSA keypair validation failed.");
            }

            byte[] probe =
                    "PayLite rotated key verification".getBytes(
                            StandardCharsets.US_ASCII);

            Signature signature =
                    Signature.getInstance("SHA256withRSA");

            signature.initSign(rsaPrivate);
            signature.update(probe);
            byte[] signed = signature.sign();

            signature.initVerify(rsaPublic);
            signature.update(probe);

            if (!signature.verify(signed)) {
                throw new IllegalStateException(
                        "Private/public key verification failed.");
            }

            encoded = privateKey.getEncoded();

            String pem = "-----BEGIN PRIVATE KEY-----\n"
                    + Base64.getMimeEncoder(
                            64, new byte[]{'\n'})
                    .encodeToString(encoded)
                    + "\n-----END PRIVATE KEY-----\n";

            Files.writeString(
                    Path.of("local-testing/rotated-private-key.pem"),
                    pem);

            System.out.println(
                    "PKCS#8 private key exported successfully.");
            System.out.println(
                    "RSA public/private keypair verified successfully.");

        } finally {
            Arrays.fill(password, '\0');

            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }
}

