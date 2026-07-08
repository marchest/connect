package dev.connect.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Verifies normalization of model output (fences, backticks, extra lines). */
class GeminiCommandCorrectorTest {

    @Test
    void plainCommandPassesThrough() {
        assertEquals("ls -la", GeminiCommandCorrector.sanitize("ls -la"));
        assertEquals("ls -la", GeminiCommandCorrector.sanitize("  ls -la \n"));
    }

    @Test
    void codeFencesAreStripped() {
        assertEquals("ls -la", GeminiCommandCorrector.sanitize("```bash\nls -la\n```"));
        assertEquals("ls -la", GeminiCommandCorrector.sanitize("```\nls -la\n```"));
    }

    @Test
    void inlineBackticksAreStripped() {
        assertEquals("grep error /var/log/syslog",
                GeminiCommandCorrector.sanitize("`grep error /var/log/syslog`"));
    }

    @Test
    void onlyFirstNonBlankLineIsKept() {
        assertEquals("df -h", GeminiCommandCorrector.sanitize("df -h\nThis shows disk usage."));
        assertEquals("df -h", GeminiCommandCorrector.sanitize("\n\ndf -h\nextra"));
    }

    @Test
    void nullAndEmptyBecomeEmptyString() {
        assertEquals("", GeminiCommandCorrector.sanitize(null));
        assertEquals("", GeminiCommandCorrector.sanitize("   "));
        assertEquals("", GeminiCommandCorrector.sanitize("```\n```"));
    }
}
