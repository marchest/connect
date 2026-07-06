package dev.connect.ssh;

import java.nio.file.Path;

/** Parameters for an SSH connection. */
public record SshConfig(String host, int port, String username, AuthMethod method, Path keyPath) {

    public enum AuthMethod {
        PASSWORD,
        PUBLIC_KEY
    }

    public SshConfig {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Server address cannot be empty");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Port must be between 1 and 65535");
        }
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Username cannot be empty");
        }
        if (method == AuthMethod.PUBLIC_KEY && keyPath == null) {
            throw new IllegalArgumentException("Please select a key file");
        }
    }
}
