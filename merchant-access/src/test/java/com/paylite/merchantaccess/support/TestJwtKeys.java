package com.paylite.merchantaccess.support;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

public final class TestJwtKeys implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final class Fixture {
        static final KeyPair PAIR = generate(2048);
        static final String[] PROPERTIES = writePemFiles();

        private static String[] writePemFiles() {
            try {
                Path directory = Files.createTempDirectory("paylite-test-keys-");
                directory.toFile().deleteOnExit();
                Path privateKey = directory.resolve("private.pem");
                Path publicKey = directory.resolve("public.pem");
                privateKey.toFile().deleteOnExit();
                publicKey.toFile().deleteOnExit();
                Files.writeString(privateKey, pem("PRIVATE KEY", PAIR.getPrivate()));
                Files.writeString(publicKey, pem("PUBLIC KEY", PAIR.getPublic()));
                return new String[]{
                        "paylite.auth.jwt.private-key-location=" + privateKey.toUri(),
                        "paylite.auth.jwt.public-key-location=" + publicKey.toUri()
                };
            } catch (IOException e) {
                throw new IllegalStateException("Could not provision disposable test RSA keys", e);
            }
        }
    }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        TestPropertyValues.of(Fixture.PROPERTIES).applyTo(context);
    }

    public static KeyPair pair() {
        return Fixture.PAIR;
    }

    public static KeyPair generate(int bits) {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(bits);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not generate disposable test RSA keys", e);
        }
    }

    public static String pem(String type, Key key) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(key.getEncoded())
                + "\n-----END " + type + "-----\n";
    }
}
