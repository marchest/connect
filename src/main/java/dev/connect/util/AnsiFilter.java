package dev.connect.util;

/**
 * Strips ANSI/VT100 escape sequences and harmful control characters from
 * terminal output. Keeps state to correctly handle escape sequences split
 * across chunks; the same instance must be reused for a whole connection.
 *
 * <p>When the screen-erase sequence (ED - Erase in Display, "ESC [ ... J")
 * is recognized, a form-feed (0x0C) character is appended to the output.
 * This character never occurs in raw input otherwise (it's already dropped
 * by {@link #handleText} below), so it can safely be used as a "clear
 * screen" signal for {@code TerminalPanel}.</p>
 */
public final class AnsiFilter {

    /** Marker character used as the clear-screen signal; never appears in raw input. */
    public static final char CLEAR_SCREEN_SIGNAL = '\f';

    private enum State { TEXT, ESC, CSI, OSC, OSC_ESC, SKIP_ONE }

    private State state = State.TEXT;
    private boolean pendingCr;
    private final StringBuilder csiParams = new StringBuilder();

    /** Filters the given chunk and returns the displayable text. */
    public String filter(String chunk) {
        StringBuilder out = new StringBuilder(chunk.length());
        for (int i = 0; i < chunk.length(); i++) {
            char c = chunk.charAt(i);
            switch (state) {
                case TEXT -> handleText(c, out);
                case ESC -> handleEsc(c);
                case CSI -> handleCsi(c, out);
                case OSC -> {
                    if (c == 0x07) { // terminated by BEL
                        state = State.TEXT;
                    } else if (c == 0x1B) { // can also be terminated by ESC \ (ST)
                        state = State.OSC_ESC;
                    }
                }
                case OSC_ESC -> state = (c == '\\') ? State.TEXT : State.OSC;
                case SKIP_ONE -> state = State.TEXT;
            }
        }
        return out.toString();
    }

    private void handleText(char c, StringBuilder out) {
        if (pendingCr) {
            pendingCr = false;
            if (c == '\n') {
                out.append('\n');
                return;
            }
            out.append('\n');
            // fall through to process c normally
        }
        switch (c) {
            case 0x1B -> state = State.ESC;
            case '\r' -> pendingCr = true;
            case '\n', '\t', '\b' -> out.append(c);
            default -> {
                if (c >= 0x20 || c == 0) {
                    if (c != 0x7F && c != 0) {
                        out.append(c);
                    }
                }
                // other control characters (BEL, etc.) are dropped
            }
        }
    }

    private void handleEsc(char c) {
        switch (c) {
            case '[' -> {
                state = State.CSI;
                csiParams.setLength(0);
            }
            case ']' -> state = State.OSC;
            case '(', ')', '#' -> state = State.SKIP_ONE; // character set selection, etc.
            default -> state = State.TEXT; // single-char escape, drop
        }
    }

    private void handleCsi(char c, StringBuilder out) {
        if (c >= 0x30 && c <= 0x3F) {
            // Parameter bytes (digits, ';', '?', etc.)
            csiParams.append(c);
            return;
        }
        if (c >= 0x40 && c <= 0x7E) {
            // Final byte: sequence complete
            if (c == 'J') {
                // ED (Erase in Display): the screen-clear sequence produced
                // by "clear"/"cls"; accepted regardless of parameter (even
                // empty/"0" usually clears the whole screen in practice,
                // paired with a cursor-home sequence).
                out.append(CLEAR_SCREEN_SIGNAL);
            }
            state = State.TEXT;
        }
        // Intermediate bytes in 0x20-0x2F are ignored (rarely used)
    }
}
