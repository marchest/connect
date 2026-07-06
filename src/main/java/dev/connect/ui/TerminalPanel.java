package dev.connect.ui;

import dev.connect.util.AnsiFilter;

import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Terminal view: a single output area both shows text from the remote server
 * and forwards keystrokes typed directly into it to the remote shell (there
 * is no separate input box). Supports mouse selection and copy/paste/clear
 * via the right-click menu. Not a full VT100 emulator; ANSI sequences are
 * filtered out and plain text is shown.
 *
 * <p>Coloring is heuristic, not backed by real shell integration (exit code,
 * PS1 hook, etc.): characters recognized as echoes of bytes we sent, plus
 * path-like lines ("/", "."), are yellow; lines with keywords like "error" or
 * "permission denied" are red; everything else is green. Misclassification
 * can happen.</p>
 */
public final class TerminalPanel extends JPanel {

    private static final int MAX_CHARS = 400_000;

    private static final Pattern ERROR_PATTERN = Pattern.compile(
            "(?i)\\b(error|not found|no such file|permission denied|cannot|failed|denied|"
                    + "invalid|command not found|syntax error|fatal|traceback|exception|refused|"
                    + "unable to)\\b");
    private static final Pattern PATH_LIKE_PATTERN =
            Pattern.compile("^[A-Za-z0-9._~-]*[/.][A-Za-z0-9._/~-]*$");

    private final JTextPane output = new JTextPane();
    private final AnsiFilter filter = new AnsiFilter();

    private TerminalAppearance appearance = TerminalAppearance.defaults();
    private AttributeSet defaultStyle;
    private AttributeSet commandStyle;
    private AttributeSet pathStyle;
    private AttributeSet successStyle;
    private AttributeSet errorStyle;

    private static final int ECHO_SCAN_SLACK = 500;

    /** Full text we sent but haven't seen echoed back from the server yet. */
    private final StringBuilder pendingEcho = new StringBuilder();
    /** Raw text accumulated so far while searching for pendingEcho (to find a suffix match). */
    private final StringBuilder echoScan = new StringBuilder();
    /** Non-echo content of the current line (not yet terminated by '\n'). */
    private final StringBuilder lineBuffer = new StringBuilder();
    private int lineStartOffset = 0;
    private boolean lineHadEcho = false;

    private volatile boolean inputEnabled = false;

