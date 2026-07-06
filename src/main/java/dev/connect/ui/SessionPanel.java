package dev.connect.ui;

import dev.connect.session.SessionProfile;
import dev.connect.session.SessionStore;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.UIManager;
import javax.swing.BoxLayout;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Left-side panel listing saved SSH sessions (MobaXterm-style). */
public final class SessionPanel extends JPanel {

    private final SessionStore store;
    private final DefaultListModel<SessionProfile> model = new DefaultListModel<>();
    private final JList<SessionProfile> list = new JList<>(model);

    /**
     * @param onSelect              called when a session is selected from the list (to fill the form)
     * @param currentFormAsTemplate returns the current form values as an unnamed {@link SessionProfile};
     *                              may return {@code null} if the form is incomplete/invalid
     */
    public SessionPanel(SessionStore store, Consumer<SessionProfile> onSelect,
                         Supplier<SessionProfile> currentFormAsTemplate) {
        super(new BorderLayout(0, 8));
        this.store = store;
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JLabel header = new JLabel("Sessions");
        header.setFont(header.getFont().deriveFont(Font.BOLD, 13f));
        add(header, BorderLayout.NORTH);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new SessionCellRenderer());
        list.setFixedCellHeight(-1);
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                SessionProfile selected = list.getSelectedValue();
                if (selected != null) {
                    onSelect.accept(selected);
                }
            }
        });
        JScrollPane scroll = new JScrollPane(list,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setPreferredSize(new java.awt.Dimension(200, 0));
        add(scroll, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        JButton save = new JButton("Save");
        JButton delete = new JButton("Delete");
        save.addActionListener(e -> saveCurrent(currentFormAsTemplate.get()));
        delete.addActionListener(e -> deleteSelected());
        buttons.add(save);
        buttons.add(delete);
        add(buttons, BorderLayout.SOUTH);

        reload();
    }

    /** Cell renderer showing the session name in bold, with the address in gray on a second line. */
    private static final class SessionCellRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> jlist, Object value, int index,
                                                        boolean isSelected, boolean cellHasFocus) {
            JLabel base = (JLabel) super.getListCellRendererComponent(
                    jlist, value, index, isSelected, cellHasFocus);
            if (!(value instanceof SessionProfile s)) {
                return base;
            }
            JPanel cell = new JPanel();
            cell.setLayout(new BoxLayout(cell, BoxLayout.Y_AXIS));
            cell.setOpaque(true);
            cell.setBackground(base.getBackground());
            cell.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));

            JLabel name = new JLabel(s.name());
            name.setFont(name.getFont().deriveFont(Font.BOLD));
            name.setForeground(base.getForeground());

            JLabel address = new JLabel(s.username() + "@" + s.host() + ":" + s.port());
            address.setFont(address.getFont().deriveFont(11f));
            address.setForeground(isSelected ? base.getForeground()
                    : UIManager.getColor("Label.disabledForeground"));

            cell.add(name);
            cell.add(address);
            return cell;
        }
    }

    private void reload() {
        model.clear();
        store.load().forEach(model::addElement);
    }

    private void saveCurrent(SessionProfile template) {
        if (template == null) {
            return;
        }
        String name = JOptionPane.showInputDialog(this, "Session name:", template.name());
        if (name == null || name.isBlank()) {
            return;
        }
        SessionProfile candidate = new SessionProfile(name.trim(), template.host(), template.port(),
                template.username(), template.method(), template.keyPath());

        List<SessionProfile> sessions = new ArrayList<>(store.load());
        int existing = indexOf(sessions, candidate.name());
        if (existing >= 0) {
            int choice = JOptionPane.showConfirmDialog(this,
                    "\"" + candidate.name() + " already exists. Overwrite it?",
                    "Update session", JOptionPane.YES_NO_OPTION);
            if (choice != JOptionPane.YES_OPTION) {
                return;
            }
            sessions.set(existing, candidate);
        } else {
            sessions.add(candidate);
        }
        store.save(sessions);
        reload();
    }

    private void deleteSelected() {
        SessionProfile selected = list.getSelectedValue();
        if (selected == null) {
            return;
        }
        int choice = JOptionPane.showConfirmDialog(this,
                "\"" + selected.name() + "\" — delete it?",
                "Delete session", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }
        List<SessionProfile> sessions = new ArrayList<>(store.load());
        sessions.remove(indexOf(sessions, selected.name()));
        store.save(sessions);
        reload();
    }

    private static int indexOf(List<SessionProfile> sessions, String name) {
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).name().equals(name)) {
                return i;
            }
        }
        return -1;
    }
}
