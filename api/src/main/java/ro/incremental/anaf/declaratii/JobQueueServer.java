/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

/**
 * The validator service on the JDK's own HTTP server (com.sun.net.httpserver), one virtual thread per request,
 * or, with "batch", a run over a folder of declarations without any server (Batch).
 *
 *   PORT (5180; 5000 is AirPlay's on macOS), HOST (127.0.0.1), ANAF_TOKEN / ANAF_TOKEN_SCOPE (AccessFilter), ANAF_ALLOWED_ORIGINS (CORSFilter),
 *   ANAF_TLS_KEYSTORE / ANAF_TLS_PASSWORD (HTTPS), ANAF_MAX_UPLOAD_MB (64)
 *
 * Created on 18/03/16.
 */
public class JobQueueServer {

    private static final String TLS_KEYSTORE = System.getenv("ANAF_TLS_KEYSTORE");

    /** A route: method, path pattern ("/forms/{form}/versions", "/anaf/{path...}") and its handler. */
    record Route(String method, String[] segments, Handler handler) {
    }

    interface Handler {
        Response handle(Request r) throws Exception;
    }

    static final List<Route> ROUTES = new ArrayList<>();

    static void route(String method, String pattern, Handler handler) {
        ROUTES.add(new Route(method, pattern.equals("/") ? new String[0] : pattern.substring(1).split("/"), handler));
    }

