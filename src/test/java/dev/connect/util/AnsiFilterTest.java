package dev.connect.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AnsiFilterTest {

    private static final String ESC = "\u001B";
    private static final String BEL = "\u0007";

    @Test
    void plainTextPassesThrough() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("merhaba dünya\n", f.filter("merhaba dünya\r\n"));
    }

    @Test
    void csiColorCodesAreStripped() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("hata", f.filter(ESC + "[31mhata" + ESC + "[0m"));
    }

    @Test
    void oscTitleSequenceIsStripped() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("kabuk", f.filter(ESC + "]0;pencere başlığı" + BEL + "kabuk"));
    }

    @Test
    void oscTerminatedByStIsStripped() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("kabuk", f.filter(ESC + "]0;başlık" + ESC + "\\kabuk"));
    }

    @Test
    void escapeSplitAcrossChunksIsHandled() {
        AnsiFilter f = new AnsiFilter();
        String part1 = f.filter("abc" + ESC + "[3");
        String part2 = f.filter("1mdef");
        assertEquals("abcdef", part1 + part2);
    }

    @Test
    void loneCarriageReturnBecomesNewline() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("ilerleme %10\nilerleme %20", f.filter("ilerleme %10\rilerleme %20"));
    }

    @Test
    void bellAndOtherControlCharsAreDropped() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("sessiz", f.filter("ses" + BEL + "siz"));
    }

    @Test
    void backspaceIsPreserved() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("ab\b", f.filter("ab\b"));
    }

    @Test
    void eraseDisplaySequenceEmitsClearSignal() {
        AnsiFilter f = new AnsiFilter();
        String result = f.filter(ESC + "[2J" + "sonra");
        assertEquals(AnsiFilter.CLEAR_SCREEN_SIGNAL + "sonra", result);
    }

    @Test
    void cursorHomeWithoutEraseDoesNotEmitClearSignal() {
        AnsiFilter f = new AnsiFilter();
        assertEquals("metin", f.filter(ESC + "[H" + "metin"));
    }

    @Test
    void typicalClearCommandSequenceEmitsSingleClearSignal() {
        AnsiFilter f = new AnsiFilter();
        // A real "clear"/"cls" command usually moves the cursor home first, then erases the screen
        String result = f.filter(ESC + "[H" + ESC + "[2J");
        assertEquals(String.valueOf(AnsiFilter.CLEAR_SCREEN_SIGNAL), result);
    }
}
