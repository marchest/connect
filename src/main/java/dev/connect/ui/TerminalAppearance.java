package dev.connect.ui;

import java.awt.Color;
import java.awt.Font;

/** Terminal appearance: font/size, background, and default text color. */
public record TerminalAppearance(Font font, Color background, Color foreground) {

    public static TerminalAppearance defaults() {
        return new TerminalAppearance(
                new Font(Font.MONOSPACED, Font.PLAIN, 13),
                new Color(0x1E1E1E),
                new Color(0xDCDCDC));
    }
}
