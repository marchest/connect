package dev.connect.ui;

import dev.connect.settings.SettingsStore;
import dev.connect.util.AppLog;
import dev.connect.voice.GeminiCommandCorrector;
import dev.connect.voice.VoiceCommandEngine;
import dev.connect.voice.VoiceCommandEngine.State;

import javax.sound.sampled.LineUnavailableException;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Voice command bar: activated by the "hey" wake word, it shows the spoken
 * command live. Saying "send it" first runs the transcript through the Gemini
 * command corrector (Vertex AI, same service-account key as speech); the
 * corrected command is shown in the box and only sent after a second "send it"
 * confirmation. The text field can also be edited by hand: if speech-to-text
 * mishears (or the microphone cannot be opened at all), you can type the
 * command and press Enter or click "Send".
 */
public final class VoiceCommandBar extends JPanel {

    private static final String LANGUAGE_CODE = "en-US";
    private static final String CREDENTIALS_SETTING_KEY = "googleCredentialsPath";
    /** Set to "off" in settings.properties to disable Gemini command correction. */
    private static final String CORRECTION_SETTING_KEY = "voice.correction";
    private static final String CORRECTION_MODEL_KEY = "voice.correctionModel";
    private static final String CORRECTION_LOCATION_KEY = "voice.correctionLocation";
    private static final String DEFAULT_CORRECTION_MODEL = "gemini-2.5-flash";
    private static final String DEFAULT_CORRECTION_LOCATION = "us-central1";
    private static final String IDLE_PLACEHOLDER =
            "Say 'hey', or type a command and press Enter";
    private static final String LISTENING_PLACEHOLDER = "Listening…";
    private static final String MIC_ON = "Turn mic on";
    private static final String MIC_OFF = "Turn mic off";
    private static final String STATUS_OFF = "Off";

    private final SettingsStore settings;
    private final Consumer<byte[]> onSend;
    private final Consumer<String> onStatus;

    private final JLabel statusLabel = new JLabel(STATUS_OFF);
    private final JTextField transcriptField = new JTextField();
    private final JButton sendButton = new JButton("Send");
    private final JButton micToggle = new JButton(MIC_ON);

    private VoiceCommandEngine engine;
    private GeminiCommandCorrector corrector;
    private boolean muted = true;
    private volatile boolean userEditing = false;

