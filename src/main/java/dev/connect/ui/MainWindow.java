package dev.connect.ui;

import dev.connect.session.SessionProfile;
import dev.connect.session.SessionStore;
import dev.connect.settings.SettingsStore;
import dev.connect.ssh.HostKeyPrompt;
import dev.connect.ssh.SshConfig;
import dev.connect.ssh.SshEngine;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/** Main window: connection bar and terminal area. */
public final class MainWindow extends JFrame implements HostKeyPrompt {

    private static final String AUTH_PASSWORD = "Password";
    private static final String AUTH_KEY = "Key file";

    private final JTextField hostField = new JTextField(16);
    private final JTextField portField = new JTextField("22", 4);
    private final JTextField userField = new JTextField(10);
    private final JComboBox<String> authCombo =
            new JComboBox<>(new String[]{AUTH_PASSWORD, AUTH_KEY});
    private final JPasswordField passwordField = new JPasswordField(14);
    private final JTextField keyPathField = new JTextField(14);
    private final JPasswordField keyPassField = new JPasswordField(10);
    private final JButton connectButton = new JButton("Connect");
    private final JButton ctrlCButton = new JButton("Ctrl+C");
    private final JLabel statusLabel = new JLabel("Ready");

    private final SettingsStore settings = new SettingsStore();
    private final TerminalPanel terminal = new TerminalPanel(this::sendRaw);
    private final VoiceCommandBar voiceBar =
            new VoiceCommandBar(settings, this::sendRaw, terminal::appendStatus);

    private volatile SshEngine engine;
    private final AtomicBoolean connecting = new AtomicBoolean(false);

    public MainWindow() {
        super("Connect — SSH Client");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout());
        setIconImages(loadWindowIcons());

        terminal.applyAppearance(loadSavedAppearance());

        JPanel northStack = new JPanel(new BorderLayout(0, 6));
        northStack.add(buildFormPanel(), BorderLayout.NORTH);
        northStack.add(voiceBar, BorderLayout.SOUTH);

        JPanel connectionPanel = new JPanel(new BorderLayout(0, 8));
        connectionPanel.setBorder(BorderFactory.createEmptyBorder(8, 10, 10, 10));
        connectionPanel.add(northStack, BorderLayout.NORTH);
        connectionPanel.add(terminal, BorderLayout.CENTER);