    /** Keystrokes typed into the terminal are delivered here as raw bytes to send to the remote shell. */
    public TerminalPanel(Consumer<byte[]> onInput) {
        super(new BorderLayout());

        output.setEditable(false);
        output.setFocusable(true);
        applyAppearance(appearance);

        output.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                output.getCaret().setVisible(true);
            }
        });

        output.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (!inputEnabled) {
                    return;
                }
                byte[] seq = specialKeyBytes(e);
                if (seq != null) {
                    e.consume();
                    onInput.accept(seq);
                }
            }

            @Override
            public void keyTyped(KeyEvent e) {
                if (!inputEnabled) {
                    return;
                }
                char ch = e.getKeyChar();
                if (ch == KeyEvent.CHAR_UNDEFINED || ch < 0x20 || ch == 0x7F) {
                    return; // Enter/Backspace/Tab/control chars are handled in keyPressed
                }
                e.consume();
                onInput.accept(String.valueOf(ch).getBytes(StandardCharsets.UTF_8));
            }
        });

        output.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                maybeShowPopup(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeShowPopup(e);
            }

            private void maybeShowPopup(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    buildPopupMenu(onInput).show(output, e.getX(), e.getY());
                }
            }
        });

        JScrollPane scroll = new JScrollPane(output,
                JScrollPane.VERTICAL_SCROLLBAR_ALWAYS,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        add(scroll, BorderLayout.CENTER);
    }

    private static AttributeSet styleFor(Font font, Color color) {
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        StyleConstants.setForeground(attrs, color);
        StyleConstants.setFontFamily(attrs, font.getFamily());
        StyleConstants.setFontSize(attrs, font.getSize());
        return attrs;
    }

    /**
     * Applies the terminal font and colors. Already-written text also gets
     * the new font, and its color is updated only where it was still the old
     * default (semantic colors like command echo/error/success are kept).
     */
    public void applyAppearance(TerminalAppearance newAppearance) {
        Color oldForeground = defaultStyle == null ? null : appearance.foreground();
        Font font = newAppearance.font();

        this.appearance = newAppearance;
        output.setFont(font);
        output.setBackground(newAppearance.background());
        output.setForeground(newAppearance.foreground());
        output.setCaretColor(newAppearance.foreground());

        defaultStyle = styleFor(font, newAppearance.foreground());
        commandStyle = styleFor(font, new Color(0xE5C07B));
        pathStyle = styleFor(font, new Color(0xE5C07B));
        successStyle = styleFor(font, new Color(0x98C379));
        errorStyle = styleFor(font, new Color(0xE06C75));

        StyledDocument doc = output.getStyledDocument();
        if (doc.getLength() > 0) {
            SimpleAttributeSet fontOnly = new SimpleAttributeSet();
            StyleConstants.setFontFamily(fontOnly, font.getFamily());
            StyleConstants.setFontSize(fontOnly, font.getSize());
            doc.setCharacterAttributes(0, doc.getLength(), fontOnly, false);
            if (oldForeground != null && !oldForeground.equals(newAppearance.foreground())) {
                recolorMatchingForeground(doc, oldForeground, newAppearance.foreground());
            }
        }
    }

    public TerminalAppearance getAppearance() {
        return appearance;
    }

    /** Moves only text still in the old default color to the new color (preserves yellow/red/green). */
    private static void recolorMatchingForeground(StyledDocument doc, Color oldColor, Color newColor) {
        int offset = 0;
        int length = doc.getLength();
        SimpleAttributeSet replacement = new SimpleAttributeSet();
        StyleConstants.setForeground(replacement, newColor);
        while (offset < length) {
            var element = doc.getCharacterElement(offset);
            int end = Math.max(element.getEndOffset(), offset + 1);
            AttributeSet attrs = element.getAttributes();
            if (oldColor.equals(StyleConstants.getForeground(attrs))) {
                doc.setCharacterAttributes(offset, end - offset, replacement, false);
            }
            offset = end;
        }
    }

    private JPopupMenu buildPopupMenu(Consumer<byte[]> onInput) {
        JPopupMenu menu = new JPopupMenu();

        JMenuItem copy = new JMenuItem("Copy");
        copy.setEnabled(output.getSelectedText() != null);
        copy.addActionListener(e -> output.copy());
        menu.add(copy);

        JMenuItem paste = new JMenuItem("Paste");
        paste.setEnabled(inputEnabled);
        paste.addActionListener(e -> pasteClipboard(onInput));
        menu.add(paste);

        menu.addSeparator();

        JMenuItem clearItem = new JMenuItem("Clear");
        clearItem.addActionListener(e -> clear());
        menu.add(clearItem);

        return menu;
    }

    private void pasteClipboard(Consumer<byte[]> onInput) {
        Clipboard clipboard = Toolkit.getDefaultToolkit().getSystemClipboard();
        try {
            Object data = clipboard.getData(DataFlavor.stringFlavor);
            if (data instanceof String text && !text.isEmpty()) {
                onInput.accept(text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (UnsupportedFlavorException | IOException ignored) {
            // No text on the clipboard
        }
    }

    /** Converts special keys (arrows, Enter, Backspace, Tab, Ctrl+letter) into ANSI/control bytes. */
    private static byte[] specialKeyBytes(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.VK_ENTER: return new byte[]{'\r'};
            case KeyEvent.VK_BACK_SPACE: return new byte[]{0x7F};
            case KeyEvent.VK_TAB: return new byte[]{'\t'};
            case KeyEvent.VK_ESCAPE: return new byte[]{0x1B};
            case KeyEvent.VK_UP: return escapeSeq('A');
            case KeyEvent.VK_DOWN: return escapeSeq('B');
            case KeyEvent.VK_RIGHT: return escapeSeq('C');
            case KeyEvent.VK_LEFT: return escapeSeq('D');
            case KeyEvent.VK_HOME: return escapeSeq('H');
            case KeyEvent.VK_END: return escapeSeq('F');
            case KeyEvent.VK_DELETE: return new byte[]{0x1B, '[', '3', '~'};
            default:
                break;
        }
        if (e.isControlDown() && code >= KeyEvent.VK_A && code <= KeyEvent.VK_Z) {
            return new byte[]{(byte) (code - KeyEvent.VK_A + 1)};
        }
        return null;
    }

    private static byte[] escapeSeq(char suffix) {
        return new byte[]{0x1B, '[', (byte) suffix};
    }

    /** Handles raw output from the server; safe to call from any thread. */
    public void appendRemoteOutput(String rawChunk) {
        String text = filter.filter(rawChunk);
        if (text.isEmpty()) {
            return;
        }
        SwingUtilities.invokeLater(() -> appendFiltered(text));
    }

    /** Writes a local status message (connected, error, etc.). */
    public void appendStatus(String message) {
        SwingUtilities.invokeLater(() -> appendFiltered("\n[connect] " + message + "\n"));
    }

    /**
     * Records bytes just sent to the server; shown in command color (yellow)
     * once echoed back from the server.
     */
    public void markSent(byte[] data) {
        // AnsiFilter collapses \r\n / lone \r into a single '\n'; without the
        // same normalization here, the expected echo would never match.
        pendingEcho.append(new String(data, StandardCharsets.UTF_8).replace('\r', '\n'));
    }

    private void appendFiltered(String text) {
        StyledDocument doc = output.getStyledDocument();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == AnsiFilter.CLEAR_SCREEN_SIGNAL) {
                // Translates the remote "clear"/"cls" (or a TUI app's
                // screen-clear sequence) into an actual local clear; the
                // cursor naturally returns to the start.
                clear();
                doc = output.getStyledDocument();
            } else if (c == '\b') {
                if (doc.getLength() > 0) {
                    try {
                        doc.remove(doc.getLength() - 1, 1);
                    } catch (BadLocationException ignored) {
                        // safe to ignore
                    }
                }
                if (lineBuffer.length() > 0) {
                    lineBuffer.setLength(lineBuffer.length() - 1);
                }
            } else {
                appendChar(doc, c);
            }
        }
        trimIfNeeded(doc);
        output.setCaretPosition(doc.getLength());
    }

    private void appendChar(StyledDocument doc, char c) {
        try {
            doc.insertString(doc.getLength(), String.valueOf(c), defaultStyle);
        } catch (BadLocationException ignored) {
            // safe to ignore
        }
        if (c != '\n') {
            lineBuffer.append(c);
        }

        if (pendingEcho.length() > 0) {
            echoScan.append(c);
            String expected = pendingEcho.toString();
            if (endsWith(echoScan, expected)) {
                // Echo found after any prompt text already on this line;
                // color only the matching tail yellow, leave the prompt as-is.
                int matchLen = expected.length();
                doc.setCharacterAttributes(doc.getLength() - matchLen, matchLen, commandStyle, true);
                lineBuffer.setLength(Math.max(0, lineBuffer.length() - matchLen));
                lineHadEcho = true;
                pendingEcho.setLength(0);
                echoScan.setLength(0);
            } else if (echoScan.length() > expected.length() + ECHO_SCAN_SLACK) {
                // No match found within a reasonable window (e.g. a prompt
                // with no echo, like a password prompt); give up on this echo.
                pendingEcho.setLength(0);
                echoScan.setLength(0);
            }
        }

        if (c == '\n') {
            if (!lineHadEcho) {
                classifyAndColorLine(doc);
            }
            lineStartOffset = doc.getLength();
            lineBuffer.setLength(0);
            lineHadEcho = false;
        }
    }

    private static boolean endsWith(StringBuilder haystack, String suffix) {
        int hLen = haystack.length();
        int sLen = suffix.length();
        if (sLen > hLen) {
            return false;
        }
        for (int i = 0; i < sLen; i++) {
            if (haystack.charAt(hLen - sLen + i) != suffix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** Classifies and colors a completed line with no echo (fully server-originated). */
    private void classifyAndColorLine(StyledDocument doc) {
        int length = doc.getLength() - lineStartOffset - 1; // excludes '\n'
        if (length <= 0) {
            return;
        }
        String line = lineBuffer.toString();
        if (line.isBlank()) {
            return;
        }
        AttributeSet style;
        if (ERROR_PATTERN.matcher(line).find()) {
            style = errorStyle;
        } else if (PATH_LIKE_PATTERN.matcher(line.trim()).matches()) {
            style = pathStyle;
        } else {
            style = successStyle;
        }
        doc.setCharacterAttributes(lineStartOffset, length, style, true);
    }

    private void trimIfNeeded(StyledDocument doc) {
        int excess = doc.getLength() - MAX_CHARS;
        if (excess > 0) {
            try {
                doc.remove(0, excess);
            } catch (BadLocationException ignored) {
                // safe to ignore
            }
            lineStartOffset = Math.max(0, lineStartOffset - excess);
        }
    }

    /** Clears the local view (does not affect remote server state). */
    public void clear() {
        output.setText("");
        lineStartOffset = 0;
        lineBuffer.setLength(0);
        lineHadEcho = false;
        pendingEcho.setLength(0);
        echoScan.setLength(0);
    }

    public void focusTerminal() {
        output.requestFocusInWindow();
    }

    public void setInputEnabled(boolean enabled) {
        this.inputEnabled = enabled;
    }
}
