package dev.connect.session;

import dev.connect.ssh.SshConfig;

/**
 * Connection info stored in the session list on the left panel. Password
 * and key passphrase are deliberately excluded; these are re-entered on
 * each connection.
 */
public record SessionProfile(String name, String host, int port, String username,
                              SshConfig.AuthMethod method, String keyPath) {

    public SessionProfile {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Session name cannot be empty");
        }
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Server address cannot be empty");
        }
    }

    @Override
    public String toString() {
        return name + "  (" + username + "@" + host + ":" + port + ")";
    }
}