    static {
        ValidateWebService page = new ValidateWebService();
        FormsWebService forms = new FormsWebService();
        SignWebService sign = new SignWebService();

        // the portal: home, the shared style, script and icon, the folders (Portal); every page has the same menu
        route("GET", "/", Portal::home);
        route("GET", "/portal.css", Portal::css);
        route("GET", "/portal.js", Portal::js);
        route("GET", "/easyforme.png", Portal::icon);
        route("GET", "/foldere", Portal::folders);
        route("GET", "/foldere/stare", Portal::foldersState);
        route("POST", "/foldere/{key}/{action}", Portal::folderAction);
        route("GET", "/validare", r -> page.index());
        route("GET", "/robots.txt", r -> Response.ok(page.robots(), MediaType.TEXT_PLAIN + ";charset=utf-8").build());
        route("GET", "/available", r -> Response.ok(page.available(), MediaType.TEXT_PLAIN + ";charset=utf-8").build());
        route("GET", "/ajutor", r -> Response.status(302).header("Location", "/ajutor/_K2R54.html").build());
        route("GET", "/ajutor/{path...}", r -> page.help(r.p("path")));
        route("POST", "/upload", r -> page.upload(Uploads.xml(r.file("file")), r.field("decName"), r.flag("validateOnly")));

        route("GET", "/health", r -> forms.health());
        route("GET", "/forms", r -> forms.forms());
        route("POST", "/forms/validate", r -> r.isMultipart()
                ? forms.validateUploadDetect(r.q("form"), r.q("version"), r.q("options"), Uploads.xml(r.file("file")))
                : forms.validateBodyDetect(r.q("form"), r.q("version"), Uploads.xml(r.bodyStream())));
        route("POST", "/forms/pdf", r -> r.isMultipart()
                ? forms.pdfUploadDetect(r.q("form"), r.q("version"), r.q("options"), Uploads.xml(r.file("file")), r.file("zip"))
                : forms.pdfBodyDetect(r.q("form"), r.q("version"), Uploads.xml(r.bodyStream())));
        route("POST", "/forms/sign", r -> sign.signXml(r.q("form"), r.q("version"), r.q("options"), Uploads.xml(r.file("file")),
                r.file("zip"), r.field("pin"), r.field("token"), r.field("certificate")));
        route("GET", "/forms/{form}/versions", r -> forms.versions(r.p("form")));
        route("GET", "/forms/{form}/documents", r -> forms.documents(r.p("form")));
        route("GET", "/forms/{form}/options", r -> forms.options(r.p("form"), r.q("version")));
        route("POST", "/forms/{form}/validate", r -> r.isMultipart()
                ? forms.validateUpload(r.p("form"), r.q("version"), r.q("options"), Uploads.xml(r.file("file")))
                : forms.validateBody(r.p("form"), r.q("version"), Uploads.xml(r.bodyStream())));
        route("POST", "/forms/{form}/pdf", r -> r.isMultipart()
                ? forms.pdfUpload(r.p("form"), r.q("version"), r.q("options"), Uploads.xml(r.file("file")), r.file("zip"))
                : forms.pdfBody(r.p("form"), r.q("version"), Uploads.xml(r.bodyStream())));
        route("GET", "/anaf/{path...}", r -> forms.file(r.p("path")));
        route("GET", "/mirror", r -> Response.status(302).header("Location", "/mirror/static/10/Anaf/Declaratii_R/descarcare_declaratii.htm").build());
        route("GET", "/mirror/{path...}", r -> forms.mirror(r.p("path"), mirrorBase(r)));

        route("GET", "/despre", WebForms::about);
        route("GET", "/formular", WebForms::page);
        route("GET", "/formular/d212.json", WebForms::d212Model);
        route("GET", "/formular/d212", r -> WebForms.page212(r));
        route("POST", "/formular/d212/complet", WebForms::d212Complete);
        route("POST", "/formular/{form}", r -> WebForms.create(r, r.p("form")));
        route("POST", "/mcp", McpServer::http);
        route("GET", "/mcp", r -> FormsWebService.error(405, "MCP: trimiteti mesajele JSON-RPC cu POST"));

        route("GET", "/sign/tokens", r -> sign.tokens());
        route("POST", "/pdf/sign", r -> sign.signPdf(Uploads.pdf(r.file("file")), r.field("pin"), r.field("token"), r.field("certificate")));
        route("POST", "/pdf/check", r -> sign.check(r.q("form"), Uploads.pdf(r.file("file"))));

        // SPV through the card's certificate (SpvService), its own key on every call
        route("GET", "/version", r -> SpvService.version());
        route("GET", "/status", SpvService::status);
        route("GET", "/spv/v1/session", SpvService::session);
        route("POST", "/spv/v1/session/request", SpvService::requestSession);
        route("GET", "/spv/v1/messages", SpvService::messages);
        route("GET", "/spv/v1/messages/{id}", SpvService::message);
        // the desktop app's own SPV page
        route("GET", "/spv", SpvService::page);
        route("GET", "/spv/page/state", SpvService::pageState);
        route("POST", "/spv/page/open", SpvService::pageOpen);
        route("POST", "/spv/page/decline", SpvService::pageDecline);
        route("POST", "/spv/page/close", SpvService::pageClose);
        route("POST", "/spv/page/sync", SpvService::pageSync);
        route("GET", "/spv/page/archive", SpvService::pageArchive);
        route("GET", "/spv/page/archive/{source}/{id}", SpvService::pageArchived);
        route("GET", "/spv/page/invoice/{id}", SpvService::pageInvoice);
        // ANAF's public registers (Registers)
        route("GET", "/registers/v1/statements", Registers::statements);
        route("POST", "/registers/v1/{register}", Registers::lookup);
        // the local archive, for other programs
        route("GET", "/archive/v1/messages", SpvService::apiArchive);
        route("GET", "/archive/v1/messages/{source}/{id}", SpvService::apiArchived);
        route("GET", "/archive/v1/invoices/{id}", SpvService::apiInvoice);
        route("GET", "/archive/v1/invoices/{id}/pdf", SpvService::apiInvoicePdf);
        route("POST", "/spv/page/receipts", SpvService::pageReceipts);
        // issued e-invoices, for other programs
        route("POST", "/einvoice/v1/submissions", Einvoice::submit);
        route("GET", "/einvoice/v1/submissions/{documentId}", Einvoice::status);
        route("GET", "/einvoice/v1/authorisation", Einvoice::authorisation);
        route("GET", "/einvoice/callback", Einvoice::callback);
        route("GET", "/spv/page/einvoice", Einvoice::pageState);
        route("POST", "/spv/page/einvoice/{action}", Einvoice::pageAction);
        route("GET", "/spv/page/forms", SpvService::pageForms);
        route("GET", "/spv/page/forms/{id}/file/{kind}", SpvService::pageFormFile);
        route("POST", "/spv/page/forms/{id}/{action}", SpvService::pageFormAction);
        route("POST", "/archive/v1/receipts", SpvService::apiReceipts);
        route("GET", "/spv/page/export", SpvService::pageExport);
        route("GET", "/archive/v1/export", SpvService::apiExport);
        route("GET", "/archive/v1/sync", SpvService::apiSyncState);
        route("POST", "/archive/v1/sync", SpvService::apiSync);
        route("GET", "/spv/page/messages", SpvService::pageMessages);
        route("GET", "/spv/page/messages/{id}", SpvService::pageMessage);
    }

