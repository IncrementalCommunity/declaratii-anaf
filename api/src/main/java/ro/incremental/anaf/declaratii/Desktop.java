package ro.incremental.anaf.declaratii;

import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.AWTException;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.File;
import java.net.BindException;
import java.net.URI;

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
            general.Main.main(args);     // DUKIntegrator's own command line: -v, -p, -s, -c ...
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
            System.err.println("easyforme.ro: portul " + port + " este deja folosit; folosesc serviciul care ruleaza deja");
        }
        // with a tray: the welcome window first, DUKIntegrator's window from the tray or from the welcome window
        try {
            general.UserData.dir();     // an older "DUKIntegrator" data folder becomes "easyforme.ro"
            McpServer.outputDir();      // and so does the one in Documents, before the watched folder is read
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
        general.Main.main(new String[0]);
        if (tray) {
            addTray(port, serving);
            if (!welcomeHidden().isFile()) showWelcome("http://127.0.0.1:" + port);
        }
    }

    private static void addTray(int port, boolean serving) throws AWTException {
        String base = "http://127.0.0.1:" + port;
        PopupMenu menu = new PopupMenu();
        menu.add(item("Deschide DUKIntegrator", general.Main::openWindow));
        menu.add(item("Formulare C168 și D212", () -> browse(base + "/formular")));
        menu.add(item("Mesaje SPV", () -> browse(base + "/spv")));
        menu.add(item("Deschide folderul de arhive", () -> {
            try {
                File dir = Archive.dir();
                dir.mkdirs();
                java.awt.Desktop.getDesktop().open(dir);
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null, Archive.dir().getPath() + "\n" + e.getMessage());
            }
        }));
        menu.add(item("Pagina web (validare, PDF)", () -> browse(base + "/")));
        menu.add(item("Folderul cu PDF-urile create de asistent", () -> {
            try {
                java.awt.Desktop.getDesktop().open(McpServer.outputDir().toFile());
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null, e.getMessage());
            }
        }));
        menu.add(item("Conectare asistent AI (MCP)…", () -> showMcp(base)));
        LoginItem.migrate();
        if (LoginItem.supported()) {
            java.awt.CheckboxMenuItem atLogin = new java.awt.CheckboxMenuItem("Pornește la autentificare", LoginItem.enabled());
            atLogin.addItemListener(e -> {
                try {
                    LoginItem.set(atLogin.getState());
                } catch (Exception ex) {
                    atLogin.setState(LoginItem.enabled());
                    JOptionPane.showMessageDialog(null, ex.getMessage());
                }
            });
            menu.add(atLogin);
        }
        TrayIcon icon = new TrayIcon(icon(), "easyforme.ro" + (serving ? " — serviciu pe " + base : ""), menu);
        if (serving) {   // a second copy of the app leaves the archive's synchronization to the first one
            SpvSync.notifier = msg -> icon.displayMessage("easyforme.ro: SPV", msg, TrayIcon.MessageType.INFO);
            SpvSync.schedule();
        }
        if (serving) {   // a second copy of the app leaves the watched folder to the first one
            menu.addSeparator();
            menu.add(watchedFolderMenu(icon));
        }
        menu.addSeparator();
        menu.add(item("Despre easyforme.ro", () -> showWelcome(base)));
        menu.add(item("Ieșire", () -> System.exit(0)));
        icon.setImageAutoSize(true);
        icon.addActionListener(e -> general.Main.openWindow());   // double-click (Windows, Linux)
        SystemTray.getSystemTray().add(icon);
    }

    /**
     * The watched folder (FolderWatcher): choose it, turn it on, sign automatically with a card. Declarations dropped
     * there (and in its subfolders) become PDFs, or .err.txt files, without opening anything.
     */
    private static java.awt.Menu watchedFolderMenu(TrayIcon icon) {
        FolderWatcher watcher = new FolderWatcher(msg -> icon.displayMessage("easyforme.ro: folder monitorizat", msg, TrayIcon.MessageType.INFO));
        java.awt.Menu m = new java.awt.Menu("Folder monitorizat");
        MenuItem status = new MenuItem();
        status.setEnabled(false);
        java.awt.CheckboxMenuItem on = new java.awt.CheckboxMenuItem("Activ", watcher.active());
        MenuItem signItem = new MenuItem();
        Runnable refresh = () -> {
            File f = watcher.folder();
            status.setLabel(f == null ? "(niciun folder ales)" : f.getAbsolutePath());
            on.setState(watcher.active());
            signItem.setLabel(watcher.signing() ? "Semnare automată: cardul " + watcher.card() + " (oprește)" : "Semnare automată…");
        };
        on.addItemListener(e -> {
            if (watcher.folder() == null && !chooseFolder(watcher)) {
                on.setState(false);
                return;
            }
            watcher.setActive(on.getState());
            refresh.run();
        });
        m.add(status);
        m.add(on);
        m.add(item("Alege folderul…", () -> {
            if (chooseFolder(watcher)) {
                watcher.stop();
                watcher.start();
            }
            refresh.run();
        }));
        m.add(item("Deschide folderul", () -> {
            try {
                if (watcher.folder() != null) java.awt.Desktop.getDesktop().open(watcher.folder());
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null, e.getMessage());
            }
        }));
        signItem.addActionListener(e -> {
            if (watcher.signing()) watcher.stopSigning();
            else askSigning(watcher);
            refresh.run();
        });
        m.add(signItem);
        m.add(item("Cum funcționează…", () -> JOptionPane.showMessageDialog(null, """
                Puneti in folder (sau intr-un subfolder) declaratia XML si, daca trebuie atasat ceva (contractul la C168),
                o arhiva ZIP cu acelasi nume: test1_168.xml si test1_168.zip.

                Langa ea apar, in cateva secunde:
                  test1_168.pdf (test1_168-semnat.pdf cu semnarea automata) si test1_168.ok.txt, sau
                  test1_168.err.txt cu motivul, daca declaratia are erori sau semnarea nu a mers.

                Fisierul .ok.txt sau .err.txt arata ca declaratia a fost prelucrata.
                Stergeti-l si declaratia este prelucrata din nou.
                PIN-ul pentru semnarea automata ramane doar in memorie, pana la iesirea din aplicatie.""",
                "Folder monitorizat", JOptionPane.INFORMATION_MESSAGE)));
        refresh.run();
        watcher.start();
        return m;
    }

    private static boolean chooseFolder(FolderWatcher watcher) {
        javax.swing.JFileChooser chooser = new javax.swing.JFileChooser(watcher.folder() != null ? watcher.folder()
                : new File(System.getProperty("user.home"), "Documents"));
        chooser.setDialogTitle("Folderul monitorizat");
        chooser.setFileSelectionMode(javax.swing.JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) return false;
        watcher.setFolder(chooser.getSelectedFile());
        return true;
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
        boolean pinFile = new File(general.UserData.dir(), "pin").isFile() || System.getenv("ANAF_PIN_FILE") != null || System.getenv("ANAF_PIN") != null;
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

    private static MenuItem item(String label, Runnable action) {
        MenuItem m = new MenuItem(label);
        m.addActionListener(e -> action.run());
        return m;
    }

    static final String ISSUES = "https://github.com/IncrementalCommunity/easyforme.ro/issues";

    private static String version() {
        return System.getProperty("jpackage.app-version", "");
    }

    private static File welcomeHidden() {
        return new File(general.UserData.dir(), "fara-bun-venit");
    }

    /** What the app does and where it lives, with the ways in; shown at start until the person turns it off. */
    static void showWelcome(String base) {
        java.awt.EventQueue.invokeLater(() -> {
            javax.swing.JFrame f = new javax.swing.JFrame("easyforme.ro");
            f.setIconImage(appIcon());
            javax.swing.JPanel panel = new javax.swing.JPanel();
            panel.setLayout(new javax.swing.BoxLayout(panel, javax.swing.BoxLayout.Y_AXIS));
            panel.setBorder(javax.swing.BorderFactory.createEmptyBorder(18, 22, 14, 22));
            javax.swing.JLabel text = new javax.swing.JLabel("<html><div style='width:430px'>"
                    + "<div style='font-size:16px'><b>easyforme.ro</b></div>"
                    + "<p>Un mod mai simplu de a lucra cu ANAF, pe calculatorul dumneavoastră. Aplicația rămâne în tray "
                    + "(bara de meniu), de unde se deschide orice de mai jos.</p>"
                    + "<p>&bull; <b>Mesaje SPV și facturi electronice</b>: arhivă locală, adusă cu certificatul de pe card.<br>"
                    + "&bull; <b>Formulare pentru persoane fizice</b>: contractul de închiriere (C168) și declarația unică (D212).<br>"
                    + "&bull; <b>DUKIntegrator</b>: validare, PDF și semnare pentru toate declarațiile.<br>"
                    + "&bull; <b>Folder monitorizat</b> și <b>asistent AI</b> (MCP), din meniul din tray.</p>"
                    + "<p>easyforme.ro este cadoul meu pentru micii întreprinzători și contabilii lor.<br><b>" + WebForms.aboutValue("name") + "</b>"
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
                    {"Mesaje SPV și facturi electronice", (Runnable) () -> browse(base + "/spv")},
                    {"Închirieri: C168 și D212 pentru chirii", (Runnable) () -> browse(base + "/formular")},
                    {"Declarația unică D212, completă", (Runnable) () -> browse(base + "/formular/d212")},
                    {"Deschide DUKIntegrator", (Runnable) general.Main::openWindow},
                    {"Scrie-mi un e-mail", (Runnable) () -> browse("mailto:" + WebForms.aboutRaw("email"))},
                    {"Contact și programări (alexproca.eu)", (Runnable) () -> browse(WebForms.aboutRaw("link"))},
                    {"Raportează o problemă pe GitHub", (Runnable) () -> browse(ISSUES)},
                    {"Termeni și condiții", (Runnable) () -> browse("https://easyforme.ro/termeni")}};
            for (Object[] l : links) {
                if (l[0].equals("Scrie-mi un e-mail") && WebForms.aboutRaw("email").isEmpty()) continue;
                if (l[0].equals("Contact și programări (alexproca.eu)") && !WebForms.aboutRaw("link").matches("https?://\\S+")) continue;
                JButton b = new JButton((String) l[0]);
                b.setAlignmentX(java.awt.Component.LEFT_ALIGNMENT);
                b.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, b.getPreferredSize().height));
                b.addActionListener(e -> ((Runnable) l[1]).run());
                panel.add(b);
                panel.add(javax.swing.Box.createVerticalStrut(4));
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
        String app = System.getProperty("jpackage.app-path");
        String command = app != null ? app : "declaratii-anaf";
        String config = """
                {
                  "mcpServers": {
                    "easyforme.ro": {
                      "command": "%s",
                      "args": ["mcp"]
                    }
                  }
                }""".formatted(command.replace("\\", "\\\\"));
        String text = """
                Un asistent AI se poate conecta la DUKIntegrator prin MCP (Model Context Protocol) si poate completa \
                pentru dumneavoastra C168 (inregistrarea contractului de inchiriere) si D212 (declaratia unica pentru chirii): \
                va pune intrebari, apoi DUKIntegrator creeaza, valideaza si salveaza PDF-ul, pe care il incarcati in SPV.

                Adresa MCP (HTTP, doar pe acest calculator):
                  %s/mcp

                Claude Desktop: Settings > Developer > Edit Config, adaugati in claude_desktop_config.json:
                %s

                PDF-urile create ajung in: %s
                """.formatted(base, config, outputDirText());
        JTextArea area = new JTextArea(text, 22, 70);
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JButton copy = new JButton("Copiaza configuratia");
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(config), null));
        JOptionPane.showOptionDialog(null, new JScrollPane(area), "Asistent AI (MCP)", JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE, null, new Object[]{copy, "Inchide"}, "Inchide");
    }

    private static String outputDirText() {
        try {
            return McpServer.outputDir().toString();
        } catch (Exception e) {
            return "~/Documents/easyforme.ro";
        }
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
