/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import sun.security.pkcs11.wrapper.CK_TOKEN_INFO;
import sun.security.pkcs11.wrapper.PKCS11;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.X509ExtendedKeyManager;
import java.io.File;
import java.net.Socket;
import java.net.http.HttpClient;
import java.security.AuthProvider;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * The token session for SPV: the card's certificate as the TLS client certificate towards ANAF's web services.
 *
 * Desktop: the person opens the session on the app's SPV page (a program's request opens that page) and the session
 * lasts while the page is open.
 * Container (no screen): the session opens when asked, if a PIN file is given (ANAF_PIN_FILE, a Docker secret).
 * Either way the PIN comes from the PIN file the watched folder uses, or the person types it; it never crosses the API.
 * The session closes when the card is removed or replaced, the window closes, the screen locks, the computer sleeps or
 * the user changes; nothing of it is written anywhere, so a restart closes it too.
 */
final class SpvSession {

    enum State {closed, pending, open, declined}

    private static final SpvSession INSTANCE = new SpvSession();

    static SpvSession get() {
        return INSTANCE;
    }

    private State state = State.closed;
    private String closedReason = "service_started";
    private String reason;
    private String subject, thumbprint, library;
    private Instant openedAt, closedAt = Instant.now();
    private Provider provider;
    private HttpClient http;
    private String tokenSerial;
    private Thread monitor;
    private String hint;
    /** Desktop: the last time the SPV page asked for the state; the session ends when the page has gone. */
    private volatile long pageSeen;
    /** false for a scheduled synchronization: no dialog is ever shown, the PIN file or nothing. */
    private volatile boolean interactive = true;
    /** A synchronization is using the session: the page being closed does not end it. */
    private volatile boolean held;

    static boolean headless() {
        return java.awt.GraphicsEnvironment.isHeadless() || !"true".equals(System.getProperty("duk.tray"));
    }

    synchronized JsonObject describe() {
        JsonObject o = new JsonObject();
        o.put("state", state.name());
        o.put("open", state == State.open);
        if (state == State.open) {
            o.put("subject", subject);
            o.put("thumbprint", thumbprint);
            o.put("openedAt", openedAt.toString());
        } else {
            if (closedReason != null) o.put("closedReason", closedReason);
            if (closedAt != null) o.put("closedAt", closedAt.toString());
        }
        o.put("mode", headless() ? "container" : "desktop");
        return o;
    }

    synchronized boolean isOpen() {
        return state == State.open;
    }

    synchronized HttpClient client() {
        return state == State.open ? http : null;
    }

    /**
     * false when a request is already waiting for the person. Desktop: the app's SPV page opens in the browser and
     * the person opens the session there (accept); container: the session opens now, with the PIN file.
     */
    boolean request(String why, String certificateHint) {
        synchronized (this) {
            if (state == State.pending) return false;
            if (state == State.open) return true;
            state = State.pending;
            reason = why;
            hint = certificateHint;
        }
        if (headless()) Thread.ofPlatform().name("spv-session").daemon().start(() -> open(certificateHint));
        else Desktop.browse(Desktop.base() + "/spv");
        return true;
    }

    synchronized String pendingReason() {
        return state == State.pending ? reason : null;
    }

    /** The person opened the session from the SPV page (desktop). */
    void accept() {
        String h;
        synchronized (this) {
            if (state == State.open) return;
            state = State.pending;
            h = hint;
        }
        pageSeen = System.currentTimeMillis();
        open(h);
    }

    /**
     * Opens the session now for a synchronization and says whether it is open. interactive: the person pressed the
     * button, so the app may ask for the PIN when there is no PIN file; a scheduled run never asks.
     */
    boolean openForSync(boolean mayAsk) {
        synchronized (this) {
            if (state == State.open) return true;
            state = State.pending;
            reason = null;
        }
        interactive = mayAsk;
        try {
            open(null);
        } finally {
            interactive = true;
        }
        return isOpen();
    }

    void hold(boolean on) {
        held = on;
        if (!on) pageSeen = System.currentTimeMillis();
    }

    synchronized String closedReason() {
        return closedReason;
    }

    /** The person declined a program's request on the SPV page. */
    synchronized void decline() {
        if (state == State.pending) {
            state = State.declined;
            closedReason = "declined";
            closedAt = Instant.now();
        }
    }

    void pageSeen() {
        pageSeen = System.currentTimeMillis();
    }