    public VoiceCommandBar(SettingsStore settings, Consumer<byte[]> onSend, Consumer<String> onStatus) {
        super(new BorderLayout(8, 0));
        this.settings = settings;
        this.onSend = onSend;
        this.onStatus = onStatus;

        setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));

        statusLabel.setForeground(Color.GRAY);
        statusLabel.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 8));

        transcriptField.putClientProperty("JTextField.placeholderText", IDLE_PLACEHOLDER);
        transcriptField.setEnabled(false);
        transcriptField.addActionListener(e -> sendManualCommand());
        transcriptField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                userEditing = true;
            }

            @Override
            public void focusLost(FocusEvent e) {
                userEditing = false;
            }
        });

        sendButton.setEnabled(false);
        sendButton.addActionListener(e -> sendManualCommand());

        micToggle.setEnabled(false);
        micToggle.addActionListener(e -> toggleMute());

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.add(sendButton);
        actions.add(micToggle);

        add(statusLabel, BorderLayout.WEST);
        add(transcriptField, BorderLayout.CENTER);
        add(actions, BorderLayout.EAST);
    }

    /** Called once the SSH connection is established: enables the text field and starts the mic unless muted. */
    public void onConnected() {
        transcriptField.setEnabled(true);
        sendButton.setEnabled(true);
        micToggle.setEnabled(true);
        muted = false;
        micToggle.setText(MIC_OFF);
        startEngine();
    }

    /** Called on disconnect: stops the mic and resets the bar. */
    public void onDisconnected() {
        stopEngine();
        micToggle.setEnabled(false);
        micToggle.setText(MIC_ON);
        transcriptField.setEnabled(false);
        sendButton.setEnabled(false);
        transcriptField.putClientProperty("JTextField.placeholderText", IDLE_PLACEHOLDER);
        transcriptField.setText("");
        setStatus(STATUS_OFF, Color.GRAY);
    }

    /** Sends the text field's content to the server as-is (even if manually edited). */
    private void sendManualCommand() {
        String text = transcriptField.getText().trim();
        if (text.isEmpty()) {
            return;
        }
        onStatus.accept("Command sent: " + text);
        onSend.accept((text + "\r").getBytes(StandardCharsets.UTF_8));
        transcriptField.setText("");
        if (engine != null) {
            engine.resetToWaiting();
        }
    }

    private void toggleMute() {
        if (muted) {
            muted = false;
            micToggle.setText(MIC_OFF);
            startEngine();
        } else {
            muted = true;
            micToggle.setText(MIC_ON);
            stopEngine();
            transcriptField.putClientProperty("JTextField.placeholderText", IDLE_PLACEHOLDER);
            transcriptField.setText("");
            setStatus(STATUS_OFF, Color.GRAY);
        }
    }

    private void startEngine() {
        Path credentialsFile = resolveCredentialsFile();
        if (credentialsFile == null) {
            muted = true;
            micToggle.setText(MIC_ON);
            return;
        }
        corrector = buildCorrector(credentialsFile);
        engine = new VoiceCommandEngine(credentialsFile, LANGUAGE_CODE, corrector,
                this::handleStateChange, this::handleTranscript, this::handleCommandReady, this::handleError);
        try {
            engine.start();
        } catch (LineUnavailableException e) {
            AppLog.error("Could not start microphone", e);
            onStatus.accept("Could not start microphone: " + e.getMessage());
            stopEngine();
            muted = true;
            micToggle.setText(MIC_ON);
            setStatus(STATUS_OFF, Color.GRAY);
        }
    }

    /** Gemini corrector using the same service-account key; null when disabled in settings. */
    private GeminiCommandCorrector buildCorrector(Path credentialsFile) {
        if ("off".equalsIgnoreCase(settings.get(CORRECTION_SETTING_KEY))) {
            return null;
        }
        String model = settings.get(CORRECTION_MODEL_KEY);
        String location = settings.get(CORRECTION_LOCATION_KEY);
        return new GeminiCommandCorrector(credentialsFile,
                model != null ? model : DEFAULT_CORRECTION_MODEL,
                location != null ? location : DEFAULT_CORRECTION_LOCATION);
    }

    private void stopEngine() {
        VoiceCommandEngine e = this.engine;
        this.engine = null;
        if (e != null) {
            e.stop();
        }
        GeminiCommandCorrector c = this.corrector;
        this.corrector = null;
        if (c != null) {
            c.close();
        }
    }

    private Path resolveCredentialsFile() {
        String stored = settings.get(CREDENTIALS_SETTING_KEY);
        if (stored != null) {
            Path path = Path.of(stored);
            if (Files.exists(path)) {
                return path;
            }
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select the Google Cloud service account JSON key");
        chooser.setFileFilter(new FileNameExtensionFilter("JSON key file", "json"));
        int choice = chooser.showOpenDialog(this);
        if (choice != JFileChooser.APPROVE_OPTION) {
            return null;
        }
        File file = chooser.getSelectedFile();
        settings.put(CREDENTIALS_SETTING_KEY, file.getAbsolutePath());
        return file.toPath();
    }

    private void handleStateChange(State state) {
        SwingUtilities.invokeLater(() -> {
            switch (state) {
                case WAITING_FOR_WAKE -> {
                    transcriptField.putClientProperty("JTextField.placeholderText", IDLE_PLACEHOLDER);
                    setStatus("Waiting", new Color(0x2F80ED));
                }
                case CAPTURING_COMMAND -> {
                    transcriptField.putClientProperty("JTextField.placeholderText", LISTENING_PLACEHOLDER);
                    transcriptField.setText("");
                    setStatus("Listening", new Color(0x27AE60));
                    Toolkit.getDefaultToolkit().beep();
                }
                case CORRECTING -> setStatus("Correcting…", new Color(0xF2994A));
                case AWAITING_CONFIRMATION -> {
                    setStatus("Confirm", new Color(0x9B51E0));
                    onStatus.accept("Corrected command ready — say 'send it' to run it, "
                            + "'cancel' to discard, or edit the box and press Enter.");
                    Toolkit.getDefaultToolkit().beep();
                }
            }
        });
    }

    private void handleTranscript(String text) {
        SwingUtilities.invokeLater(() -> {
            if (userEditing) {
                return; // user is manually editing; don't let voice updates overwrite it
            }
            transcriptField.setText(text);
        });
    }

    private void handleCommandReady(String command) {
        SwingUtilities.invokeLater(() -> {
            transcriptField.setText(command);
            onStatus.accept("Voice command sent: " + command);
            onSend.accept((command + "\r").getBytes(StandardCharsets.UTF_8));
            transcriptField.setText("");
        });
    }

    private void handleError(String message) {
        SwingUtilities.invokeLater(() -> {
            setStatus("Error", Color.RED);
            onStatus.accept("Voice command error: " + message);
        });
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }
}
