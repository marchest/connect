package dev.connect.voice;

/**
 * Cleans up a voice-dictated shell command that speech-to-text may have
 * garbled (e.g. "grab error var log messages" -> "grep error /var/log/messages").
 * The corrected text is only a suggestion: callers must show it to the user
 * and get explicit confirmation before executing it.
 */
public interface CommandCorrector {

    /**
     * Returns the most likely intended shell command for the raw transcript.
     * Called from a background thread; may block on network I/O.
     */
    String correct(String rawCommand) throws Exception;
}
