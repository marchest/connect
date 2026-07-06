package dev.connect.session;

import dev.connect.ssh.SshConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Stores saved SSH sessions in {@code ~/.config/connect/sessions.properties}.
 * Passwords and key passphrases are never written to disk.
 */
public final class SessionStore {

    private final Path file;

    public SessionStore() {
        this(defaultPath());
    }

    public SessionStore(Path file) {
        this.file = file;
    }

    public static Path defaultPath() {
        return Path.of(System.getProperty("user.home"), ".config", "connect", "sessions.properties");
    }

    public synchronized List<SessionProfile> load() {
        List<SessionProfile> sessions = new ArrayList<>();
        if (!Files.exists(file)) {
            return sessions;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read sessions: " + file, e);
        }
        int count = parseInt(props.getProperty("count"), 0);
        for (int i = 0; i < count; i++) {
            String prefix = "session." + i + ".";
            String name = props.getProperty(prefix + "name");
            String host = props.getProperty(prefix + "host");
            if (name == null || host == null) {
                continue;
            }
            int port = parseInt(props.getProperty(prefix + "port"), 22);
            String username = props.getProperty(prefix + "username", "");
            SshConfig.AuthMethod method;
            try {
                method = SshConfig.AuthMethod.valueOf(
                        props.getProperty(prefix + "method", "PASSWORD"));
            } catch (IllegalArgumentException e) {
                method = SshConfig.AuthMethod.PASSWORD;
            }
            String keyPath = props.getProperty(prefix + "keyPath");
            sessions.add(new SessionProfile(name, host, port, username, method,
                    (keyPath == null || keyPath.isBlank()) ? null : keyPath));
        }
        return sessions;
    }

    public synchronized void save(List<SessionProfile> sessions) {
        Properties props = new Properties();
        props.setProperty("count", String.valueOf(sessions.size()));
        for (int i = 0; i < sessions.size(); i++) {
            SessionProfile s = sessions.get(i);
            String prefix = "session." + i + ".";
            props.setProperty(prefix + "name", s.name());
            props.setProperty(prefix + "host", s.host());
            props.setProperty(prefix + "port", String.valueOf(s.port()));
            props.setProperty(prefix + "username", s.username());
            props.setProperty(prefix + "method", s.method().name());
            props.setProperty(prefix + "keyPath", s.keyPath() == null ? "" : s.keyPath());
        }
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "Connect SSH oturumlari - parola/anahtar parolasi saklanmaz");
            }
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystems (Windows, etc.)
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not save sessions: " + file, e);
        }
    }

    private static int parseInt(String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
