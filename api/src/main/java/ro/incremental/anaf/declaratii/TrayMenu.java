/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import javax.swing.JCheckBoxMenuItem;
import javax.swing.JDialog;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.CheckboxMenuItem;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The tray's menu, described once and shown in one of two ways. On macOS, AWT's own menu, which the system opens on
 * any click. Elsewhere a Swing menu that the app opens itself on a left or a right click, since AWT's opens on the
 * right click only; it is built again each time it opens, so its labels are always current.
 */
final class TrayMenu {

    sealed interface Entry permits Item, Check, Info, Sub, Separator {
    }

    record Item(Supplier<String> label, BooleanSupplier enabled, Runnable run) implements Entry {
    }

    record Check(String label, BooleanSupplier state, Consumer<Boolean> set) implements Entry {
    }

    /** A line that only informs (a folder's path). */
    record Info(Supplier<String> label) implements Entry {
    }

    record Sub(String label, List<Entry> items) implements Entry {
    }

    record Separator() implements Entry {
    }

    static Item item(String label, Runnable run) {
        return new Item(() -> label, () -> true, run);
    }

    private final List<Entry> entries;
    private PopupMenu awt;
    private JDialog host;

    TrayMenu(List<Entry> entries) {
        this.entries = entries;
    }

    private static boolean systemMenu() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac");
    }

    void attach(TrayIcon icon) {
        if (systemMenu()) {
            awt = new PopupMenu();
            fill(awt, entries);
            icon.setPopupMenu(awt);
            return;
        }
        icon.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseReleased(MouseEvent e) {
                if (e.getButton() == MouseEvent.BUTTON1 || e.getButton() == MouseEvent.BUTTON3) show(e.getX(), e.getY());
            }
        });
    }

    /** Labels and states read again: AWT's menu keeps what it was given. */
    void refresh() {
        if (awt != null) EventQueue.invokeLater(() -> {
            awt.removeAll();
            fill(awt, entries);
        });
    }

    // ------------------------------------------------------------- AWT (macOS)

    private static void fill(java.awt.Menu m, List<Entry> list) {
        for (Entry e : list) {
            switch (e) {
                case Item i -> {
                    MenuItem mi = new MenuItem(i.label().get());
                    mi.setEnabled(i.enabled().getAsBoolean());
                    mi.addActionListener(a -> i.run().run());
                    m.add(mi);
                }
                case Check c -> {
                    CheckboxMenuItem ci = new CheckboxMenuItem(c.label(), c.state().getAsBoolean());
                    ci.addItemListener(a -> c.set().accept(ci.getState()));
                    m.add(ci);
                }
                case Info i -> {
                    MenuItem mi = new MenuItem(i.label().get());
                    mi.setEnabled(false);
                    m.add(mi);
                }
                case Sub s -> {
                    java.awt.Menu sub = new java.awt.Menu(s.label());
                    fill(sub, s.items());
                    m.add(sub);
                }
                case Separator s -> m.addSeparator();
            }
        }
    }

    // ------------------------------------------------------------- Swing (Windows, Linux)

    private static void fill(JPopupMenu m, List<Entry> list) {
        for (Entry e : list) {
            switch (e) {
                case Item i -> {
                    JMenuItem mi = new JMenuItem(i.label().get());
                    mi.setEnabled(i.enabled().getAsBoolean());
                    mi.addActionListener(a -> i.run().run());
                    m.add(mi);
                }
                case Check c -> {
                    JCheckBoxMenuItem ci = new JCheckBoxMenuItem(c.label(), c.state().getAsBoolean());
                    ci.addActionListener(a -> c.set().accept(ci.isSelected()));
                    m.add(ci);
                }
                case Info i -> {
                    JMenuItem mi = new JMenuItem(i.label().get());
                    mi.setEnabled(false);
                    m.add(mi);
                }
                case Sub s -> {
                    JMenu sub = new JMenu(s.label());
                    fill(sub.getPopupMenu(), s.items());
                    m.add(sub);
                }
                case Separator s -> m.addSeparator();
            }
        }
    }

    /**
     * A Swing menu needs a window to belong to: a tiny one at the pointer, which takes the focus so that a click
     * anywhere else closes the menu, and goes away with it.
     */
    private void show(int x, int y) {
        if (host != null) host.dispose();
        JPopupMenu menu = new JPopupMenu();
        fill(menu, entries);
        JDialog h = new JDialog();
        h.setUndecorated(true);
        h.setType(Window.Type.UTILITY);
        h.setAlwaysOnTop(true);
        h.setBounds(x, y, 1, 1);
        try {
            h.setOpacity(0f);
        } catch (RuntimeException ignored) {
            // no translucent windows here: one pixel shows
        }
        host = h;
        menu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                h.dispose();
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
                h.dispose();
            }
        });
        h.addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent e) {
                // a click elsewhere; the menu's own windows (submenus) do not take the focus
                if (e.getOppositeWindow() == null || e.getOppositeWindow().getOwner() != h) menu.setVisible(false);
            }
        });
        h.setVisible(true);
        h.toFront();
        h.requestFocus();
        Dimension d = menu.getPreferredSize();
        Rectangle screen = usableScreen(x, y);
        // the task bar is usually at the bottom: the menu opens upwards and leftwards from the pointer when it must
        int dx = x + d.width > screen.x + screen.width ? -d.width : 0;
        int dy = y + d.height > screen.y + screen.height ? -d.height : 0;
        menu.show(h, dx, dy);
    }

    private static Rectangle usableScreen(int x, int y) {
        for (GraphicsDevice dev : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
            GraphicsConfiguration gc = dev.getDefaultConfiguration();
            Rectangle b = gc.getBounds();
            if (b.contains(x, y)) {
                Insets in = Toolkit.getDefaultToolkit().getScreenInsets(gc);
                return new Rectangle(b.x + in.left, b.y + in.top, b.width - in.left - in.right, b.height - in.top - in.bottom);
            }
        }
        Dimension s = Toolkit.getDefaultToolkit().getScreenSize();
        return new Rectangle(0, 0, s.width, s.height);
    }
}
