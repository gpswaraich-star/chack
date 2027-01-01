package app.chack;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** The clip list, and the sign-in form before there is one. Used on the Swing thread only. */
final class Window extends JFrame {
    private static final int ZONE = 40;  // width of the pin and open-link areas at the right of a row
    Runnable onLinked = () -> { };
    String problem;
    private final Core core;
    private final Predicate<Clip> copy;
    private final CardLayout cards = new CardLayout();
    private final JTextField search = new JTextField();
    private final DefaultListModel<Object> rows = new DefaultListModel<>();  // Sections and Clips
    private final JList<Object> list = new JList<>(rows);
    private final JLabel status = new JLabel(), hint = new JLabel(), empty = new JLabel("", JLabel.CENTER);
    private final Set<String> openDays = new HashSet<>();
    private Color selected, selectedInk;
    private final Map<String, ImageIcon> thumbs = new HashMap<>();

    /** A heading that opens and closes the clips under it. */
    private static final class Section {
        final String id, title;
        final List<Clip> clips = new ArrayList<>();
        boolean open;
        Section(String id, String title) { this.id = id; this.title = title; }
    }

    Window(Core core, Predicate<Clip> copy) {
        super("Chack");
        this.core = core; this.copy = copy;
        setIconImages(List.of(icon(16), icon(32), icon(64), icon(128)));
        setDefaultCloseOperation(HIDE_ON_CLOSE);
        getContentPane().setLayout(cards);
        add(signIn(), "link");
        add(history(), "list");
        setSize(420, 580);
        setMinimumSize(new Dimension(340, 400));
        setLocationRelativeTo(null);
        key(getRootPane(), KeyEvent.VK_ESCAPE, 0, () -> { if (search.getText().isEmpty()) setVisible(false); else search.setText(""); });
        refresh();
    }

    void open() {
        openDays.clear();  // earlier days start closed; Pinned stays as it was left
        openDays.add(LocalDate.now().toString());
        search.setText("");
        refresh();
        setExtendedState(NORMAL);
        if (isVisible() && !isActive()) setVisible(false);  // on Linux only a newly shown window may come to the front
        setVisible(true);
        setAlwaysOnTop(true); toFront(); setAlwaysOnTop(false);
        if (core.engine != null) { select(0, 1); search.requestFocusInWindow(); }
    }

