package dev.connect.ssh;

import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests the client engine's connection, authentication, and host-key
 * verification against an embedded MINA SSH server.
 */
class SshEngineTest {

    private static final String USER = "test";
    private static final String PASS = "s3cret";

    private static SshServer startServer(Path hostKeyFile) throws IOException {
        SshServer server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        SimpleGeneratorHostKeyProvider hostKey = new SimpleGeneratorHostKeyProvider(hostKeyFile);
        hostKey.setAlgorithm("EC");
        hostKey.setKeySize(256);
        server.setKeyPairProvider(hostKey);
        server.setPasswordAuthenticator((u, p, s) -> USER.equals(u) && PASS.equals(p));
        server.start();
        return server;
    }

    private static SshConfig config(int port) {
        return new SshConfig("127.0.0.1", port, USER, SshConfig.AuthMethod.PASSWORD, null);
    }

    private static final HostKeyPrompt ACCEPT_UNKNOWN = new HostKeyPrompt() {
        @Override
        public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
            return true;
        }

        @Override
        public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
            return fail("Değişen anahtar sorusu beklenmiyordu");
        }
    };

    /** Server focused only on the public-key flow, ignoring host-key verification (accepts any key). */
    private static SshServer startPublicKeyServer(Path hostKeyFile) throws IOException {
        SshServer server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        SimpleGeneratorHostKeyProvider hostKey = new SimpleGeneratorHostKeyProvider(hostKeyFile);
        hostKey.setAlgorithm("EC");
        hostKey.setKeySize(256);
        server.setKeyPairProvider(hostKey);
        server.setPublickeyAuthenticator((u, k, s) -> true); // testing client-side key decryption/auth
        server.start();
        return server;
    }

    private static Path encryptedTestKey() throws Exception {
        return Path.of(SshEngineTest.class.getResource("/keys/id_ed25519_enc").toURI());
    }

    @Test
    void encryptedKeyWithCorrectPassphraseConnects(@TempDir Path tmp) throws Exception {
        SshServer server = startPublicKeyServer(tmp.resolve("hostkey.ser"));
        try {
            SshConfig cfg = new SshConfig("127.0.0.1", server.getPort(), USER,
                    SshConfig.AuthMethod.PUBLIC_KEY, encryptedTestKey());
            try (SshEngine engine = new SshEngine(ACCEPT_UNKNOWN, tmp.resolve("known_hosts"))) {
                engine.connect(cfg, "test-passphrase".toCharArray());
                assertTrue(engine.isConnected(), "Parolalı anahtar doğru passphrase ile bağlanmalı");
            }
        } finally {
            server.stop(true);
        }
    }

    @Test
    void encryptedKeyWithoutPassphraseIsRejected(@TempDir Path tmp) throws Exception {
        SshServer server = startPublicKeyServer(tmp.resolve("hostkey.ser"));
        try {
            SshConfig cfg = new SshConfig("127.0.0.1", server.getPort(), USER,
                    SshConfig.AuthMethod.PUBLIC_KEY, encryptedTestKey());
            try (SshEngine engine = new SshEngine(ACCEPT_UNKNOWN, tmp.resolve("known_hosts"))) {
                assertThrows(IOException.class, () -> engine.connect(cfg, new char[0]));
                assertFalse(engine.isConnected());
            }
        } finally {
            server.stop(true);
        }
    }

    @Test
    void trustOnFirstUseThenSilentReconnect(@TempDir Path tmp) throws Exception {
        Path knownHosts = tmp.resolve("known_hosts");
        SshServer server = startServer(tmp.resolve("hostkey.ser"));
        try {
            int port = server.getPort();

            // First connection: key unknown, user should be prompted
            AtomicInteger unknownAsked = new AtomicInteger();
            HostKeyPrompt acceptFirst = new HostKeyPrompt() {
                @Override
                public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
                    unknownAsked.incrementAndGet();
                    assertTrue(fingerprint.startsWith("SHA256:"), "SHA-256 parmak izi bekleniyordu");
                    return true;
                }

                @Override
                public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
                    return fail("Değişen anahtar sorusu beklenmiyordu");
                }
            };
            try (SshEngine engine = new SshEngine(acceptFirst, knownHosts)) {
                engine.connect(config(port), PASS.toCharArray());
                assertTrue(engine.isConnected());
            }
            assertEquals(1, unknownAsked.get());
            assertTrue(Files.size(knownHosts) > 0, "Kabul edilen anahtar known_hosts'a yazılmalı");

            // Second connection: key already trusted, should verify without prompting
            HostKeyPrompt neverAsk = new HostKeyPrompt() {
                @Override
                public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
                    return fail("Kayıtlı anahtar için soru sorulmamalı");
                }

                @Override
                public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
                    return fail("Anahtar değişmedi, soru sorulmamalı");
                }
            };
            try (SshEngine engine = new SshEngine(neverAsk, knownHosts)) {
                engine.connect(config(port), PASS.toCharArray());
                assertTrue(engine.isConnected());
            }
        } finally {
            server.stop(true);
        }
    }

    @Test
    void rejectedUnknownKeyPreventsConnection(@TempDir Path tmp) throws Exception {
        Path knownHosts = tmp.resolve("known_hosts");
        SshServer server = startServer(tmp.resolve("hostkey.ser"));
        try {
            int port = server.getPort();
            HostKeyPrompt rejectAll = new HostKeyPrompt() {
                @Override
                public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
                    return false;
                }

                @Override
                public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
                    return false;
                }
            };
            try (SshEngine engine = new SshEngine(rejectAll, knownHosts)) {
                assertThrows(IOException.class,
                        () -> engine.connect(config(port), PASS.toCharArray()));
                assertFalse(engine.isConnected());
            }
            assertEquals(0, Files.size(knownHosts), "Reddedilen anahtar kaydedilmemeli");
        } finally {
            server.stop(true);
        }
    }

    @Test
    void changedHostKeyIsRejected(@TempDir Path tmp) throws Exception {
        Path knownHosts = tmp.resolve("known_hosts");

        // Trust the first server key via TOFU
        SshServer first = startServer(tmp.resolve("hostkey1.ser"));
        int port;
        try {
            port = first.getPort();
            HostKeyPrompt acceptFirst = new HostKeyPrompt() {
                @Override
                public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
                    return true;
                }

                @Override
                public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
                    return fail("Değişen anahtar sorusu beklenmiyordu");
                }
            };
            try (SshEngine engine = new SshEngine(acceptFirst, knownHosts)) {
                engine.connect(config(port), PASS.toCharArray());
            }
        } finally {
            first.stop(true);
        }

        // Same host/port but a DIFFERENT key: simulates a MITM scenario
        SshServer second = SshServer.setUpDefaultServer();
        second.setHost("127.0.0.1");
        second.setPort(port);
        SimpleGeneratorHostKeyProvider otherKey =
                new SimpleGeneratorHostKeyProvider(tmp.resolve("hostkey2.ser"));
        otherKey.setAlgorithm("EC");
        otherKey.setKeySize(256);
        second.setKeyPairProvider(otherKey);
        second.setPasswordAuthenticator((u, p, s) -> USER.equals(u) && PASS.equals(p));
        second.start();
        try {
            AtomicInteger changedAsked = new AtomicInteger();
            HostKeyPrompt rejectChanged = new HostKeyPrompt() {
                @Override
                public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
                    return fail("Anahtar kayıtlı; 'bilinmeyen' sorusu sorulmamalı");
                }

                @Override
                public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
                    changedAsked.incrementAndGet();
                    return false;
                }
            };
            try (SshEngine engine = new SshEngine(rejectChanged, knownHosts)) {
                assertThrows(IOException.class,
                        () -> engine.connect(config(port), PASS.toCharArray()));
                assertFalse(engine.isConnected());
            }
            assertEquals(1, changedAsked.get(), "Kullanıcı değişen anahtar için uyarılmalı");
        } finally {
            second.stop(true);
        }
    }

    @Test
    void onlyModernAlgorithmsAreEnabled(@TempDir Path tmp) {
        HostKeyPrompt rejectAll = new HostKeyPrompt() {
            @Override
            public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
                return false;
            }

            @Override
            public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
                return false;
            }
        };
        try (SshEngine engine = new SshEngine(rejectAll, tmp.resolve("known_hosts"))) {
            assertFalse(engine.enabledCiphers().isEmpty());
            assertFalse(engine.enabledKex().isEmpty());
            assertFalse(engine.enabledCiphers().contains("aes128-cbc"), "CBC şifreler kapalı olmalı");
            assertFalse(engine.enabledKex().stream().anyMatch(n -> n.contains("sha1")),
                    "SHA-1 tabanlı anahtar değişimi kapalı olmalı");
            // Guarantees overlap with a typical OpenSSH server: ECDH supported
            // by standard JCE on every runtime must be in the list
            assertTrue(engine.enabledKex().contains("ecdh-sha2-nistp256"),
                    "ecdh-sha2-nistp256 etkin olmalı");
            assertTrue(engine.enabledKex().contains("diffie-hellman-group-exchange-sha256"),
                    "dh-gex-sha256 etkin olmalı");
        }
    }
}