    private void open(String hint) {
        char[] pin = null;
        Provider p = null;
        try {
            String lib = cardLibrary();
            if (lib == null) {
                finish(null, "no_card");
                return;
            }
            String filePin = FolderWatcher.envPin();
            if (!headless() && filePin == null && interactive) {
                pin = askPin();
                if (pin == null) {
                    finish(null, "declined");
                    return;
                }
            } else if (filePin == null) {
                finish(null, "no_pin_file");
                return;
            }
            if (pin == null) pin = filePin.toCharArray();
            p = Security.getProvider("SunPKCS11").configure("--name=SPV\nlibrary=" + lib + "\n");
            KeyStore ks = KeyStore.getInstance("PKCS11", p);
            ks.load(null, pin);
            List<String> aliases = new ArrayList<>();
            for (String a : Collections.list(ks.aliases())) if (ks.isKeyEntry(a)) aliases.add(a);
            if (aliases.isEmpty()) {
                finish(p, "no_certificate");
                return;
            }
            String alias = aliases.get(0);
            if (hint != null && !hint.isBlank()) {
                for (String a : aliases) {
                    X509Certificate c = (X509Certificate) ks.getCertificate(a);
                    if (a.equalsIgnoreCase(hint) || thumb(c).equalsIgnoreCase(hint) || c.getSubjectX500Principal().getName().contains(hint)) alias = a;
                }
            }
            X509Certificate cert = (X509Certificate) ks.getCertificate(alias);
            PrivateKey key = (PrivateKey) ks.getKey(alias, null);
            HttpClient client = client(cert, key, p);
            synchronized (this) {
                provider = p;
                library = lib;
                http = client;
                subject = cert.getSubjectX500Principal().getName();
                thumbprint = thumb(cert);
                tokenSerial = serial(lib);
                openedAt = Instant.now();
                closedReason = null;
                state = State.open;
            }
            startMonitor();
        } catch (Exception e) {
            finish(p, e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("pin") ? "pin_refused" : "card_error");
            System.err.println("SPV: sesiunea nu s-a deschis: " + e.getClass().getSimpleName());
        } finally {
            if (pin != null) java.util.Arrays.fill(pin, '\0');
        }
    }

    private synchronized void finish(Provider p, String why) {
        state = why.equals("declined") ? State.declined : State.closed;
        closedReason = why;
        closedAt = Instant.now();
        if (p != null) logout(p);
    }

    /** Ends the session: the card logs out, the TLS client is dropped, the window goes. */
    synchronized void close(String why) {
        if (state != State.open) return;
        state = State.closed;
        closedReason = why;
        closedAt = Instant.now();
        http = null;
        subject = thumbprint = null;
        if (provider != null) logout(provider);
        provider = null;
    }

