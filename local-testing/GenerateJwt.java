
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;

public class GenerateJwt {

    public static void main(String[] args) throws Exception {

        // Load our local private key
        char[] password = "localpass123".toCharArray();

        KeyStore keyStore = KeyStore.getInstance("PKCS12");

        try (var input = Files.newInputStream(
                Path.of("local-testing/paylite-local.p12"))) {
            keyStore.load(input, password);
        }

        PrivateKey privateKey = (PrivateKey)
                keyStore.getKey("paylite-local", password);

        // JWT header
        String header = "{\"alg\":\"RS256\",\"typ\":\"JWT\"}";

        // Token validity: 1 hour
        long now = Instant.now().getEpochSecond();
        long expiry = now + 3600;

        // Test merchant ID and invoice permissions
        String payload = "{"
                + "\"iss\":\"paylite-local\","
                + "\"sub\":\"local-test-merchant\","
                + "\"merchantId\":\"550e8400-e29b-41d4-a716-446655440000\","
                + "\"permissions\":["
                + "\"INVOICE_CREATE\","
                + "\"INVOICE_READ\","
                + "\"INVOICE_UPDATE\","
                + "\"INVOICE_SEND\","
                + "\"INVOICE_CANCEL\""
                + "],"
                + "\"iat\":" + now + ","
                + "\"exp\":" + expiry
                + "}";

        // Encode header and payload
        Base64.Encoder encoder =
                Base64.getUrlEncoder().withoutPadding();

        String encodedHeader = encoder.encodeToString(
                header.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String encodedPayload = encoder.encodeToString(
                payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));

        String unsignedToken = encodedHeader + "." + encodedPayload;

        // Sign token using RS256
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(unsignedToken.getBytes(
                java.nio.charset.StandardCharsets.UTF_8));

        String encodedSignature =
                encoder.encodeToString(signature.sign());

        String jwt = unsignedToken + "." + encodedSignature;

        // Save token locally
        Files.writeString(Path.of("local-testing/jwt.txt"), jwt);

        System.out.println("JWT generated successfully!");
        System.out.println("Token saved to local-testing/jwt.txt");
    }
}
