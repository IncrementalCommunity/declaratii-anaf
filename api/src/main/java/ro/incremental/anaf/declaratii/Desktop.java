/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.AWTException;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.File;
import java.net.BindException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The desktop application: the service (lazy mirror, MCP at /mcp) in the background, DUKIntegrator's window, and a
 * tray icon that keeps both running when the window is closed. The same program also runs without a window:
 *   DUKIntegrator mcp      MCP over stdio, for Claude Desktop and similar clients
 *   DUKIntegrator serve    the service only;  DUKIntegrator batch <folder> ...  a folder of declarations
 */
public final class Desktop {

    static final int DEFAULT_PORT = 5180;

    private Desktop() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].startsWith("-")) {
            DukGui.runCli(args);     // DUKIntegrator's own command line: -v, -p, -s, -c ...
            return;
        }
        if (args.length > 0 && !args[0].equals("desktop")) {
            JobQueueServer.main(args);   // mcp, serve, batch
            return;
        }
        boolean tray = SystemTray.isSupported();
        System.setProperty("duk.tray", String.valueOf(tray));
        int port = System.getenv("PORT") != null ? Integer.parseInt(System.getenv("PORT")) : DEFAULT_PORT;
        boolean serving = true;
        try {
            JobQueueServer.serve(port);
        } catch (BindException e) {
            serving = false;   // another copy is already running: its service answers
            System.err.println("easyforme.app: portul " + port + " este deja folosit; folosesc serviciul care ruleaza deja");
        }
        // with a tray: the welcome window first, DUKIntegrator's window from the tray or from the welcome window
        try {
            ro.incremental.anaf.common.AppDirs.dir();     // migrates older "easyforme.ro" / "DUKIntegrator" data folders
            Folders.path(Folders.Kind.DOCUMENTS);   // the first start of this version keeps the folders where they were
        } catch (Exception ignored) {
        }
        if (tray) System.setProperty("duk.nowindow", "true");
        try {
            if (java.awt.Taskbar.isTaskbarSupported() && java.awt.Taskbar.getTaskbar().isSupported(java.awt.Taskbar.Feature.ICON_IMAGE)) {
                java.awt.Taskbar.getTaskbar().setIconImage(appIcon());
            }
        } catch (Exception ignored) {
            // no Dock or task bar icon to set on this system
        }
        DukGui.initHidden();
        if (tray) {
            addTray(port, serving);
            if (!welcomeHidden().isFile()) showWelcome("http://127.0.0.1:" + port);
        }
    }

    private static TrayMenu menu;

    /**
     * The tray: DUKIntegrator, the portal (every web page is reached from its menu), the three folders alike, About
     * (with the assistant's connection and the start at login) and Exit. It opens on a left click too.
     */
    private static void addTray(int port, boolean serving) throws AWTException {
        String base = "http://127.0.0.1:" + port;
        LoginItem.migrate();
        TrayIcon icon = new TrayIcon(icon(), "easyforme.app" + (serving ? " — portal local pe " + base : ""));
        FolderWatcher watcher = null;
        if (serving) {   // a second copy of the app leaves the archive's synchronization and the watched folder to the first one
            SpvSync.notifier = msg -> icon.displayMessage("easyforme.app: SPV", msg, TrayIcon.MessageType.INFO);
            SpvSync.schedule();
            watcher = new FolderWatcher(msg -> {
                icon.displayMessage("easyforme.app: folder monitorizat", msg, TrayIcon.MessageType.INFO);
                if (menu != null) menu.refresh();
            });
        }
        List<TrayMenu.Entry> entries = new ArrayList<>();
        if (DukGui.available()) entries.add(TrayMenu.item("Deschide DUKIntegrator", DukGui::openWindow));
        entries.add(TrayMenu.item("Portal local", () -> browse(base + "/")));
        entries.add(new TrayMenu.Separator());
        entries.add(folderMenu(Folders.Kind.WATCHED, watcher == null ? List.of() : watchedEntries(watcher)));
        entries.add(folderMenu(Folders.Kind.ARCHIVE, List.of()));
        entries.add(folderMenu(Folders.Kind.DOCUMENTS, List.of()));
        entries.add(new TrayMenu.Separator());
        entries.add(TrayMenu.item("Despre easyforme.app…", () -> showWelcome(base)));
        entries.add(TrayMenu.item("Ieșire", () -> System.exit(0)));
        menu = new TrayMenu(entries);
        menu.attach(icon);
        FolderWatcher w = watcher;
        Folders.listen(k -> {
            if (k == Folders.Kind.WATCHED && w != null) {
                w.stop();
                w.start();
            }
            menu.refresh();
        });
        icon.setImageAutoSize(true);
        SystemTray.getSystemTray().add(icon);
        if (watcher != null) watcher.start();
    }

    /** A folder's submenu: where it is, open it, move it (with what it holds), put it back in its default place. */
    private static TrayMenu.Sub folderMenu(Folders.Kind k, List<TrayMenu.Entry> extra) {
        List<TrayMenu.Entry> l = new ArrayList<>();
        l.add(new TrayMenu.Info(() -> Folders.path(k).toString() + (Folders.env(k) != null ? " (" + k.env + ")" : "")));
        l.add(TrayMenu.item("Deschide folderul", () -> {
            try {
                openFolder(k);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null, Folders.path(k) + "\n" + e.getMessage());
            }
        }));
        l.add(new TrayMenu.Item(() -> "Schimbă locația…", () -> Folders.env(k) == null, () -> inBackground(() -> chooseAndMove(k))));
        l.add(new TrayMenu.Item(() -> "Revino la locația implicită", () -> Folders.custom(k), () -> {
            if (JOptionPane.showConfirmDialog(null, "Mut " + k.label.toLowerCase(java.util.Locale.ROOT) + ", cu tot ce este in el, din\n  "
                    + Folders.path(k) + "\nin\n  " + Folders.defaultPath(k) + " ?", k.label, JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            inBackground(() -> Folders.reset(k));
        }));
        if (!extra.isEmpty()) {
            l.add(new TrayMenu.Separator());
            l.addAll(extra);
        }
        return new TrayMenu.Sub(k.label, l);
    }

    interface Job {
        String run() throws Exception;
    }

    /** A move can take a while (an archive of years): off the event thread, with its outcome in a dialog. */
    private static void inBackground(Job job) {
        Thread.ofPlatform().name("foldere").daemon().start(() -> {
            try {
                String msg = job.run();
                if (msg != null) java.awt.EventQueue.invokeLater(() -> JOptionPane.showMessageDialog(null, msg, "easyforme.app", JOptionPane.INFORMATION_MESSAGE));
            } catch (Exception e) {
                java.awt.EventQueue.invokeLater(() -> JOptionPane.showMessageDialog(null, e.getMessage(), "easyforme.app", JOptionPane.ERROR_MESSAGE));
            }
            if (menu != null) menu.refresh();
        });
    }

    static void openFolder(Folders.Kind k) throws Exception {
        File dir = Folders.path(k).toFile();
        Files.createDirectories(dir.toPath());
        java.awt.Desktop.getDesktop().open(dir);
    }

    /**
     * Asks where the folder should go and confirms the place (a folder that already holds other things gets one of
     * its own inside it), then moves it with what it holds, on the calling thread. null when the person cancelled.
     * The tray and the portal's Folders page both ask this way.
     */
    static String chooseAndMove(Folders.Kind k) throws Exception {
        Path[] target = new Path[1];
        Exception[] failed = new Exception[1];
        java.awt.EventQueue.invokeAndWait(() -> {
            javax.swing.JFrame owner = topOwner();
            try {
                Path now = Folders.path(k);
                javax.swing.JFileChooser chooser = new javax.swing.JFileChooser(Files.isDirectory(now) ? now.getParent().toFile() : McpServer.documentsDir().toFile());
                chooser.setDialogTitle(k.label + ": alegeți noua locație");
                chooser.setFileSelectionMode(javax.swing.JFileChooser.DIRECTORIES_ONLY);
                chooser.setApproveButtonText("Alege");
                if (chooser.showOpenDialog(owner) != javax.swing.JFileChooser.APPROVE_OPTION) return;
                Path to = Folders.target(k, chooser.getSelectedFile().toPath());
                if (to.equals(now)) return;
                if (JOptionPane.showConfirmDialog(owner, "Mut " + k.label.toLowerCase(java.util.Locale.ROOT) + ", cu tot ce este in el, din\n  " + now + "\nin\n  " + to + " ?",
                        k.label, JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) target[0] = to;
            } catch (Exception e) {
                failed[0] = e;
            } finally {
                owner.dispose();
            }
        });
        if (failed[0] != null) throw failed[0];
        return target[0] == null ? null : Folders.moveTo(k, target[0]);
    }

    /** An invisible window on top of the others, so a dialog asked for from the browser does not open behind it. */
    private static javax.swing.JFrame topOwner() {
        javax.swing.JFrame f = new javax.swing.JFrame("easyforme.app");
        f.setUndecorated(true);
        f.setType(java.awt.Window.Type.UTILITY);
        f.setAlwaysOnTop(true);
        f.setIconImage(appIcon());
        f.setSize(1, 1);
        f.setLocationRelativeTo(null);
        try {
            f.setOpacity(0f);
        } catch (RuntimeException ignored) {
            // no translucent windows: one pixel shows
        }
        f.setVisible(true);
        f.toFront();
        return f;
    }

    /**
     * The watched folder's own entries: turn it on, sign automatically with a card, how it works. Declarations dropped
     * there (and in its subfolders) become PDFs, or .err.txt files, without opening anything.
     */
    private static List<TrayMenu.Entry> watchedEntries(FolderWatcher watcher) {
        return List.of(
                new TrayMenu.Check("Activ", watcher::active, on -> {
                    watcher.setActive(on);
                    menu.refresh();
                }),
                new TrayMenu.Item(() -> watcher.signing() ? "Semnare automată: cardul " + watcher.card() + " (oprește)" : "Semnare automată…", () -> true, () -> {
                    if (watcher.signing()) watcher.stopSigning();
                    else askSigning(watcher);
                    menu.refresh();
                }),
                TrayMenu.item("Cum funcționează…", () -> JOptionPane.showMessageDialog(null, """
                        Puneti in folder (sau intr-un subfolder) declaratia XML si, daca trebuie atasat ceva (contractul la C168),
                        o arhiva ZIP cu acelasi nume: test1_168.xml si test1_168.zip.

                        Langa ea apar, in cateva secunde:
                          test1_168.pdf (test1_168-semnat.pdf cu semnarea automata) si test1_168.ok.txt, sau
                          test1_168.err.txt cu motivul, daca declaratia are erori sau semnarea nu a mers.

                        Fisierul .ok.txt sau .err.txt arata ca declaratia a fost prelucrata.
                        Stergeti-l si declaratia este prelucrata din nou.
                        PIN-ul pentru semnarea automata ramane doar in memorie, pana la iesirea din aplicatie.""",
                        "Folder monitorizat", JOptionPane.INFORMATION_MESSAGE)));
    }

    private static void askSigning(FolderWatcher watcher) {
        File dir = SignWebService.configDir();
        String[] cards = dir == null ? new String[0] : dir.list((d, n) -> n.toLowerCase(java.util.Locale.ROOT).endsWith(".cfg"));
        if (cards == null || cards.length == 0) {
            JOptionPane.showMessageDialog(null, "Nu gasesc fisierele .cfg ale cardurilor in " + dir);
            return;
        }
        java.util.Arrays.sort(cards);
        javax.swing.JComboBox<String> card = new javax.swing.JComboBox<>(java.util.stream.Stream.concat(java.util.stream.Stream.of(SignWebService.AUTO),
                java.util.Arrays.stream(cards).map(c -> c.replaceAll("(?i)\\.cfg$", ""))).toArray(String[]::new));
        if (watcher.card() != null) card.setSelectedItem(watcher.card());
        javax.swing.JPasswordField pin = new javax.swing.JPasswordField(12);
        javax.swing.JTextField certificate = new javax.swing.JTextField(watcher.certificate() == null ? "" : watcher.certificate(), 20);
        javax.swing.JPanel p = new javax.swing.JPanel(new java.awt.GridLayout(0, 1, 4, 4));
        p.add(new javax.swing.JLabel("Cardul (*autoDetect: driverul gasit pe calculator care vede cardul):"));
        p.add(card);
        boolean pinFile = new File(ro.incremental.anaf.common.AppDirs.dir(), "pin").isFile() || System.getenv("ANAF_PIN_FILE") != null || System.getenv("ANAF_PIN") != null;
        p.add(new javax.swing.JLabel(pinFile ? "PIN (gol: cel din fisierul pin):" : "PIN (ramane doar in memorie):"));
        p.add(pin);
        p.add(new javax.swing.JLabel("Certificatul, daca pe card sunt mai multe (optional):"));
        p.add(certificate);
        if (JOptionPane.showConfirmDialog(null, p, "Semnare automata", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        String code = new String(pin.getPassword());
        if (code.isEmpty() && !pinFile) return;
        // an empty PIN with a pin file: the watcher reads the file when it signs
        watcher.setSigning((String) card.getSelectedItem(), certificate.getText().trim(), code.isEmpty() ? null : code);
    }

    static final String ISSUES = "https://github.com/IncrementalCommunity/easyforme-app/issues";

    private static String version() {
        return System.getProperty("jpackage.app-version", "");
    }

    private static File welcomeHidden() {
        return new File(ro.incremental.anaf.common.AppDirs.dir(), "fara-bun-venit");
    }

    /**
     * About: what the app does and where it lives, the ways in, how to connect an assistant and whether it starts at
     * login; shown at start until the person turns it off.
     */
    static void showWelcome(String base) {
        java.awt.EventQueue.invokeLater(() -> {
            javax.swing.JFrame f = new javax.swing.JFrame("Despre easyforme.app");
            f.setIconImage(appIcon());
            javax.swing.JPanel panel = new javax.swing.JPanel();
            panel.setLayout(new javax.swing.BoxLayout(panel, javax.swing.BoxLayout.Y_AXIS));
            panel.setBorder(javax.swing.BorderFactory.createEmptyBorder(18, 22, 14, 22));
            javax.swing.JLabel text = new javax.swing.JLabel("<html><div style='width:430px'>"
                    + "<div style='font-size:16px'><b>easyforme.app</b></div>"
                    + "<p>Un mod mai simplu de a lucra cu ANAF, pe calculatorul dumneavoastră. Aplicația rămâne în tray "
                    + "(bara de meniu); un clic pe pictogramă deschide meniul.</p>"
                    + "<p>&bull; <b>Portalul local</b>, în browser, pe acest calculator: mesaje SPV și facturi electronice, formularele C168 și D212, "
                    + "validare, PDF și semnare pentru toate declarațiile, folderele aplicației.<br>"
                    + "&bull; <b>DUKIntegrator</b>, programul ANAF, cu fereastra lui.<br>"
                    + "&bull; <b>Folderul monitorizat</b>, <b>arhiva SPV</b> și <b>documentele create de asistent</b>, fiecare cu submeniul lui: "
                    + "le deschideți sau le mutați în alt loc, cu tot ce este în ele.<br>"
                    + "&bull; <b>Asistent AI</b> (MCP): Claude sau alt asistent completează formularele împreună cu dumneavoastră.</p>"
                    + "<p>easyforme.app este cadoul meu pentru micii întreprinzători și contabilii lor (<a href='https://easyforme.ro'>easyforme.ro</a>).<br><b>" + WebForms.aboutValue("name") + "</b>"
                    + (WebForms.aboutValue("email").isEmpty() ? "" : " · " + WebForms.aboutValue("email"))
                    + ", arhitect de soluții cloud, AI și date. Ajut companii să-și construiască strategia de AI și de date și să-și integreze sistemele.</p>"
                    + "<p><b>Aplicația e gratuită.</b> Pentru consultanță, suport dedicat sau extinderea ei (funcții noi, integrare cu programele firmei) mă puteți angaja: programați o discuție cu mine.</p>"
                    + "<p>Ceva nu merge sau lipsește? Spuneți-mi pe GitHub, la Issues: orice problemă raportată face aplicația mai bună pentru toți.</p>"
                    + "<p style='color:gray'>Proiect neoficial, gratuit, cu sursele la vedere, oferit „așa cum este”, fără garanții" + (version().isEmpty() ? "" : ", versiunea " + version())
                    + ". Datele rămân pe acest calculator.</p></div></html>");
            text.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
            panel.add(text);
            panel.add(javax.swing.Box.createVerticalStrut(10));
            Object[][] links = {
                    {"Deschide portalul local", (Runnable) () -> browse(base + "/")},
                    {"Deschide DUKIntegrator", (Runnable) DukGui::openWindow},
                    {"Conectare asistent AI (MCP)…", (Runnable) () -> showMcp(base)},
                    {"Scrie-mi un e-mail", (Runnable) () -> browse("mailto:" + WebForms.aboutRaw("email"))},
                    {"Contact și programări (alexproca.eu)", (Runnable) () -> browse(WebForms.aboutRaw("link"))},
                    {"Raportează o problemă pe GitHub", (Runnable) () -> browse(ISSUES)},
                    {"Termeni și condiții", (Runnable) () -> browse("https://easyforme.ro/termeni")}};
            for (Object[] l : links) {
                if (l[0].equals("Deschide DUKIntegrator") && !DukGui.available()) continue;
                if (l[0].equals("Scrie-mi un e-mail") && WebForms.aboutRaw("email").isEmpty()) continue;
                if (l[0].equals("Contact și programări (alexproca.eu)") && !WebForms.aboutRaw("link").matches("https?://\\S+")) continue;
                JButton b = new JButton((String) l[0]);
                b.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
                b.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, b.getPreferredSize().height));
                b.addActionListener(e -> ((Runnable) l[1]).run());
                panel.add(b);
                panel.add(javax.swing.Box.createVerticalStrut(4));
            }
            if (LoginItem.supported()) {
                javax.swing.JCheckBox atLogin = new javax.swing.JCheckBox("Pornește easyforme.app la autentificare", LoginItem.enabled());
                atLogin.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
                atLogin.addActionListener(e -> {
                    try {
                        LoginItem.set(atLogin.isSelected());
                    } catch (Exception ex) {
                        atLogin.setSelected(LoginItem.enabled());
                        JOptionPane.showMessageDialog(f, ex.getMessage());
                    }
                });
                panel.add(javax.swing.Box.createVerticalStrut(6));
                panel.add(atLogin);
            }
            javax.swing.JCheckBox hide = new javax.swing.JCheckBox("Nu mai arăta la pornire");
            JButton ok = new JButton("OK");
            ok.addActionListener(e -> {
                try {
                    if (hide.isSelected()) {
                        welcomeHidden().getParentFile().mkdirs();
                        welcomeHidden().createNewFile();
                    }
                } catch (Exception ignored) {
                }
                f.dispose();
            });
            javax.swing.JPanel bottom = new javax.swing.JPanel(new java.awt.BorderLayout());
            bottom.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
            bottom.add(hide, java.awt.BorderLayout.WEST);
            bottom.add(ok, java.awt.BorderLayout.EAST);
            panel.add(javax.swing.Box.createVerticalStrut(8));
            panel.add(bottom);
            f.setContentPane(panel);
            f.getRootPane().setDefaultButton(ok);
            f.setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
            f.pack();
            f.setLocationRelativeTo(null);
            f.setVisible(true);
            f.toFront();
        });
    }

    /** The app's own service, as the SPV page and the browser reach it. */
    static String base() {
        String p = System.getenv("PORT");
        return "http://127.0.0.1:" + (p != null ? p : String.valueOf(DEFAULT_PORT));
    }

    static void browse(String url) {
        try {
            java.awt.Desktop.getDesktop().browse(URI.create(url));
        } catch (Exception e) {
            JOptionPane.showMessageDialog(null, url);
        }
    }

    /** How to connect an assistant: the HTTP address, and the stdio command for Claude Desktop's configuration. */
    private static void showMcp(String base) {
        String config = mcpConfig();
        String text = """
                Un asistent AI se poate conecta la easyforme.app prin MCP (Model Context Protocol) si poate completa \
                pentru dumneavoastra C168 (inregistrarea contractului de inchiriere) si D212 (declaratia unica pentru chirii): \
                va pune intrebari, apoi easyforme.app creeaza, valideaza si salveaza PDF-ul, pe care il incarcati in SPV.

                Adresa MCP (HTTP, doar pe acest calculator):
                  %s/mcp

                Claude Desktop: Settings > Developer > Edit Config, adaugati in claude_desktop_config.json:
                %s

                Documentele create ajung in: %s
                (tray > Documente generate de asistent > Schimba locatia, ca sa le mutati)
                """.formatted(base, config, Folders.path(Folders.Kind.DOCUMENTS));
        JTextArea area = new JTextArea(text, 22, 70);
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JButton copy = new JButton("Copiaza configuratia");
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(config), null));
        JOptionPane.showOptionDialog(null, new JScrollPane(area), "Asistent AI (MCP)", JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE, null, new Object[]{copy, "Inchide"}, "Inchide");
    }

    /** Claude Desktop's configuration for this app's MCP over stdio (also on the portal's About page). */
    static String mcpConfig() {
        String app = System.getProperty("jpackage.app-path");
        String command = app != null ? app : "declaratii-anaf";
        return """
                {
                  "mcpServers": {
                    "easyforme.app": {
                      "command": "%s",
                      "args": ["mcp"]
                    }
                  }
                }""".formatted(command.replace("\\", "\\\\"));
    }

    /** A small blue square with a white "D". */
    /** The app's icon for windows, the Dock and the task bar (easyforme.png, the same "e" as the tray's). */
    static java.awt.Image appIcon() {
        try (java.io.InputStream in = Desktop.class.getResourceAsStream("/easyforme.png")) {
            if (in != null) return javax.imageio.ImageIO.read(in);
        } catch (Exception ignored) {
        }
        return icon();
    }

    private static BufferedImage icon() {
        int s = 64;
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0x00, 0x52, 0x9b));
        g.fillRoundRect(2, 2, s - 4, s - 4, 14, 14);
        g.setColor(Color.WHITE);
        // a small "e", from electronic and from easyforme.ro; centred on the letter's own shape, not its line box
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 56));
        java.awt.geom.Rectangle2D box = g.getFont().createGlyphVector(g.getFontRenderContext(), "e").getVisualBounds();
        g.drawString("e", (float) ((s - box.getWidth()) / 2 - box.getX()), (float) ((s - box.getHeight()) / 2 - box.getY()));
        g.dispose();
        return img;
    }
}