    private static void key(JComponent c, int code, int modifiers, Runnable r) {
        String name = code + "/" + modifiers;
        c.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(code, modifiers), name);
        c.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, modifiers), name);
        c.getActionMap().put(name, new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { r.run(); } });
    }

    // --- Sign in

    private JPanel signIn() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(BorderFactory.createEmptyBorder(24, 32, 24, 32));
        JTextField email = new JTextField();
        JPasswordField password = new JPasswordField();
        JButton go = new JButton("Link this computer");
        JLabel title = new JLabel("Chack"), say = new JLabel(" ");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 26f));
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(0, 0, 10, 0);
        p.add(title, c);
        p.add(wrap("Copy on one device, paste on another. Enter the same email and password on each. They never leave your devices, and no account is created."), c);
        p.add(label("Email", email), c); p.add(email, c);
        p.add(label("Password, at least 10 characters", password), c); p.add(password, c);
        p.add(go, c); p.add(say, c);
        Runnable link = () -> {
            String mail = email.getText().trim(), pw = new String(password.getPassword());
            if (!mail.matches("\\S+@\\S+\\.\\S+")) { say.setText("Enter an email address."); return; }
            if (pw.length() < 10) { say.setText("Use at least 10 characters."); return; }
            go.setEnabled(false); say.setText("Linking…");
            derive(mail, pw, v -> {
                core.link(mail, v);
                password.setText(""); say.setText(" ");
                new Thread(onLinked, "chack-settle").start();
                open();
            }, x -> say.setText("That didn't work: " + x.getMessage()), () -> go.setEnabled(true));
        };
        go.addActionListener(e -> link.run());
        password.addActionListener(e -> link.run());
        email.addActionListener(e -> password.requestFocusInWindow());
        return p;
    }

    private static JLabel label(String text, JComponent of) { JLabel l = new JLabel(text); l.setLabelFor(of); return l; }
    private static JLabel wrap(String text) { return new JLabel("<html><body style='width:240px'>" + text + "</body></html>"); }

    private interface Use { void with(Vault v) throws Exception; }

    private static void derive(String email, String password, Use use, Consumer<Exception> failed, Runnable after) {
        new SwingWorker<Vault, Void>() {
            @Override protected Vault doInBackground() throws Exception { return Vault.derive(email, password); }
            @Override protected void done() {
                try { use.with(get()); } catch (Exception e) { failed.accept(e); } finally { after.run(); }
            }
        }.execute();
    }

    // --- List

    private JPanel history() {
        JPanel p = new JPanel(new BorderLayout());
        search.putClientProperty("JTextField.placeholderText", "Search clips");
        search.getAccessibleContext().setAccessibleName("Search clips");
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refresh(); select(0, 1); }
            @Override public void removeUpdate(DocumentEvent e) { refresh(); select(0, 1); }
            @Override public void changedUpdate(DocumentEvent e) { }
        });
        JButton menu = new JButton("Menu");
        menu.addActionListener(e -> menu().show(menu, 0, menu.getHeight()));
        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        top.add(search); top.add(menu, BorderLayout.EAST);
        p.add(top, BorderLayout.NORTH);

        list.setCellRenderer(new Rows());
        list.setFocusable(false);  // the search field keeps the keyboard
        selected = UIManager.getColor("List.selectionBackground"); selectedInk = UIManager.getColor("List.selectionForeground");
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { if (e.isPopupTrigger()) popup(e); }
            @Override public void mouseReleased(MouseEvent e) { if (e.isPopupTrigger()) popup(e); }
            @Override public void mouseClicked(MouseEvent e) { if (e.getButton() == MouseEvent.BUTTON1) click(e); }
        };
        list.addMouseListener(mouse);
        JScrollPane scroll = new JScrollPane(list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, UIManager.getColor("Component.borderColor")));
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        list.setLayout(new BorderLayout());
        list.add(empty);
        p.add(scroll);

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        for (JLabel l : List.of(status, hint)) l.putClientProperty("FlatLaf.styleClass", "small");
        hint.setForeground(UIManager.getColor("Label.disabledForeground"));
        hint.setText("Enter copies");
        bottom.add(status); bottom.add(hint, BorderLayout.EAST);
        p.add(bottom, BorderLayout.SOUTH);

        key(p, KeyEvent.VK_DOWN, 0, () -> select(list.getSelectedIndex() + 1, 1));
        key(p, KeyEvent.VK_UP, 0, () -> select(list.getSelectedIndex() - 1, -1));
        search.addActionListener(e -> { if (list.getSelectedValue() instanceof Clip c) choose(c); });
        key(p, KeyEvent.VK_P, InputEvent.CTRL_DOWN_MASK, () -> { if (list.getSelectedValue() instanceof Clip c) core.engine.setPinned(c, !c.pinned); });
        key(p, KeyEvent.VK_DELETE, InputEvent.CTRL_DOWN_MASK, () -> { if (list.getSelectedValue() instanceof Clip c) core.engine.delete(c); });
        return p;
    }

    /** The next clip from here in this direction; headings are skipped. */
    private void select(int from, int step) {
        for (int i = from; i >= 0 && i < rows.size(); i += step) if (rows.get(i) instanceof Clip) { list.setSelectedIndex(i); list.ensureIndexIsVisible(i); return; }
    }

    private void choose(Clip c) {
        if (copy.test(c)) setVisible(false); else JOptionPane.showMessageDialog(this, "That couldn't be copied. Try again.");
    }

    private int at(MouseEvent e) {
        int i = list.locationToIndex(e.getPoint());
        return i >= 0 && list.getCellBounds(i, i).contains(e.getPoint()) ? i : -1;
    }

    private void click(MouseEvent e) {
        int i = at(e);
        if (i < 0) return;
        if (rows.get(i) instanceof Section s) {
            if (!search.getText().isEmpty()) return;
            if (s.id.equals("pinned")) core.set("pinnedClosed", s.open ? "yes" : "");
            else if (!openDays.remove(s.id)) openDays.add(s.id);
            refresh();
        } else if (rows.get(i) instanceof Clip c) {
            int fromRight = list.getWidth() - e.getX();
            if (fromRight < ZONE) core.engine.setPinned(c, !c.pinned);
            else if (fromRight < 2 * ZONE && c.link() != null) browse(c.link());
            else choose(c);
        }
    }

    private void browse(String link) {
        setVisible(false);
        new Thread(() -> {
            if (Native.LINUX && Setup.run("xdg-open", link) != null) return;
            try { java.awt.Desktop.getDesktop().browse(new URI(link)); } catch (Exception x) { Core.log("link not opened", x); }
        }, "chack-browse").start();
    }

    private void popup(MouseEvent e) {
        int i = at(e);
        if (i < 0 || !(rows.get(i) instanceof Clip c)) return;
        list.setSelectedIndex(i);
        JPopupMenu m = new JPopupMenu();
        item(m, "Copy", () -> choose(c));
        if (c.link() != null) item(m, "Open link", () -> browse(c.link()));
        item(m, c.pinned ? "Unpin" : "Pin", () -> core.engine.setPinned(c, !c.pinned));
        item(m, "Delete on all devices", () -> core.engine.delete(c));
        m.show(list, e.getX(), e.getY());
    }

    private static JMenuItem item(JPopupMenu m, String text, Runnable r) {
        JMenuItem i = new JMenuItem(text);
        i.addActionListener(e -> r.run());
        m.add(i);
        return i;
    }

    private JPopupMenu menu() {
        JPopupMenu m = new JPopupMenu();
        item(m, core.email(), () -> { }).setEnabled(false);
        check(m, "Pause syncing", core.setting("paused").equals("yes"), on -> { core.set("paused", on ? "yes" : ""); refresh(); });
        if (Setup.program() != null) check(m, "Open at login", Setup.opensAtLogin(), Setup::openAtLogin);
        m.addSeparator();
        item(m, "Clear recent clips on all devices…", () -> { if (sure("Delete everything except pinned clips, on all your devices?", "Delete")) core.engine.clearRecent(); });
        item(m, "Change password…", this::changePassword);
        item(m, "Sign out and erase here…", () -> { if (sure("Erase the history on this computer? Your other devices keep theirs.", "Sign out")) core.unlink(); });
        m.addSeparator();
        item(m, "Quit Chack", () -> System.exit(0));
        return m;
    }

    private static void check(JPopupMenu m, String text, boolean on, Consumer<Boolean> set) {
        JCheckBoxMenuItem i = new JCheckBoxMenuItem(text, on);
        i.addActionListener(e -> set.accept(i.isSelected()));
        m.add(i);
    }

    private boolean sure(String question, String yes) {
        Object[] options = {yes, "Cancel"};
        return JOptionPane.showOptionDialog(this, question, "Chack", JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[1]) == 0;
    }

    private void changePassword() {
        JPasswordField one = new JPasswordField(), two = new JPasswordField();
        Object[] form = {wrap("Your clips stay. Your other devices stop syncing until you enter the new password there too."), "New password, at least 10 characters", one, "Again", two};
        if (JOptionPane.showConfirmDialog(this, form, "Change password", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        String pw = new String(one.getPassword());
        if (pw.length() < 10 || !pw.equals(new String(two.getPassword()))) {
            JOptionPane.showMessageDialog(this, pw.length() < 10 ? "Use at least 10 characters. Nothing was changed." : "The two passwords weren't the same. Nothing was changed.");
            return;
        }
        status.setText("Changing the password…");
        derive(core.email(), pw, v -> {
            core.changePassword(v);
            JOptionPane.showMessageDialog(this, "Password changed. Now enter it on your other devices.");
        }, x -> JOptionPane.showMessageDialog(this, "The password wasn't changed: " + x.getMessage()), this::refresh);
    }

    void refresh() {
        Engine e = core.engine;
        cards.show(getContentPane(), e == null ? "link" : "list");
        if (e == null) { rows.clear(); return; }
        Object chosen = list.getSelectedValue();
        String q = search.getText().toLowerCase(Locale.getDefault());
        Map<String, Section> days = new LinkedHashMap<>();
        Section pinned = new Section("pinned", "Pinned");
        List<Clip> clips = e.clips();
        for (Clip c : clips) {
            if (!c.text.toLowerCase(Locale.getDefault()).contains(q)) continue;
            LocalDate d = Instant.ofEpochMilli((long) c.time).atZone(ZoneId.systemDefault()).toLocalDate();
            (c.pinned ? pinned : days.computeIfAbsent(d.toString(), k -> new Section(k, title(d)))).clips.add(c);
        }
        List<Section> all = new ArrayList<>(days.values());
        if (!pinned.clips.isEmpty()) all.add(0, pinned);
        List<Object> next = new ArrayList<>();
        int again = -1;
        for (Section s : all) {
            // While searching, everything that matches is shown.
            s.open = !q.isEmpty() || (s == pinned ? core.setting("pinnedClosed").isEmpty() : openDays.contains(s.id));
            next.add(s);
            if (s.open) for (Clip c : s.clips) { if (chosen instanceof Clip o && o.id.equals(c.id)) again = next.size(); next.add(c); }
        }
        rows.clear();
        rows.addAll(next);
        if (again >= 0) list.setSelectedIndex(again); else select(0, 1);
        if (thumbs.size() > 300) thumbs.clear();
        empty.setText(!next.isEmpty() ? "" : q.isEmpty() ? "Copy something to start" : "Nothing found");

        int n = new HashSet<>(e.peers()).size();
        Hub h = core.hub;
        status.setText(problem != null ? problem : core.setting("paused").equals("yes") ? "Paused"
                : n > 0 ? "● Connected to " + (n == 1 ? "1 device" : n + " devices")
                : h != null && h.other ? "A device nearby uses a different email or password" : "○ Waiting for your other devices");
        hint.setText(core.setting("shortcut").equals("yes") ? "Ctrl+Alt+V opens Chack" : "Enter copies");
    }

    private static String title(LocalDate d) {
        LocalDate now = LocalDate.now();
        return d.equals(now) ? "Today" : d.equals(now.minusDays(1)) ? "Yesterday" : d.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH));
    }

    private static String ago(double time) {
        long m = Math.max(0, (System.currentTimeMillis() - (long) time) / 60_000);
        if (m < 1) return "just now";
        if (m < 60) return m + " min ago";
        if (m < 24 * 60) return m / 60 + (m < 120 ? " hour ago" : " hours ago");
        return m / 1440 + (m < 2880 ? " day ago" : " days ago");
    }

    private ImageIcon thumb(Clip c) {
        return thumbs.computeIfAbsent(c.id, k -> {
            try {
                BufferedImage i = Picture.decode(Base64.getDecoder().decode(c.thumb));
                double scale = Math.min(1, 56.0 / Math.max(i.getWidth(), i.getHeight()));
                return new ImageIcon(i.getScaledInstance(Math.max(1, (int) (i.getWidth() * scale)), Math.max(1, (int) (i.getHeight() * scale)), Image.SCALE_SMOOTH));
            } catch (Exception e) { return new ImageIcon(new BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)); }
        });
    }

    private final class Rows implements ListCellRenderer<Object> {
        private final JPanel head = new JPanel(new BorderLayout()), row = new JPanel(new BorderLayout(10, 0)), words = new JPanel(), marks = new JPanel();
        private final JLabel title = new JLabel(), count = new JLabel(), text = new JLabel(), from = new JLabel(), image = new JLabel();
        private final Mark link = new Mark(), pin = new Mark();

        Rows() {
            Color dim = UIManager.getColor("Label.disabledForeground");
            head.setBorder(BorderFactory.createEmptyBorder(10, 12, 6, 14));
            title.setFont(title.getFont().deriveFont(Font.BOLD));
            for (JLabel l : List.of(title, count, from)) l.setForeground(dim);
            head.add(title); head.add(count, BorderLayout.EAST);
            row.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 0));
            words.setOpaque(false); marks.setOpaque(false);
            words.setLayout(new BoxLayout(words, BoxLayout.Y_AXIS));
            marks.setLayout(new BoxLayout(marks, BoxLayout.X_AXIS));
            text.putClientProperty("html.disable", true); from.putClientProperty("html.disable", true);  // clips are shown as they are
            from.setFont(from.getFont().deriveFont(from.getFont().getSize2D() - 1.5f));
            words.add(Box.createVerticalGlue()); words.add(text); words.add(Box.createVerticalStrut(3)); words.add(from); words.add(Box.createVerticalGlue());
            marks.add(link); marks.add(pin);
            row.add(image, BorderLayout.WEST); row.add(words); row.add(marks, BorderLayout.EAST);
        }

        @Override public Component getListCellRendererComponent(JList<?> l, Object o, int i, boolean on, boolean focus) {
            if (o instanceof Section s) {
                title.setText(s.title);
                title.setIcon(new Chevron(s.open));
                title.setIconTextGap(8);
                count.setText(String.valueOf(s.clips.size()));
                head.setBackground(l.getBackground());
                head.getAccessibleContext().setAccessibleName(s.title + ", " + s.clips.size() + " clips, " + (s.open ? "open" : "closed"));
                return head;
            }
            Clip c = (Clip) o;
            String line = c.text.strip();
            text.setText(line.substring(0, Math.min(300, line.length())).replaceAll("\\s+", " "));
            from.setText((c.deviceId.equals(core.engine == null ? "" : core.engine.deviceId) ? "This computer" : c.device) + " · " + ago(c.time));
            image.setIcon(c.isImage() ? thumb(c) : null);
            image.setVisible(c.isImage());
            link.kind = c.link() == null ? 0 : 1;
            pin.kind = c.pinned ? 3 : 2;
            row.setBackground(on ? selected : l.getBackground());
            Color ink = on ? selectedInk : l.getForeground();
            text.setForeground(ink); link.ink = pin.ink = ink;
            from.setForeground(on ? ink : UIManager.getColor("Label.disabledForeground"));
            row.getAccessibleContext().setAccessibleName(text.getText() + (c.pinned ? ", pinned" : ""));
            return row;
        }
    }

    private record Chevron(boolean open) implements javax.swing.Icon {
        @Override public int getIconWidth() { return 10; }
        @Override public int getIconHeight() { return 10; }
        @Override public void paintIcon(Component c, Graphics g0, int x, int y) {
            Graphics2D g = smooth(g0);
            g.setColor(c.getForeground());
            g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            if (open) { g.drawLine(x + 1, y + 3, x + 5, y + 7); g.drawLine(x + 5, y + 7, x + 9, y + 3); }
            else { g.drawLine(x + 3, y + 1, x + 7, y + 5); g.drawLine(x + 7, y + 5, x + 3, y + 9); }
            g.dispose();
        }
    }

    /** Drawn, because not every computer's fonts have these signs. 1: open link, 2: pin, 3: pinned. */
    private static final class Mark extends JComponent {
        int kind;
        Color ink;
        Mark() { Dimension d = new Dimension(ZONE, 34); setPreferredSize(d); setMinimumSize(d); setMaximumSize(new Dimension(ZONE, 400)); }
        @Override protected void paintComponent(Graphics g0) {
            if (kind == 0) return;
            Graphics2D g = smooth(g0);
            g.translate(getWidth() / 2 - 7, getHeight() / 2 - 7);
            g.setColor(kind == 2 ? new Color(ink.getRed(), ink.getGreen(), ink.getBlue(), 90) : ink);
            g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            if (kind == 1) { g.drawLine(3, 11, 11, 3); g.drawLine(5, 3, 11, 3); g.drawLine(11, 3, 11, 9); }
            else {
                int[] x = {4, 10, 9, 12, 2, 5}, y = {1, 1, 5, 9, 9, 5};
                if (kind == 3) g.fillPolygon(x, y, 6);
                g.drawPolygon(x, y, 6);
                g.drawLine(7, 9, 7, 13);
            }
            g.dispose();
        }
    }

    private static Graphics2D smooth(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    /** A clipboard with a tick, in the colours of the other apps. */
    static BufferedImage icon(int size) {
        BufferedImage i = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = smooth(i.getGraphics());
        g.scale(size / 64.0, size / 64.0);
        g.setColor(new Color(0x0b6e4f)); g.fillRoundRect(2, 2, 60, 60, 16, 16);
        g.setColor(Color.WHITE); g.fillRoundRect(16, 14, 32, 38, 7, 7);
        g.setColor(new Color(0xbfe5d6)); g.fillRoundRect(24, 9, 16, 10, 5, 5);
        g.setColor(new Color(0x0b6e4f)); g.setStroke(new BasicStroke(4.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine(24, 35, 30, 41); g.drawLine(30, 41, 40, 28);
        g.dispose();
        return i;
    }
}
