package dev.connect.ssh;

/**
 * Decisions the user is asked to make during host-key verification.
 * Implemented by the application's UI layer.
 */
public interface HostKeyPrompt {

    /**
     * A server key never seen before (TOFU - trust on first use).
     *
     * @return {@code true} if the user accepts the key; if accepted, the
     *         key is saved to the known_hosts file.
     */
    boolean acceptUnknownKey(String host, String keyType, String fingerprint);

    /**
     * The server's key does NOT match the saved one. May indicate a
     * man-in-the-middle (MITM) attack.
     *
     * @return {@code true} if the user knowingly accepts the risk and
     *         continues. Even if accepted, known_hosts is not updated;
     *         trust applies only to this session.
     */
    boolean acceptChangedKey(String host, String keyType, String fingerprint);
}
