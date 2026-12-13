
import java.io.FileInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;

public class ExportPublicKey {
    public static void main(String[] args) throws Exception {

        try (FileInputStream in =
                     new FileInputStream("local-testing/public-cert.pem")) {

            X509Certificate cert = (X509Certificate)
                    CertificateFactory.getInstance("X.509")
                            .generateCertificate(in);

            byte[] encoded = cert.getPublicKey().getEncoded();

            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, new byte[]{'\n'})
                    .encodeToString(encoded)
                    + "\n-----END PUBLIC KEY-----\n";

            Files.writeString(
                    Path.of("local-testing/public-key.pem"), pem);

            System.out.println("Public key generated successfully!");
        }
    }
}
