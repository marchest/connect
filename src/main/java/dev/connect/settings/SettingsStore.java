package dev.connect.settings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Properties;

/** Simple key/value application settings: {@code ~/.config/connect/settings.properties} */
public final class SettingsStore {

    private final Path file;

    public SettingsStore() {
        this(defaultPath());
    }

    public SettingsStore(Path file) {
        this.file = file;
    }

    public static Path defaultPath() {
        return Path.of(System.getProperty("user.home"), ".config", "connect", "settings.properties");
    }

    public synchronized String get(String key) {
        return load().getProperty(key);
    }

    public synchronized void put(String key, String value) {
        Properties props = load();
        props.setProperty(key, value);
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "Connect ayarlari");
            }
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystems (Windows, etc.)
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not save settings: " + file, e);
        }
    }

    private Properties load() {
        Properties props = new Properties();
        if (Files.exists(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            } catch (IOException e) {
                throw new IllegalStateException("Could not read settings: " + file, e);
            }
        }
        return props;
    }
}
