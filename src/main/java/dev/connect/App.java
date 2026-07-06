package dev.connect;

import com.formdev.flatlaf.FlatLightLaf;
import dev.connect.ssh.HostKeyPrompt;
import dev.connect.ssh.SshEngine;
import dev.connect.ui.MainWindow;
import dev.connect.util.AppLog;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.security.Security;
import java.util.Arrays;

/** Application entry point. */
public final class App {

    private App() {
    }

    public static void main(String[] args) {
        Thread.setDefaultUncaughtExceptionHandler((thread, e) ->
                AppLog.error("Uncaught error (" + thread.getName() + ")", e));

        if (Arrays.asList(args).contains("--algorithms")) {
            printAlgorithms();
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("No graphical environment found. This application requires a desktop.");
            System.exit(1);
        }
        AppLog.info("Connect started. Log file: " + AppLog.filePath());
        applyModernLookAndFeel();
        SwingUtilities.invokeLater(() -> new MainWindow().setVisible(true));
    }

    /** Applies a modern, flat look and feel based on FlatLaf. */
    private static void applyModernLookAndFeel() {
        UIManager.put("Button.arc", 8);
        UIManager.put("Component.arc", 8);
        UIManager.put("TextComponent.arc", 8);
        UIManager.put("ProgressBar.arc", 8);
        UIManager.put("CheckBox.arc", 4);
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("ScrollBar.width", 12);
        UIManager.put("TabbedPane.showTabSeparators", true);
        try {
            FlatLightLaf.setup();
        } catch (Exception ignored) {
            // Fall back to the default look and feel
        }
    }

    /** Prints the enabled crypto algorithms, for diagnosing connection issues. */
    private static void printAlgorithms() {
        HostKeyPrompt rejectAll = new HostKeyPrompt() {
            @Override
            public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
                return false;
            }

            @Override
            public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
                return false;
            }
        };
        try (SshEngine engine = new SshEngine(rejectAll,
                Files.createTempFile("connect-kh", ""))) {
            System.out.println("Bouncy Castle provider: "
                    + (Security.getProvider("BC") != null ? "loaded" : "MISSING"));
            System.out.println("Key exchange: " + String.join(", ", engine.enabledKex()));
            System.out.println("Ciphers: " + String.join(", ", engine.enabledCiphers()));
        } catch (Exception e) {
            System.err.println("Could not obtain algorithm list: " + e);
            System.exit(1);
        }
    }
}
