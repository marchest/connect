package dev.connect.ui;

import org.junit.jupiter.api.Test;

import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import javax.swing.text.AttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.Color;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies terminal color classification (command echo yellow, errors red,
 * other output green, path-like lines yellow) without a real SSH connection.
 */
class TerminalPanelTest {

    private static final Color YELLOW = new Color(0xE5C07B);
    private static final Color GREEN = new Color(0x98C379);
    private static final Color RED = new Color(0xE06C75);
    private static final Color DEFAULT = new Color(0xDCDCDC);

    private TerminalPanel newPanel() throws Exception {
        TerminalPanel[] holder = new TerminalPanel[1];
        SwingUtilities.invokeAndWait(() -> holder[0] = new TerminalPanel(data -> { }));
        return holder[0];
    }

    private StyledDocument doc(TerminalPanel panel) throws Exception {
        Field f = TerminalPanel.class.getDeclaredField("output");
        f.setAccessible(true);
        JTextPane pane = (JTextPane) f.get(panel);
        return pane.getStyledDocument();
    }

    private Color colorAt(StyledDocument doc, int offset) {
        AttributeSet attrs = doc.getCharacterElement(offset).getAttributes();
        return StyleConstants.getForeground(attrs);
    }

    private void flush() throws Exception {
        SwingUtilities.invokeAndWait(() -> { });
    }

    @Test
    void commandEchoIsColoredYellow() throws Exception {
        TerminalPanel panel = newPanel();
        SwingUtilities.invokeAndWait(() -> panel.markSent("ls\r".getBytes(StandardCharsets.UTF_8)));
        panel.appendRemoteOutput("ls\r\n");
        flush();

        StyledDocument doc = doc(panel);
        assertEquals(YELLOW, colorAt(doc, 0));
        assertEquals(YELLOW, colorAt(doc, 1));
    }

    @Test
    void errorKeywordLineIsColoredRed() throws Exception {
        TerminalPanel panel = newPanel();
        panel.appendRemoteOutput("bash: frobnicate: command not found\n");
        flush();

        assertEquals(RED, colorAt(doc(panel), 0));
    }

    @Test
    void plainOutputLineIsColoredGreen() throws Exception {
        TerminalPanel panel = newPanel();
        panel.appendRemoteOutput("hello world\n");
        flush();

        assertEquals(GREEN, colorAt(doc(panel), 0));
    }

    @Test
    void pathLikeLineIsColoredYellow() throws Exception {
        TerminalPanel panel = newPanel();
        panel.appendRemoteOutput("/home/user/file.txt\n");
        flush();

        assertEquals(YELLOW, colorAt(doc(panel), 0));
    }

    @Test
    void promptLineWithEchoIsNotClobberedByLineClassification() throws Exception {
        TerminalPanel panel = newPanel();
        // The prompt part is real remote output; "ls\r" is our echo.
        // Classification must skip echoed lines, or the yellow echo would
        // get overwritten by green/red classification.
        SwingUtilities.invokeAndWait(() -> panel.markSent("ls\r".getBytes(StandardCharsets.UTF_8)));
        panel.appendRemoteOutput("user@host:~$ ls\r\n");
        flush();

        StyledDocument doc = doc(panel);
        assertEquals(DEFAULT, colorAt(doc, 0));
        int lsOffset = "user@host:~$ ".length();
        assertEquals(YELLOW, colorAt(doc, lsOffset));
    }

    @Test
    void unmatchedMarkSentDoesNotColorUnrelatedOutput() throws Exception {
        // If unrelated output arrives while awaiting an echo (e.g. a
        // password prompt with no echo), drop the match silently and
        // fall back to normal line classification.
        TerminalPanel panel = newPanel();
        SwingUtilities.invokeAndWait(() -> panel.markSent("secret\r".getBytes(StandardCharsets.UTF_8)));
        panel.appendRemoteOutput("Welcome back\n");
        flush();

        assertEquals(GREEN, colorAt(doc(panel), 0));
    }

    @Test
    void remoteClearScreenSequenceWipesLocalViewAndCursorReturnsToStart() throws Exception {
        // The ESC[H ESC[2J sequence from "clear"/"cls" should wipe prior
        // content and show new output from offset 0, as if the cursor
        // truly moved back to the start.
        TerminalPanel panel = newPanel();
        panel.appendRemoteOutput("eski çıktı satırı\n");
        flush();

        panel.appendRemoteOutput("\u001B[H\u001B[2Jyeni çıktı\n");
        flush();

        StyledDocument doc = doc(panel);
        String text = doc.getText(0, doc.getLength());
        assertEquals("yeni çıktı\n", text);
    }

    @Test
    void applyAppearanceUpdatesDefaultColorButKeepsSemanticColors() throws Exception {
        TerminalPanel panel = newPanel();
        panel.appendRemoteOutput("hello world\n"); // green (success)
        panel.appendRemoteOutput("bash: nope: command not found\n"); // red (error)
        flush();

        Color newForeground = new Color(0x112233);
        SwingUtilities.invokeAndWait(() -> panel.applyAppearance(
                new TerminalAppearance(panel.getAppearance().font(), Color.BLACK, newForeground)));
        flush();

        StyledDocument doc = doc(panel);
        // Green/red lines must keep their semantic color
        assertEquals(GREEN, colorAt(doc, 0));
        int errorLineOffset = "hello world\n".length();
        assertEquals(RED, colorAt(doc, errorLineOffset));
    }
}