    /**
     * bin/api                     the service (default)
     * bin/api serve               the same
     * bin/api batch <folder> ...  no server: validate a folder and leave PDFs or .err.txt files (see Batch)
     * bin/api mcp                 MCP over stdio, for an AI assistant (see McpServer)
     * bin/api desktop             the service in the background, DUKIntegrator's window and a tray icon (see Desktop)
     * bin/api card-bridge <a> <b> a card shared by p11-kit, carried between a Unix socket and a TCP port (see CardBridge)
     */
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("card-bridge")) {
            CardBridge.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        CardBridge.fromEnvironment();   // a card shared from the host, for serve, batch and mcp alike
        if (args.length > 0 && args[0].equals("batch")) {
            Batch.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && args[0].equals("mcp")) {
            McpServer.stdio();
            return;
        }
        if (args.length > 0 && args[0].equals("desktop")) {
            Desktop.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && !args[0].equals("serve")) {
            System.err.println("Folosire: api [serve] | api batch <folder> [optiuni] | api mcp | api desktop | api card-bridge <asculta> <tinta>");
            System.exit(2);
        }
        serve();
    }

    static void serve() throws Exception {
        serve(System.getenv("PORT") != null ? Integer.parseInt(System.getenv("PORT")) : Desktop.DEFAULT_PORT);
    }

    static void serve(int port) throws Exception {
        String host = System.getenv("HOST");
        if (host == null || host.isEmpty()) host = "127.0.0.1";   // this machine only, unless HOST says otherwise

        InetSocketAddress address = new InetSocketAddress(host, port);
        HttpServer server;
        if (TLS_KEYSTORE != null && !TLS_KEYSTORE.isEmpty()) {
            HttpsServer https = HttpsServer.create(address, 0);
            https.setHttpsConfigurator(new HttpsConfigurator(sslContext()));
            server = https;
        } else {
            server = HttpServer.create(address, 0);
        }
        server.createContext("/", JobQueueServer::serve);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        warnIfExposed(host);
        server.start();
        System.out.println("declaratii-anaf listening on " + (TLS_KEYSTORE != null && !TLS_KEYSTORE.isEmpty() ? "https" : "http")
                + "://" + host + ":" + port
                + (AccessFilter.TOKEN != null ? " (bearer token " + (AccessFilter.TOKEN_FOR_ALL ? "for every call" : "for calls from other machines") + ")" : ""));
    }

    static void serve(HttpExchange exchange) throws IOException {
        Request r = new Request(exchange);
        Response response;
        try {
            response = AccessFilter.check(r);
            if (response == null) response = r.method.equals("OPTIONS") ? Response.noContent().build() : dispatch(r);
        } catch (Request.TooLarge e) {
            response = FormsWebService.error(413, e.getMessage());
        } catch (java.util.zip.ZipException e) {
            response = FormsWebService.error(400, "Arhiva ZIP nu poate fi citita: " + e.getMessage());
        } catch (IOException e) {
            response = FormsWebService.error(400, e.getMessage());
        } catch (Throwable t) {
            t.printStackTrace();
            response = FormsWebService.error(500, t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        CORSFilter.decorate(r, exchange.getResponseHeaders());
        write(exchange, r, response);
    }

    /** http(s)://<host as the client called it>/mirror/, behind a proxy from X-Forwarded-Proto and X-Forwarded-Host. */
    static String mirrorBase(Request r) {
        String proto = r.header("X-Forwarded-Proto");
        proto = proto == null ? "" : proto.split(",")[0].trim().toLowerCase(java.util.Locale.ROOT);
        if (!proto.equals("http") && !proto.equals("https")) proto = TLS_KEYSTORE != null && !TLS_KEYSTORE.isEmpty() ? "https" : "http";
        String host = r.header("X-Forwarded-Host");
        if (host == null || host.isBlank()) host = r.header("Host");
        if (host == null || host.isBlank() || !host.matches("[A-Za-z0-9.\\-:\\[\\]]+")) host = "127.0.0.1";
        return proto + "://" + host.split(",")[0].trim() + "/mirror/";
    }

    private static Response dispatch(Request r) throws Exception {
        String[] parts = r.path.equals("/") || r.path.isEmpty() ? new String[0] : r.path.substring(1).split("/", -1);
        boolean pathMatched = false;
        for (Route route : ROUTES) {
            if (!matches(route, parts, r)) continue;
            pathMatched = true;
            String method = r.method.equals("HEAD") ? "GET" : r.method;
            if (route.method().equals(method)) return route.handler().handle(r);
        }
        return pathMatched ? FormsWebService.error(405, "Metoda " + r.method + " nu este permisa pentru " + r.path)
                : FormsWebService.error(404, "Nu exista " + r.path);
    }

    private static boolean matches(Route route, String[] parts, Request r) {
        String[] seg = route.segments();
        r.pathParams.clear();
        for (int i = 0; i < seg.length; i++) {
            String s = seg[i];
            if (s.startsWith("{") && s.endsWith("...}")) {
                if (i >= parts.length) return false;
                r.pathParams.put(s.substring(1, s.length() - 4), String.join("/", java.util.Arrays.copyOfRange(parts, i, parts.length)));
                return true;
            }
            if (i >= parts.length) return false;
            if (s.startsWith("{") && s.endsWith("}")) {
                if (parts[i].isEmpty()) return false;
                r.pathParams.put(s.substring(1, s.length() - 1), parts[i]);
            } else if (!s.equals(parts[i])) {
                return false;
            }
        }
        return seg.length == parts.length;
    }

    private static void write(HttpExchange exchange, Request r, Response response) throws IOException {
        for (String[] h : response.headers) exchange.getResponseHeaders().add(h[0], h[1]);
        Object e = response.entity;
        byte[] bytes = null;
        File file = null;
        if (e instanceof String s) bytes = s.getBytes(StandardCharsets.UTF_8);
        else if (e instanceof byte[] b) bytes = b;
        else if (e instanceof File f) file = f;
        else if (e != null) bytes = e.toString().getBytes(StandardCharsets.UTF_8);
        if (e != null) exchange.getResponseHeaders().set("Content-Type", response.type);
        boolean head = r.method.equals("HEAD");
        long length = bytes != null ? bytes.length : file != null ? file.length() : 0;
        if (response.status == 204 || e == null) {
            exchange.sendResponseHeaders(response.status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(response.status, head ? -1 : length);
        if (!head) {
            try (OutputStream out = exchange.getResponseBody()) {
                if (bytes != null) out.write(bytes);
                else try (InputStream in = Files.newInputStream(file.toPath())) {
                    in.transferTo(out);
                }
            }
        }
        exchange.close();
    }

    /** HTTPS from ANAF_TLS_KEYSTORE (PKCS#12 or JKS), password in ANAF_TLS_PASSWORD. */
    private static SSLContext sslContext() throws Exception {
        char[] password = System.getenv("ANAF_TLS_PASSWORD") == null ? new char[0] : System.getenv("ANAF_TLS_PASSWORD").toCharArray();
        KeyStore ks = KeyStore.getInstance(new File(TLS_KEYSTORE), password);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private static void warnIfExposed(String host) {
        boolean local;
        try {
            local = InetAddress.getByName(host).isLoopbackAddress();
        } catch (Exception e) {
            local = false;
        }
        if (local) return;
        if (AccessFilter.TOKEN == null) {
            System.err.println("WARNING: listening on " + host + " without ANAF_TOKEN: anyone who reaches this port can validate "
                    + "and create PDFs; signing from other machines is refused until ANAF_TOKEN is set.");
        }
        if (TLS_KEYSTORE == null || TLS_KEYSTORE.isEmpty()) {
            System.err.println("WARNING: listening on " + host + " over plain HTTP: the bearer token and the card PIN cross the "
                    + "network in clear. Set ANAF_TLS_KEYSTORE, or reach the service through an SSH tunnel or a VPN.");
        }
    }
}
