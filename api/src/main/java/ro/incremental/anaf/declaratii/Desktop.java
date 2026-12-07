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
            System.err.println("DUKIntegrator: portul " + port + " este deja folosit; folosesc serviciul care ruleaza deja");
        }
        general.Main.main(new String[0]);
        if (tray) addTray(port, serving);
    }

    private static void addTray(int port, boolean serving) throws AWTException {
        String base = "http://127.0.0.1:" + port;
        PopupMenu menu = new PopupMenu();
        menu.add(item("Deschide DUKIntegrator", general.Main::openWindow));
        menu.add(item("Formulare C168 și D212", () -> browse(base + "/formular")));
        menu.add(item("Pagina web (validare, PDF)", () -> browse(base + "/")));
        menu.add(item("Folderul cu PDF-urile create de asistent", () -> {
            try {
                java.awt.Desktop.getDesktop().open(McpServer.outputDir().toFile());
            } catch (Exception e) {
                JOptionPane.showMessageDialog(null, e.getMessage());
            }
        }));
        menu.add(item("Conectare asistent AI (MCP)…", () -> showMcp(base)));
        menu.addSeparator();
        menu.add(item("Ieșire", () -> System.exit(0)));
        TrayIcon icon = new TrayIcon(icon(), "DUKIntegrator" + (serving ? " — serviciu pe " + base : ""), menu);
        icon.setImageAutoSize(true);
        icon.addActionListener(e -> general.Main.openWindow());   // double-click (Windows, Linux)
        SystemTray.getSystemTray().add(icon);
    }

    private static MenuItem item(String label, Runnable action) {
        MenuItem m = new MenuItem(label);
        m.addActionListener(e -> action.run());
        return m;
    }

    private static void browse(String url) {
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
                    "dukintegrator": {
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
            return "~/Documents/DUKIntegrator";
        }
    }

    /** A small blue square with a white "D". */
    private static BufferedImage icon() {
        int s = 64;
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0x00, 0x52, 0x9b));
        g.fillRoundRect(2, 2, s - 4, s - 4, 14, 14);
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 44));
        var fm = g.getFontMetrics();
        g.drawString("D", (s - fm.stringWidth("D")) / 2, (s - fm.getHeight()) / 2 + fm.getAscent());
        g.dispose();
        return img;
    }
}