        SessionPanel sessionPanel = new SessionPanel(new SessionStore(),
                this::applySession, this::currentSessionTemplate);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sessionPanel, connectionPanel);
        split.setContinuousLayout(true);
        split.setDividerLocation(200);
        split.setBorder(null);

        add(buildHeader(), BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(buildStatusBar(), BorderLayout.SOUTH);

        terminal.setInputEnabled(false);
        ctrlCButton.setEnabled(false);

        setSize(980, 640);
        setMinimumSize(new java.awt.Dimension(720, 480));
        setLocationRelativeTo(null);

        // Enter in any connection field triggers Connect (the terminal consumes
        // Enter itself once focused, so this only fires while filling the form).
        getRootPane().setDefaultButton(connectButton);

        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                disconnect();
            }
        });
    }

    /** Loads the app icon (the "C" with an outgoing arrow) at several sizes for the window/taskbar. */
    private static java.util.List<java.awt.Image> loadWindowIcons() {
        java.util.List<java.awt.Image> icons = new java.util.ArrayList<>();
        for (int size : new int[]{16, 32, 48, 64, 128, 256}) {
            try (java.io.InputStream in = MainWindow.class.getResourceAsStream("/icon/connect-" + size + ".png")) {
                if (in != null) {
                    icons.add(javax.imageio.ImageIO.read(in));
                }
            } catch (java.io.IOException ignored) {
                // skip a missing/unreadable icon size
            }
        }
        return icons;
    }

    private JPanel buildHeader() {
        JPanel header = new JPanel(new BorderLayout());
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, UIManager.getColor("Separator.foreground")),
                BorderFactory.createEmptyBorder(12, 16, 12, 16)));

        JPanel titles = new JPanel();
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        titles.setOpaque(false);

        JLabel title = new JLabel("Connect");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));

        JLabel subtitle = new JLabel("Security-focused SSH client");
        subtitle.setForeground(UIManager.getColor("Label.disabledForeground"));
        subtitle.setFont(subtitle.getFont().deriveFont(12f));

        titles.add(title);
        titles.add(subtitle);
        header.add(titles, BorderLayout.WEST);

        JButton appearanceButton = new JButton("Appearance…");
        appearanceButton.setToolTipText("Terminal font and colors");
        appearanceButton.addActionListener(e -> openAppearanceDialog());
        header.add(appearanceButton, BorderLayout.EAST);
        return header;
    }

    private void openAppearanceDialog() {
        new TerminalAppearanceDialog(this, terminal.getAppearance(), this::applyAndSaveAppearance)
                .setVisible(true);
    }

    private void applyAndSaveAppearance(TerminalAppearance appearance) {
        terminal.applyAppearance(appearance);
        settings.put("terminal.fontFamily", appearance.font().getFamily());
        settings.put("terminal.fontSize", String.valueOf(appearance.font().getSize()));
        settings.put("terminal.background", toHex(appearance.background()));
        settings.put("terminal.foreground", toHex(appearance.foreground()));
    }

    private TerminalAppearance loadSavedAppearance() {
        TerminalAppearance defaults = TerminalAppearance.defaults();
        String family = settings.get("terminal.fontFamily");
        String sizeText = settings.get("terminal.fontSize");
        String bgHex = settings.get("terminal.background");
        String fgHex = settings.get("terminal.foreground");

        int size = defaults.font().getSize();
        if (sizeText != null) {
            try {
                size = Integer.parseInt(sizeText);
            } catch (NumberFormatException ignored) {
                // fall back to default size
            }
        }
        Font font = new Font(family != null ? family : defaults.font().getFamily(), Font.PLAIN, size);
        Color background = parseHexColor(bgHex, defaults.background());
        Color foreground = parseHexColor(fgHex, defaults.foreground());
        return new TerminalAppearance(font, background, foreground);
    }

    private static Color parseHexColor(String hex, Color fallback) {
        if (hex == null) {
            return fallback;
        }
        try {
            return new Color(Integer.parseInt(hex, 16));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String toHex(Color c) {
        return String.format("%06X", c.getRGB() & 0xFFFFFF);
    }

    /**
     * Compact connection bar: two tight rows (server/port/user/auth, then the
     * matching credential fields) with no titled border, and Connect pinned to
     * the right spanning both rows. Much smaller than a boxed form and never
     * wraps awkwardly regardless of window width.
     */
    private JPanel buildFormPanel() {
        JPanel bar = new JPanel(new BorderLayout(10, 0));

        JPanel fields = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.anchor = GridBagConstraints.WEST;

        hostField.putClientProperty("JTextField.placeholderText", "example.com or 192.168.1.10");
        userField.putClientProperty("JTextField.placeholderText", "user");

        // Row 0: Server / Port / User
        c.gridy = 0;
        c.gridx = 0; fields.add(new JLabel("Server:"), c);
        c.gridx = 1; fields.add(hostField, c);
        c.gridx = 2; fields.add(new JLabel("Port:"), c);
        c.gridx = 3; fields.add(portField, c);
        c.gridx = 4; fields.add(new JLabel("User:"), c);
        c.gridx = 5; fields.add(userField, c);

        // Row 1: Auth selector + credential card (password or key)
        CardLayout cards = new CardLayout();
        JPanel authPanel = new JPanel(cards);
        authPanel.setOpaque(false);

        JPanel passPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        passPanel.setOpaque(false);
        passPanel.add(new JLabel("Password:"));
        passPanel.add(passwordField);

        JPanel keyPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        keyPanel.setOpaque(false);
        keyPanel.add(new JLabel("Key:"));
        keyPathField.setEditable(false);
        keyPanel.add(keyPathField);
        JButton browse = new JButton("Browse…");
        browse.addActionListener(e -> chooseKeyFile());
        keyPanel.add(browse);
        keyPanel.add(new JLabel("Passphrase:"));
        keyPanel.add(keyPassField);

        authPanel.add(passPanel, AUTH_PASSWORD);
        authPanel.add(keyPanel, AUTH_KEY);
        authCombo.addActionListener(e ->
                cards.show(authPanel, (String) authCombo.getSelectedItem()));

        c.gridy = 1;
        c.gridx = 0; fields.add(new JLabel("Auth:"), c);
        c.gridx = 1; fields.add(authCombo, c);
        c.gridx = 2; c.gridwidth = 4; fields.add(authPanel, c);
        c.gridwidth = 1;

        connectButton.putClientProperty("JButton.buttonType", "default");
        connectButton.addActionListener(e -> toggleConnection());

        bar.add(fields, BorderLayout.CENTER);
        bar.add(connectButton, BorderLayout.EAST);
        return bar;
    }

    private JPanel buildStatusBar() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UIManager.getColor("Separator.foreground")),
                BorderFactory.createEmptyBorder(6, 12, 6, 12)));
        bar.add(statusLabel, BorderLayout.WEST);
        ctrlCButton.setFocusable(false);
        ctrlCButton.setToolTipText("Send Ctrl+C (interrupt) to the remote shell");
        ctrlCButton.addActionListener(e -> sendInterrupt());
        bar.add(ctrlCButton, BorderLayout.EAST);
        return bar;
    }

    private void chooseKeyFile() {
        JFileChooser chooser = new JFileChooser(
                Path.of(System.getProperty("user.home"), ".ssh").toFile());
        chooser.setDialogTitle("Select private key file");
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            keyPathField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void toggleConnection() {
        if (engine != null) {
            disconnect();
        } else {
            connect();
        }
    }

    private void connect() {
        if (!connecting.compareAndSet(false, true)) {
            return;
        }
        final SshConfig cfg;
        try {
            cfg = readConfig();
        } catch (IllegalArgumentException e) {
            connecting.set(false);
            JOptionPane.showMessageDialog(this, e.getMessage(),
                    "Missing information", JOptionPane.WARNING_MESSAGE);
            return;
        }
        final char[] secret = cfg.method() == SshConfig.AuthMethod.PASSWORD
                ? passwordField.getPassword()
                : keyPassField.getPassword();
        passwordField.setText("");
        keyPassField.setText("");

        setFormEnabled(false);
        connectButton.setEnabled(false);
        setStatus("Connecting to " + cfg.host() + ":" + cfg.port() + " …");

        Thread worker = new Thread(() -> doConnect(cfg, secret), "ssh-connect");
        worker.setDaemon(true);
        worker.start();
    }

    private void doConnect(SshConfig cfg, char[] secret) {
        SshEngine newEngine = null;
        try {
            newEngine = new SshEngine(this);
            newEngine.connect(cfg, secret);
            final SshEngine connected = newEngine;
            newEngine.openShell(terminal::appendRemoteOutput, () -> onShellClosed(connected));
            this.engine = newEngine;
            SwingUtilities.invokeLater(() -> {
                setStatus("Connected: " + cfg.username() + "@" + cfg.host() + ":" + cfg.port());
                connectButton.setText("Disconnect");
                connectButton.setEnabled(true);
                terminal.setInputEnabled(true);
                ctrlCButton.setEnabled(true);
                terminal.focusTerminal();
                voiceBar.onConnected();
            });
            terminal.appendStatus("Connected: " + cfg.username() + "@" + cfg.host());
        } catch (Exception e) {
            if (newEngine != null) {
                newEngine.close();
            }
            this.engine = null;
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            terminal.appendStatus("Connection failed: " + msg);
            SwingUtilities.invokeLater(() -> {
                setStatus("Connection failed");
                connectButton.setText("Connect");
                connectButton.setEnabled(true);
                setFormEnabled(true);
            });
        } finally {
            connecting.set(false);
        }
    }

    private void onShellClosed(SshEngine closedEngine) {
        if (this.engine != closedEngine) {
            return; // stale notification from an earlier connection
        }
        terminal.appendStatus("Session ended.");
        SwingUtilities.invokeLater(this::disconnect);
    }

    private void disconnect() {
        SshEngine current = this.engine;
        this.engine = null;
        if (current != null) {
            current.close();
        }
        voiceBar.onDisconnected();
        setStatus("Disconnected");
        connectButton.setText("Connect");
        connectButton.setEnabled(true);
        terminal.setInputEnabled(false);
        ctrlCButton.setEnabled(false);
        setFormEnabled(true);
    }

    private SshConfig readConfig() {
        String host = hostField.getText().trim();
        String user = userField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Port must be a number");
        }
        boolean usePassword = authCombo.getSelectedIndex() == 0;
        Path keyPath = null;
        if (!usePassword) {
            String p = keyPathField.getText().trim();
            if (p.isEmpty()) {
                throw new IllegalArgumentException("Please select a key file");
            }
            keyPath = Path.of(p);
        }
        return new SshConfig(host, port, user,
                usePassword ? SshConfig.AuthMethod.PASSWORD : SshConfig.AuthMethod.PUBLIC_KEY,
                keyPath);
    }

    /** Fills the form from a saved session (password / passphrase excluded). */
    private void applySession(SessionProfile s) {
        hostField.setText(s.host());
        portField.setText(String.valueOf(s.port()));
        userField.setText(s.username());
        authCombo.setSelectedIndex(s.method() == SshConfig.AuthMethod.PASSWORD ? 0 : 1);
        keyPathField.setText(s.keyPath() == null ? "" : s.keyPath());
    }

    /** Returns the current form values as an unnamed template, ready to be saved. */
    private SessionProfile currentSessionTemplate() {
        try {
            SshConfig cfg = readConfig();
            String keyPath = cfg.keyPath() == null ? null : cfg.keyPath().toString();
            return new SessionProfile(cfg.username() + "@" + cfg.host(), cfg.host(), cfg.port(),
                    cfg.username(), cfg.method(), keyPath);
        } catch (IllegalArgumentException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Missing information",
                    JOptionPane.WARNING_MESSAGE);
            return null;
        }
    }

    private void sendRaw(byte[] data) {
        SshEngine current = this.engine;
        if (current == null) {
            return;
        }
        try {
            current.sendBytes(data);
            terminal.markSent(data);
        } catch (IOException e) {
            terminal.appendStatus("Send failed: " + e.getMessage());
        }
    }

    private void sendInterrupt() {
        SshEngine current = this.engine;
        if (current == null) {
            return;
        }
        try {
            current.sendBytes(new byte[]{0x03});
        } catch (IOException e) {
            terminal.appendStatus("Send failed: " + e.getMessage());
        }
    }

    private void setFormEnabled(boolean enabled) {
        hostField.setEnabled(enabled);
        portField.setEnabled(enabled);
        userField.setEnabled(enabled);
        authCombo.setEnabled(enabled);
        passwordField.setEnabled(enabled);
        keyPathField.setEnabled(enabled);
        keyPassField.setEnabled(enabled);
    }

    private void setStatus(String text) {
        if (SwingUtilities.isEventDispatchThread()) {
            statusLabel.setText(text);
        } else {
            SwingUtilities.invokeLater(() -> statusLabel.setText(text));
        }
    }

    // ---- HostKeyPrompt (called from the SSH thread) ----

    @Override
    public boolean acceptUnknownKey(String host, String keyType, String fingerprint) {
        return askOnEdt(() -> {
            String message = """
                    The identity of %s could not be verified (first connection).

                    Key type: %s
                    Fingerprint (SHA-256):
                    %s

                    Accept only if you have verified this fingerprint through a
                    trusted channel. If you accept, the key will be saved and
                    verified automatically on future connections.""".formatted(host, keyType, fingerprint);
            int choice = JOptionPane.showConfirmDialog(this, message,
                    "Unknown server key", JOptionPane.YES_NO_OPTION,
                    JOptionPane.QUESTION_MESSAGE);
            return choice == JOptionPane.YES_OPTION;
        });
    }

    @Override
    public boolean acceptChangedKey(String host, String keyType, String fingerprint) {
        return askOnEdt(() -> {
            String message = """
                    WARNING: the host key for %s has CHANGED!

                    This MAY be a sign of a man-in-the-middle (MITM) attack.
                    New key offered:
                    Type: %s
                    Fingerprint (SHA-256): %s

                    Do NOT continue unless the server administrator has confirmed
                    the key change. Even if you continue, the new key will not be
                    saved; trust applies to this session only.

                    Connect anyway?""".formatted(host, keyType, fingerprint);
            Object[] options = {"Cancel (recommended)", "Accept the risk and connect"};
            int choice = JOptionPane.showOptionDialog(this, message,
                    "SERVER KEY CHANGED", JOptionPane.DEFAULT_OPTION,
                    JOptionPane.ERROR_MESSAGE, null, options, options[0]);
            return choice == 1;
        });
    }

    private boolean askOnEdt(java.util.function.BooleanSupplier question) {
        if (SwingUtilities.isEventDispatchThread()) {
            return question.getAsBoolean();
        }
        final boolean[] answer = {false};
        try {
            SwingUtilities.invokeAndWait(() -> answer[0] = question.getAsBoolean());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (InvocationTargetException e) {
            return false;
        }
        return answer[0];
    }
}
