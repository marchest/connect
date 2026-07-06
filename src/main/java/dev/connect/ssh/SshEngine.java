package dev.connect.ssh;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.keyverifier.KnownHostsServerKeyVerifier;
import org.apache.sshd.client.keyverifier.ServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.KeyIdentityProvider;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.apache.sshd.common.util.io.resource.PathResource;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.apache.sshd.core.CoreModuleProperties;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Hardened SSH client engine built on MINA SSHD.
 *
 * <ul>
 *   <li>Host keys are verified against an app-specific known_hosts file
 *       (unknown key: user confirmation; changed key: rejected by default).</li>
 *   <li>Only modern key exchange, cipher, and MAC algorithms are allowed;
 *       SHA-1-based ssh-rsa and ssh-dss signatures are disabled.</li>
 *   <li>Supports both password and public-key auth (ed25519/ECDSA/RSA,
 *       including encrypted key files).</li>
 * </ul>
 */
public final class SshEngine implements Closeable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration AUTH_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration CHANNEL_TIMEOUT = Duration.ofSeconds(15);

    private static final Set<String> ALLOWED_KEX = Set.of(
            // Post-quantum hybrid (for OpenSSH 9.x+ servers)
            "sntrup761x25519-sha512",
            "sntrup761x25519-sha512@openssh.com",
            "mlkem768x25519-sha256",
            "mlkem1024nistp384-sha384",
            "mlkem768nistp256-sha256",
            // Modern curve-based
            "curve25519-sha256",
            "curve25519-sha256@libssh.org",
            "curve448-sha512",
            "ecdh-sha2-nistp256",
            "ecdh-sha2-nistp384",
            "ecdh-sha2-nistp521",
            // SHA-2-based DH (broad compatibility; excludes SHA-1 variants)
            "diffie-hellman-group-exchange-sha256",
            "diffie-hellman-group18-sha512",
            "diffie-hellman-group17-sha512",
            "diffie-hellman-group16-sha512",
            "diffie-hellman-group15-sha512",
            "diffie-hellman-group14-sha256");

    private static final Set<String> ALLOWED_CIPHERS = Set.of(
            "chacha20-poly1305@openssh.com",
            "aes256-gcm@openssh.com",
            "aes128-gcm@openssh.com",
            "aes256-ctr",
            "aes128-ctr");

    private static final Set<String> ALLOWED_MACS = Set.of(
            "hmac-sha2-256-etm@openssh.com",
            "hmac-sha2-512-etm@openssh.com",
            "hmac-sha2-256",
            "hmac-sha2-512");

    private static final Set<String> ALLOWED_SIGNATURES = Set.of(
            "ssh-ed25519",
            "ecdsa-sha2-nistp256",
            "ecdsa-sha2-nistp384",
            "ecdsa-sha2-nistp521",
            "rsa-sha2-512",
            "rsa-sha2-256");

    private final SshClient client;
    private final HostKeyPrompt prompt;

    private volatile ClientSession session;
    private volatile ChannelShell shell;
    private volatile Thread readerThread;

    public SshEngine(HostKeyPrompt prompt) {
        this(prompt, defaultKnownHostsPath());
    }

    public SshEngine(HostKeyPrompt prompt, Path knownHostsFile) {
        this.prompt = Objects.requireNonNull(prompt, "prompt");
        this.client = SshClient.setUpDefaultClient();
        harden(client);
        // Use only the key the user explicitly selects. The default client would
        // otherwise auto-scan ~/.ssh/id_* and try to load them with no passphrase,
        // which fails on an encrypted key with "No password data for encrypted
        // resource" and aborts authentication even when our chosen key is valid.
        client.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);
        client.setServerKeyVerifier(buildVerifier(ensureKnownHostsFile(knownHostsFile)));
        CoreModuleProperties.HEARTBEAT_INTERVAL.set(client, Duration.ofSeconds(30));
        client.start();
    }

    /** App-specific known_hosts file: ~/.config/connect/known_hosts */
    public static Path defaultKnownHostsPath() {
        return Path.of(System.getProperty("user.home"), ".config", "connect", "known_hosts");
    }

    private void harden(SshClient c) {
        c.setKeyExchangeFactories(c.getKeyExchangeFactories().stream()
                .filter(f -> ALLOWED_KEX.contains(f.getName())).toList());
        c.setCipherFactories(c.getCipherFactories().stream()
                .filter(f -> ALLOWED_CIPHERS.contains(f.getName())).toList());
        c.setMacFactories(c.getMacFactories().stream()
                .filter(f -> ALLOWED_MACS.contains(f.getName())).toList());
        c.setSignatureFactories(c.getSignatureFactories().stream()
                .filter(f -> ALLOWED_SIGNATURES.contains(f.getName())).toList());
    }

    private ServerKeyVerifier buildVerifier(Path knownHosts) {
        ServerKeyVerifier unknownKeyDelegate = (clientSession, remoteAddress, serverKey) ->
                prompt.acceptUnknownKey(describe(remoteAddress),
                        KeyUtils.getKeyType(serverKey), fingerprint(serverKey));

        KnownHostsServerKeyVerifier verifier =
                new KnownHostsServerKeyVerifier(unknownKeyDelegate, knownHosts);
        verifier.setModifiedServerKeyAcceptor((clientSession, remoteAddress, entry, expected, actual) ->
                prompt.acceptChangedKey(describe(remoteAddress),
                        KeyUtils.getKeyType(actual), fingerprint(actual)));
        return verifier;
    }

    private static String fingerprint(PublicKey key) {
        return KeyUtils.getFingerPrint(BuiltinDigests.sha256, key);
    }

    private static String describe(SocketAddress address) {
        if (address instanceof InetSocketAddress inet) {
            return inet.getHostString() + ":" + inet.getPort();
        }
        return String.valueOf(address);
    }

    private static Path ensureKnownHostsFile(Path file) {
        try {
            Files.createDirectories(file.getParent());
            if (!Files.exists(file)) {
                Files.createFile(file);
            }
            Set<PosixFilePermission> perms = PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(file, perms);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystems (tests, etc.)
        } catch (IOException e) {
            throw new IllegalStateException("Could not prepare known_hosts file: " + file, e);
        }
        return file;
    }

    /**
     * Connects and authenticates. {@code secret} is the session password for
     * password auth, or the key file's passphrase for key auth (empty if
     * none). This array is zeroed out after the call for security.
     */
    public synchronized void connect(SshConfig cfg, char[] secret) throws IOException {
        if (isConnected()) {
            throw new IllegalStateException("Already connected");
        }
        try {
            ClientSession newSession = client.connect(cfg.username(), cfg.host(), cfg.port())
                    .verify(CONNECT_TIMEOUT)
                    .getSession();
            try {
                authenticate(newSession, cfg, secret);
                this.session = newSession;
            } catch (IOException | RuntimeException e) {
                newSession.close(true);
                throw e;
            }
        } finally {
            if (secret != null) {
                Arrays.fill(secret, '\0');
            }
        }
    }

    private void authenticate(ClientSession s, SshConfig cfg, char[] secret) throws IOException {
        // During connect() MINA preloads the default ~/.ssh/id_* identity files
        // into the session (via the resolved host config), with no passphrase.
        // If one of those is an encrypted key, authentication aborts with
        // "No password data for encrypted resource=<path>" before our chosen
        // credentials are even tried. Drop those preloaded identities so we use
        // only what the user explicitly provides below.
        s.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);

        if (cfg.method() == SshConfig.AuthMethod.PASSWORD) {
            String password = secret == null ? "" : new String(secret);
            s.addPasswordIdentity(password);
            try {
                verifyAuth(s, false);
            } finally {
                s.removePasswordIdentity(password);
            }
            return;
        }

        Path keyPath = cfg.keyPath();
        FilePasswordProvider passphrase = (secret == null || secret.length == 0)
                ? FilePasswordProvider.EMPTY
                : FilePasswordProvider.of(new String(secret));
        Iterable<KeyPair> identities;
        try (InputStream is = Files.newInputStream(keyPath)) {
            identities = SecurityUtils.loadKeyPairIdentities(
                    s, new PathResource(keyPath), is, passphrase);
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("Could not read key file: " + e.getMessage(), e);
        }
        if (identities == null || !identities.iterator().hasNext()) {
            throw new IOException("No usable key found in key file: " + keyPath);
        }
        for (KeyPair kp : identities) {
            s.addPublicKeyIdentity(kp);
        }
        verifyAuth(s, true);
    }

    /**
     * Runs authentication and, on failure, turns MINA's terse "No more
     * authentication methods available" into an actionable message. Reaching
     * this point means the transport and server-key checks already succeeded,
     * so a failure here is the server rejecting the credentials.
     */
    private static void verifyAuth(ClientSession s, boolean usedKey) throws IOException {
        try {
            s.auth().verify(AUTH_TIMEOUT);
        } catch (IOException e) {
            String hint = usedKey
                    ? "the server rejected this key. Make sure its public key (…/id_ed25519.pub) "
                    + "is listed in the server's ~/.ssh/authorized_keys for this user, and that the "
                    + "username is correct."
                    : "the server rejected the password. Check the password, or the server may not "
                    + "allow password authentication (try key-based auth).";
            throw new IOException("Authentication failed — " + hint, e);
        }
    }

    /**
     * Opens an interactive shell channel. Server output is delivered via
     * {@code onOutput} (as UTF-8 text); {@code onClosed} runs when the
     * channel closes.
     */
    public synchronized void openShell(Consumer<String> onOutput, Runnable onClosed) throws IOException {
        ClientSession s = requireSession();
        ChannelShell channel = s.createShellChannel();
        channel.setPtyType("xterm");
        channel.setPtyColumns(120);
        channel.setPtyLines(36);
        channel.open().verify(CHANNEL_TIMEOUT);
        this.shell = channel;

        Thread t = new Thread(() -> pumpOutput(channel, onOutput, onClosed), "ssh-shell-reader");
        t.setDaemon(true);
        this.readerThread = t;
        t.start();
    }

    private static void pumpOutput(ChannelShell channel, Consumer<String> onOutput, Runnable onClosed) {
        try (Reader reader = new InputStreamReader(channel.getInvertedOut(), StandardCharsets.UTF_8)) {
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) >= 0) {
                if (n > 0) {
                    onOutput.accept(new String(buf, 0, n));
                }
            }
        } catch (IOException ignored) {
            // Channel closed
        } finally {
            onClosed.run();
        }
    }

    public void sendBytes(byte[] data) throws IOException {
        ChannelShell channel = this.shell;
        if (channel == null || !channel.isOpen()) {
            throw new IOException("Shell channel is not open");
        }
        OutputStream out = channel.getInvertedIn();
        out.write(data);
        out.flush();
    }

    public boolean isConnected() {
        ClientSession s = this.session;
        return s != null && s.isOpen() && s.isAuthenticated();
    }

    public List<String> enabledCiphers() {
        return client.getCipherFactories().stream().map(NamedResource::getName).toList();
    }

    public List<String> enabledKex() {
        return client.getKeyExchangeFactories().stream().map(NamedResource::getName).toList();
    }

    private ClientSession requireSession() {
        ClientSession s = this.session;
        if (s == null || !s.isOpen()) {
            throw new IllegalStateException("Not connected");
        }
        return s;
    }

    @Override
    public synchronized void close() {
        ChannelShell channel = this.shell;
        this.shell = null;
        if (channel != null) {
            channel.close(true);
        }
        ClientSession s = this.session;
        this.session = null;
        if (s != null) {
            s.close(true);
        }
        Thread t = this.readerThread;
        this.readerThread = null;
        if (t != null) {
            t.interrupt();
        }
        client.stop();
    }
}
