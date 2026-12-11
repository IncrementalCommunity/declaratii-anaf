/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;

/**
 * The local portal: a home page, and on every page the same bar at the top, whose menu (the burger) reaches every
 * other page. The pages are plain HTML resources; wrap() gives each one the shared style (portal.css), the bar and the
 * small script that opens and closes the menu (portal.js). The Folders page shows and moves the app's three folders.
 */
final class Portal {

    record Page(String path, String title, String hint) {
    }

    /** The menu, in its order; the home page shows the same list. */
    static final List<Page> PAGES = List.of(
            new Page("/", "Acasă", ""),
            new Page("/spv", "Mesaje SPV și facturi electronice",
                    "Arhiva locală a mesajelor din Spațiul Privat Virtual și a facturilor primite, adusă cu certificatul de pe card. Recipise după indexul de încărcare."),
            new Page("/formular", "Închirieri: C168 și D212",
                    "Înregistrarea contractului de închiriere (C168) și declarația unică pentru chirii (D212), completate aici, cu PDF-ul de încărcat în SPV."),
            new Page("/formular/d212", "Declarația unică D212, completă",
                    "Toate secțiunile declarației unice: venituri din România și din străinătate, CAS, CASS, persoane în întreținere."),
            new Page("/validare", "Validare, PDF și semnare",
                    "Orice declarație ANAF: validatorul ANAF, PDF-ul, semnarea cu certificatul calificat și verificarea unui PDF."),
            new Page("/foldere", "Foldere",
                    "Folderul monitorizat, arhiva SPV și documentele create de asistent: unde sunt, deschidere și mutare."),
            new Page("/despre", "Despre și asistent AI",
                    "Cine a făcut aplicația, cum o conectați la Claude sau la alt asistent AI (MCP) și cum raportați o problemă."));

    private static final String CSS = WebForms.resourceText("/portal.css");
    private static final String JS = WebForms.resourceText("/portal.js");

    private Portal() {
    }

    /** The page with the portal's style, script and bar; "path" marks its entry in the menu. */
    static String wrap(String html, String path) {
        String head = "<link rel=\"icon\" href=\"/easyforme.png\"><link rel=\"stylesheet\" href=\"/portal.css\"><script src=\"/portal.js\" defer></script>\n";
        html = html.replaceFirst("(?i)<title>", Matcher.quoteReplacement(head) + "<title>");
        return html.replaceFirst("(?i)<body([^>]*)>", "<body$1>\n" + Matcher.quoteReplacement(bar(path)));
    }

    static Response html(String html) {
        return Response.ok(html, MediaType.TEXT_HTML + ";charset=utf-8").header("Cache-Control", "no-cache").build();
    }

    private static String bar(String path) {
        StringBuilder nav = new StringBuilder();
        String here = "";
        for (Page p : PAGES) {
            boolean on = p.path().equals(path);
            if (on) here = p.title();
            nav.append("<a href=\"").append(p.path()).append('"').append(on ? " class=\"on\" aria-current=\"page\"" : "").append('>')
                    .append(esc(p.title())).append("</a>");
        }
        return "<header class=\"ef-bar\">"
                + "<details class=\"ef-menu\"><summary aria-label=\"Meniu\" title=\"Meniu\"><span></span></summary><nav>" + nav + "</nav></details>"
                + "<a class=\"ef-brand\" href=\"/\"><img src=\"/easyforme.png\" alt=\"\">easyforme.ro</a>"
                + (path.equals("/") || here.isEmpty() ? "" : "<span class=\"ef-here\">" + esc(here) + "</span>")
                + "</header>\n";
    }

    // ------------------------------------------------------------- pages

    private static final String HOME = wrap(WebForms.resourceText("/home.html").replace("<!--PAGES-->", cards()), "/");
    private static final String FOLDERS = wrap(WebForms.resourceText("/foldere.html"), "/foldere");

    private static String cards() {
        StringBuilder b = new StringBuilder();
        for (Page p : PAGES) {
            if (p.path().equals("/")) continue;
            b.append("<a class=\"card\" href=\"").append(p.path()).append("\"><b>").append(esc(p.title())).append("</b><span>")
                    .append(esc(p.hint())).append("</span></a>\n");
        }
        return b.toString();
    }

    static Response home(Request r) {
        return html(HOME);
    }

    static Response folders(Request r) {
        return html(FOLDERS);
    }

    static Response css(Request r) {
        return Response.ok(CSS, "text/css;charset=utf-8").header("Cache-Control", "no-cache").build();
    }

    static Response js(Request r) {
        return Response.ok(JS, "text/javascript;charset=utf-8").header("Cache-Control", "no-cache").build();
    }

    static Response icon(Request r) throws java.io.IOException {
        try (java.io.InputStream in = Portal.class.getResourceAsStream("/easyforme.png")) {
            if (in == null) return FormsWebService.error(404, "Nu exista");
            return Response.ok(in.readAllBytes(), "image/png").header("Cache-Control", "max-age=86400").build();
        }
    }

    // ------------------------------------------------------------- the folders

    /** The desktop app, asked from this computer: only then may the page open or move a folder. */
    private static boolean desktop(Request r) {
        return Boolean.getBoolean("duk.tray") && AccessFilter.isLoopback(r.remoteAddress());
    }

    /** GET /foldere/stare: each folder, where it is and what may be done with it. */
    static Response foldersState(Request r) {
        boolean desktop = desktop(r);
        JsonArray list = new JsonArray();
        for (Folders.Kind k : Folders.Kind.values()) {
            JsonObject o = new JsonObject();
            Path p = Folders.path(k);
            o.put("key", k.key);
            o.put("label", k.label);
            o.put("path", p.toString());
            o.put("defaultPath", Folders.defaultPath(k).toString());
            o.put("custom", Folders.custom(k));
            if (Folders.env(k) != null) o.put("env", k.env);
            o.put("exists", Files.isDirectory(p));
            o.put("canOpen", desktop);
            o.put("canMove", desktop && Folders.env(k) == null);
            if (k == Folders.Kind.WATCHED) o.put("active", new FolderWatcher(msg -> { }).active());
            list.add(o);
        }
        JsonObject out = new JsonObject();
        out.put("folders", list);
        out.put("desktop", desktop);
        return FormsWebService.json(200, out);
    }

    /** POST /foldere/{key}/{deschide|alege|implicit}: open it, move it to a place chosen in a dialog, or put it back. */
    static Response folderAction(Request r) {
        Folders.Kind k = Folders.Kind.of(r.p("key"));
        if (k == null) return FormsWebService.error(404, "Nu exista folderul " + r.p("key"));
        if (!desktop(r)) return FormsWebService.error(403, "Folderele se deschid si se muta doar din aplicatia de pe acest calculator");
        try {
            String msg;
            switch (r.p("action")) {
                case "deschide" -> {
                    Desktop.openFolder(k);
                    msg = "Deschis: " + Folders.path(k);
                }
                case "alege" -> {
                    msg = Desktop.chooseAndMove(k);
                    if (msg == null) msg = "";
                }
                case "implicit" -> msg = Folders.reset(k);
                default -> {
                    return FormsWebService.error(404, "Actiune necunoscuta");
                }
            }
            JsonObject o = new JsonObject();
            o.put("message", msg);
            o.put("path", Folders.path(k).toString());
            return FormsWebService.json(200, o);
        } catch (Exception e) {
            return FormsWebService.error(400, e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