    private static void logout(Provider p) {
        try {
            if (p instanceof AuthProvider a) a.logout();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ TLS with the card's key

    /** TLS 1.2 with RSA PKCS#1 signatures only: the cards ANAF works with sign raw PKCS#1 blocks, not PSS. */
    private static HttpClient client(X509Certificate cert, PrivateKey key, Provider card) throws Exception {
        CardRsa.install();
        CardRsa.card = card;
        SSLContext ctx = SSLContext.getInstance("TLSv1.2");
        ctx.init(new KeyManager[]{new OneKey(cert, key)}, null, null);
        SSLParameters params = ctx.getDefaultSSLParameters();
        params.setProtocols(new String[]{"TLSv1.2"});
        params.setSignatureSchemes(new String[]{"rsa_pkcs1_sha256", "rsa_pkcs1_sha384", "rsa_pkcs1_sha512", "rsa_pkcs1_sha1",
                "ecdsa_secp256r1_sha256", "ecdsa_secp384r1_sha384"});
        // ANAF's gateway answers the first call with a redirect that sets its session cookies, then sends the
        // client back to the address it asked for: keep the cookies (in memory, for this session only) and follow
        return HttpClient.newBuilder().sslContext(ctx).sslParameters(params).connectTimeout(Duration.ofSeconds(20))
                .cookieHandler(new java.net.CookieManager(null, java.net.CookiePolicy.ACCEPT_ORIGINAL_SERVER))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    /** The session's one certificate, offered whenever ANAF asks for a client certificate. */
    private static final class OneKey extends X509ExtendedKeyManager {
        private final X509Certificate cert;
        private final PrivateKey key;

        OneKey(X509Certificate cert, PrivateKey key) {
            this.cert = cert;
            this.key = key;
        }

        public String[] getClientAliases(String t, Principal[] i) { return new String[]{"spv"}; }
        public String chooseClientAlias(String[] t, Principal[] i, Socket s) { return "spv"; }
        public String chooseEngineClientAlias(String[] t, Principal[] i, SSLEngine e) { return "spv"; }
        public String[] getServerAliases(String t, Principal[] i) { return null; }
        public String chooseServerAlias(String t, Principal[] i, Socket s) { return null; }
        public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[]{cert}; }
        public PrivateKey getPrivateKey(String a) { return key; }
    }

    // ------------------------------------------------------------------ the card and the machine

    /** The PKCS#11 driver that sees a token now (the same search as signing). */
    private static String cardLibrary() {
        for (String lib : ro.incremental.anaf.common.Pkcs11Drivers.candidates(null, "")) {
            try {
                if (PKCS11.getInstance(lib, "C_GetFunctionList", null, false).C_GetSlotList(true).length > 0) return lib;
            } catch (Throwable ignored) {
                // not this driver
            }
        }
        return null;
    }

    private static String serial(String lib) {
        try {
            PKCS11 p = PKCS11.getInstance(lib, "C_GetFunctionList", null, false);
            long[] slots = p.C_GetSlotList(true);
            if (slots.length == 0) return null;
            CK_TOKEN_INFO t = p.C_GetTokenInfo(slots[0]);
            return new String(t.serialNumber).trim();
        } catch (Throwable e) {
            return null;
        }
    }

    private void startMonitor() {
        Thread t = Thread.ofPlatform().name("spv-monitor").daemon().unstarted(() -> {
            long last = System.currentTimeMillis();
            String user = consoleUser();
            while (isOpen()) {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    return;
                }
                long now = System.currentTimeMillis();
                String lib;
                String expected;
                synchronized (this) {
                    lib = library;
                    expected = tokenSerial;
                }
                if (now - last > 20_000) close("sleep");
                else if (lib != null && serial(lib) == null) close("token_removed");
                else if (expected != null && !expected.equals(serial(lib))) close("certificate_changed");
                else if (!headless() && !held && now - pageSeen > 45_000) close("window_closed");
                else if (!headless() && screenLocked()) close("screen_locked");
                else if (!headless() && user != null && !user.equals(consoleUser())) close("user_switch");
                last = now;
            }
        });
        monitor = t;
        t.start();
    }

    private static boolean mac() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");
    }

    private static boolean windows() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    }

    /** macOS: the session flag ioreg reports; Windows: the lock screen's process is running. */
    private static boolean screenLocked() {
        try {
            if (mac()) return run("ioreg", "-n", "Root", "-d1").contains("\"CGSSessionScreenIsLocked\"=Yes");
            if (windows()) return ProcessHandle.allProcesses().anyMatch(p -> p.info().command().map(c -> c.toLowerCase(Locale.ROOT).endsWith("logonui.exe")).orElse(false));
        } catch (Exception ignored) {
        }
        return false;
    }

    private static String consoleUser() {
        try {
            if (mac()) return run("stat", "-f", "%Su", "/dev/console").trim();
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String run(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        p.waitFor();
        return out;
    }

    static String thumb(X509Certificate c) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(c.getEncoded())).toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ the PIN, when there is no PIN file (desktop only)

    /** The card's PIN typed in a dialog of the app itself, never through the page or the API; null when cancelled. */
    private static char[] askPin() throws Exception {
        return askPin("PIN-ul cardului pentru sesiunea SPV:", "easyforme.ro: sesiune SPV");
    }

    /** The same dialog, for another use of the card (signing a form). */
    static char[] askPin(String question, String title) throws Exception {
        char[][] result = new char[1][];
        java.awt.EventQueue.invokeAndWait(() -> {
            javax.swing.JPasswordField field = new javax.swing.JPasswordField(12);
            int choice = javax.swing.JOptionPane.showConfirmDialog(null, new Object[]{question, field},
                    title, javax.swing.JOptionPane.OK_CANCEL_OPTION, javax.swing.JOptionPane.QUESTION_MESSAGE);
            result[0] = choice == javax.swing.JOptionPane.OK_OPTION ? field.getPassword() : null;
        });
        return result[0];
    }

}
