package dev.connect.util;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Simple file-based logging: {@code ~/.config/connect/connect.log}. Keeps a
 * persistent record so errors can be inspected even when launched without a
 * console window.
 */
public final class AppLog {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Path FILE = Path.of(System.getProperty("user.home"), ".config", "connect", "connect.log");

    private AppLog() {
    }

    public static Path filePath() {
        return FILE;
    }

    public static synchronized void info(String message) {
        write("BILGI", message, null);
    }

    public static synchronized void error(String message, Throwable t) {
        write("HATA", message, t);
    }

    private static void write(String level, String message, Throwable t) {
        String header = "[" + LocalDateTime.now().format(TIMESTAMP) + "] [" + level + "] " + message;
        System.err.println(header);

        StringBuilder body = new StringBuilder(header).append(System.lineSeparator());
        if (t != null) {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            System.err.print(sw);
            body.append(sw);
        }
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, body.toString(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // If the log file can't be written, continue silently; console output already happened.
        }
    }
}
