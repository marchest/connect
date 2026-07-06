package dev.connect.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JColorChooser;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextPane;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.function.Consumer;

/** Simple settings dialog for choosing terminal font, size, background, and text color. */
public final class TerminalAppearanceDialog extends JDialog {

    private final JComboBox<String> fontCombo;
    private final JSpinner sizeSpinner;
    private final JTextPane preview = new JTextPane();
    private final Consumer<TerminalAppearance> onApply;

    private Color background;
    private Color foreground;

    public TerminalAppearanceDialog(Window owner, TerminalAppearance current,
                                     Consumer<TerminalAppearance> onApply) {
        super(owner, "Terminal Appearance", ModalityType.APPLICATION_MODAL);
        this.onApply = onApply;
        this.background = current.background();
        this.foreground = current.foreground();

        String[] fonts = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
        fontCombo = new JComboBox<>(fonts);
        fontCombo.setSelectedItem(current.font().getFamily());
        sizeSpinner = new JSpinner(new SpinnerNumberModel(current.font().getSize(), 8, 36, 1));

        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0;
        c.gridy = 0;
        form.add(new JLabel("Font:"), c);
        c.gridx = 1;
        form.add(fontCombo, c);
        c.gridx = 0;
        c.gridy = 1;
        form.add(new JLabel("Size:"), c);
        c.gridx = 1;
        form.add(sizeSpinner, c);

        JButton bgButton = new JButton("Background color…");
        JButton fgButton = new JButton("Text color…");
        c.gridx = 0;
        c.gridy = 2;
        c.gridwidth = 2;
        form.add(bgButton, c);
        c.gridy = 3;
        form.add(fgButton, c);

        preview.setEditable(false);
        preview.setText("user@server:~$ ls -la\ndrwxr-xr-x  documents\n-rw-r--r--  notes.txt\nbash: missingcmd: command not found");
        preview.setPreferredSize(new Dimension(360, 100));
        updatePreview();

        bgButton.addActionListener(e -> {
            Color chosen = JColorChooser.showDialog(this, "Background color", background);
            if (chosen != null) {
                background = chosen;
                updatePreview();
            }
        });
        fgButton.addActionListener(e -> {
            Color chosen = JColorChooser.showDialog(this, "Text color", foreground);
            if (chosen != null) {
                foreground = chosen;
                updatePreview();
            }
        });
        fontCombo.addActionListener(e -> updatePreview());
        sizeSpinner.addChangeListener(e -> updatePreview());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        JButton apply = new JButton("Apply");
        JButton ok = new JButton("OK");
        JButton cancel = new JButton("Cancel");
        ok.putClientProperty("JButton.buttonType", "default");
        apply.addActionListener(e -> applyCurrent());
        ok.addActionListener(e -> {
            applyCurrent();
            dispose();
        });
        cancel.addActionListener(e -> dispose());
        buttons.add(apply);
        buttons.add(ok);
        buttons.add(cancel);

        setLayout(new BorderLayout(8, 8));
        add(form, BorderLayout.NORTH);
        add(new JScrollPane(preview), BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);

        pack();
        setLocationRelativeTo(owner);
    }

    private Font currentFont() {
        String family = (String) fontCombo.getSelectedItem();
        int size = (Integer) sizeSpinner.getValue();
        return new Font(family, Font.PLAIN, size);
    }

    private void updatePreview() {
        Font font = currentFont();
        preview.setFont(font);
        preview.setBackground(background);
        preview.setForeground(foreground);
    }

    private void applyCurrent() {
        onApply.accept(new TerminalAppearance(currentFont(), background, foreground));
    }
}
