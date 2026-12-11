/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Files a form session's PDF with ANAF, the way a person does it in the browser, in one of two ways:
 *   portal       the person's own SPV, entered with user name and password (the file "spv-login" in the user's
 *                easyforme.ro folder: user=..., password=...) and the code ANAF sends by e-mail, which the person
 *                pastes on the SPV page; for the unsigned PDF of a person's own declaration
 *   certificate  ANAF's page for filing with a qualified certificate, reached with the card as TLS client
 *                certificate; for the signed PDF
 *
 * Nothing here knows ANAF's pages by heart: each page is read as it comes, its form is filled in and posted. The flow
 * stops, with nothing filed, at any page that is not what the next step needs. It always stops once before filing:
 * "ready" shows where the PDF would go and with which fields, and only confirm() posts it. Every page seen is kept in
 * the session's folder (trimitere/), the answer to the upload as the proof (dovada-incarcare.html).
 *
 * The password is read when the flow starts and is never written or logged; a refused password is not tried again.
 */
final class Submission {
    static final String PORTAL_ENTRY = env("ANAF_PORTAL_URL", "https://pfinternet.anaf.ro/");
    static final String CERTIFICATE_ENTRY = env("ANAF_DECL_URL", "https://decl.anaf.ro/WAS6DUS/");

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    record Field(String tag, String type, String name, String value, List<String> options) {
        boolean typed() {
            return tag.equals("input") && List.of("text", "tel", "number", "email", "").contains(type) || tag.equals("textarea");
        }
    }

    record Form(URI action, boolean post, boolean multipart, List<Field> fields) {
        Field first(String type) {
            for (Field f : fields) if (f.tag().equals("input") && f.type().equals(type)) return f;
            return null;
        }

        List<Field> typed() {
            return fields.stream().filter(Field::typed).toList();
        }
    }

    record Page(URI uri, int status, byte[] body, String html) {
    }

    private static final class Flow {
        final String session, method;
        HttpClient http;
        boolean openedCard;
        String stage = "starting", message = "";
        Form pending;      // the form that takes the e-mail code
        Form upload;       // the form that takes the PDF
        Path file;
        int step;

        Flow(String session, String method) {
            this.session = session;
            this.method = method;
        }
    }

    private static final Map<String, Flow> FLOWS = new ConcurrentHashMap<>();

    private Submission() {
    }

    /** Where the flow of this session is, for the page; "none" when there is none. */
    static JsonObject state(String id) {
        Flow f = FLOWS.get(id);
        JsonObject o = new JsonObject();
        if (f == null) {
            o.put("stage", "none");
            return o;
        }
        o.put("stage", f.stage);
        o.put("method", f.method);
        o.put("message", f.message);
        if (f.upload != null) {
            o.put("target", f.upload.action().getHost() + f.upload.action().getPath());
            o.put("file", f.file.getFileName().toString());
            JsonArray fields = new JsonArray();
            for (Field x : f.upload.fields()) {
                if (x.type().equals("hidden") || x.type().equals("file") || x.type().equals("submit") || x.type().equals("button") || x.name().isEmpty()) continue;
                JsonObject j = new JsonObject();
                j.put("name", x.name());
                j.put("value", x.value());
                if (!x.options().isEmpty()) j.put("options", new JsonArray(x.options()));
                fields.add(j);
            }
            o.put("fields", fields);
        }
        return o;
    }

    /** Starts filing: signs in and goes on until the e-mail code is needed, the upload page is found, or something is not as expected. */
    static JsonObject start(String id, String method) throws Exception {
        FormSessions.Session s = FormSessions.need(id);
        cancel(s.id());
        if (!"portal".equals(method) && !"certificate".equals(method)) throw new IllegalArgumentException("Metoda este portal sau certificate");
        Flow f = new Flow(s.id(), method);
        FLOWS.put(s.id(), f);
        try {
            if (s.status().equals(FormSessions.SENT)) return fail(f, "Formularul a fost deja trimis.");
            Path signed = FormSessions.file(s, "signed"), pdf = FormSessions.file(s, "pdf");
            if (method.equals("certificate")) {
                if (signed == null) return fail(f, "Depunerea cu certificat cere PDF-ul semnat: semnati intai formularul.");
                f.file = signed;
                SpvSession card = SpvSession.get();
                f.openedCard = !card.isOpen();
                if (f.openedCard && !card.openForSync(true)) return fail(f, "Sesiunea cu cardul nu s-a deschis: " + card.closedReason());
                card.hold(true);
                f.http = card.client();
                if (f.http == null) return fail(f, "Sesiunea cu cardul s-a inchis.");
                return locate(f, s, get(f, s, URI.create(CERTIFICATE_ENTRY)));
            }
            f.file = signed != null ? signed : pdf;
            if (f.file == null) return fail(f, "Formularul nu are inca un PDF validat.");
            Properties login = login();
            if (login == null) {
                return fail(f, "Lipseste fisierul cu utilizatorul si parola de SPV: " + loginFile() + " (doua randuri: user=... si password=...).");
            }
            f.http = HttpClient.newBuilder().cookieHandler(new CookieManager()).followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();
            Page first = get(f, s, URI.create(PORTAL_ENTRY));
            Form sign = formWith(first, "password");
            if (sign == null || sign.typed().isEmpty()) return fail(f, "Pagina de autentificare a ANAF nu arata cum ma asteptam.");
            Map<String, String> values = new LinkedHashMap<>();
            values.put(sign.typed().get(0).name(), login.getProperty("user").trim());
            values.put(sign.first("password").name(), login.getProperty("password"));
            Page after = post(f, s, sign, values, null);
            if (formWith(after, "password") != null) return fail(f, "ANAF nu a acceptat utilizatorul si parola din " + loginFile().getName() + ". Nu incerc a doua oara: contul se poate bloca.");
            Form code = uploadForm(after) == null ? codeForm(after) : null;
            if (code != null) {
                f.pending = code;
                f.stage = "code";
                f.message = "ANAF a trimis un cod pe e-mail. Lipiti-l aici; este valabil cateva minute.";
                return state(f.session);
            }
            return locate(f, s, after);
        } catch (Exception e) {
            return fail(f, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** The code from ANAF's e-mail, pasted by the person. */
    static JsonObject code(String id, String code) throws Exception {
        Flow f = FLOWS.get(id);
        if (f == null || !f.stage.equals("code")) throw new IllegalArgumentException("Nu se asteapta niciun cod pentru aceasta sesiune");
        FormSessions.Session s = FormSessions.need(id);
        code = code == null ? "" : code.trim();
        if (!code.matches("[A-Za-z0-9]{3,20}")) {
            f.message = "Codul are doar litere si cifre.";
            return state(id);
        }
        try {
            Page after = post(f, s, f.pending, Map.of(f.pending.typed().get(0).name(), code), null);
            Form again = uploadForm(after) == null ? codeForm(after) : null;
            if (again != null) {
                f.pending = again;
                f.message = "ANAF nu a acceptat codul. Lipiti codul din cel mai nou e-mail.";
                return state(id);
            }
            f.pending = null;
            return locate(f, s, after);
        } catch (Exception e) {
            return fail(f, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** The person saw where the PDF goes and said yes: it is posted now, and the answer kept as the proof. */
    static JsonObject confirm(String id) throws Exception {
        Flow f = FLOWS.get(id);
        if (f == null || !f.stage.equals("ready")) throw new IllegalArgumentException("Sesiunea nu este pregatita de trimitere");
        FormSessions.Session s = FormSessions.need(id);
        f.stage = "sending";
        Page answer;
        try {
            answer = post(f, s, f.upload, Map.of(), f.file);
        } catch (Exception e) {
            // the request left, or did not: nobody can tell from here
            s.data().put("send_outcome", "unknown");
            s.data().put("send_error", e.getClass().getSimpleName() + ": " + e.getMessage());
            Archive.store().saveSession(s.with(s.status()));
            return fail(f, "Nu stiu daca ANAF a primit formularul (" + e.getMessage() + "). Verificati in SPV inainte de a trimite din nou.");
        }
        Path proof = FormSessions.folder(s).resolve("dovada-incarcare.html");
        Files.write(proof, answer.body());
        s.data().put("proof", s.name() + "/dovada-incarcare.html");
        s.data().put("sent_by", f.method);
        s.data().put("sent_at", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        String index = index(answer.html());
        boolean ok = answer.status() < 400 && index != null;
        if (index != null) s.data().put("upload_index", index);
        s.data().put("send_outcome", ok ? "sent" : "unknown");
        Archive.store().saveSession(s.with(ok ? FormSessions.SENT : s.status()));
        finish(f);
        f.stage = ok ? "sent" : "failed";
        f.message = ok ? "Trimis. Index de incarcare: " + index + ". Raspunsul ANAF este pastrat ca dovada."
                : "ANAF a raspuns (" + answer.status() + "), dar nu am gasit un index de incarcare in raspuns. Raspunsul este pastrat in folderul sesiunii (dovada-incarcare.html): verificati-l, si in SPV, inainte de a trimite din nou.";
        return state(id);
    }

    static JsonObject cancel(String id) {
        Flow f = FLOWS.remove(id);
        if (f != null) finish(f);
        return state(id);
    }

    private static JsonObject fail(Flow f, String message) {
        finish(f);
        f.stage = "failed";
        f.message = message;
        return state(f.session);
    }

    private static void finish(Flow f) {
        if (f.method.equals("certificate") && f.http != null) {
            SpvSession card = SpvSession.get();
            card.hold(false);
            if (f.openedCard) card.close("call_done");
        }
        f.http = null;
        f.pending = null;
    }

    // ------------------------------------------------------------------ finding the upload page

    /** From a page inside the portal to the form that takes a file: this page, else the pages its "depunere" links lead to. */
    private static JsonObject locate(Flow f, FormSessions.Session s, Page page) throws Exception {
        page = refreshed(f, s, page);
        Form up = uploadForm(page);
        if (up == null) {
            int tried = 0;
            for (URI link : links(page, Pattern.compile("depun", Pattern.CASE_INSENSITIVE))) {
                if (tried++ == 6) break;
                Page next = refreshed(f, s, get(f, s, link));
                if ((up = uploadForm(next)) != null) break;
            }
        }
        if (up == null) {
            return fail(f, "Am intrat, dar nu am gasit pagina de depunere. Nimic nu a fost trimis. Paginile vazute sunt in " + FormSessions.folder(s).resolve("trimitere") + ".");
        }
        f.upload = up;
        f.stage = "ready";
        f.message = "Pagina de depunere a fost gasita. Nimic nu a fost trimis inca.";
        return state(f.session);
    }

    /** A page that only sends the browser on (meta refresh) is followed, a few times at most. */
    private static Page refreshed(Flow f, FormSessions.Session s, Page page) throws Exception {
        for (int i = 0; i < 3; i++) {
            Matcher m = Pattern.compile("<meta[^>]*http-equiv\\s*=\\s*[\"']?refresh[\"']?[^>]*content\\s*=\\s*[\"'][^\"']*?url\\s*=\\s*([^\"'>]+)", Pattern.CASE_INSENSITIVE).matcher(page.html());
            if (!m.find()) break;
            URI next = page.uri().resolve(m.group(1).trim());
            if (!anaf(next)) break;
            page = get(f, s, next);
        }
        return page;
    }

    private static boolean anaf(URI u) {
        String h = u.getHost();
        return "https".equals(u.getScheme()) && h != null && (h.equals("anaf.ro") || h.endsWith(".anaf.ro"));
    }

    // ------------------------------------------------------------------ pages and forms

    private static Page get(Flow f, FormSessions.Session s, URI uri) throws Exception {
        if (!anaf(uri)) throw new IOException("Adresa nu este a ANAF: " + uri.getHost());
        HttpResponse<byte[]> r = f.http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).header("User-Agent", AGENT).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        return keep(f, s, r);
    }

    private static final String AGENT = "Mozilla/5.0 (easyforme.app)";

    /** Posts the form with these values over its own; "file" goes into its file field. */
    private static Page post(Flow f, FormSessions.Session s, Form form, Map<String, String> values, Path file) throws Exception {
        if (!anaf(form.action())) throw new IOException("Formularul trimite in afara ANAF: " + form.action().getHost());
        Map<String, String> all = new LinkedHashMap<>();
        boolean submitted = false;
        for (Field x : form.fields()) {
            if (x.name().isEmpty() || x.type().equals("file") || x.type().equals("button") || x.type().equals("reset") || x.type().equals("image")) continue;
            if (x.type().equals("submit")) {
                if (submitted) continue;   // one button is pressed, the first
                submitted = true;
            }
            all.put(x.name(), x.value());
        }
        all.putAll(values);
        HttpRequest.Builder b = HttpRequest.newBuilder(form.action()).timeout(Duration.ofSeconds(file == null ? 60 : 180)).header("User-Agent", AGENT);
        if (file == null) {
            StringBuilder body = new StringBuilder();
            for (var e : all.entrySet()) {
                if (body.length() > 0) body.append('&');
                body.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
            }
            b.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        } else {
            String boundary = "----easyforme" + Long.toHexString(System.nanoTime());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (var e : all.entrySet()) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n" + e.getValue() + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + form.first("file").name() + "\"; filename=\"" + file.getFileName()
                    + "\"\r\nContent-Type: application/pdf\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(Files.readAllBytes(file));
            out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            b.header("Content-Type", "multipart/form-data; boundary=" + boundary).POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
        }
        return keep(f, s, f.http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray()));
    }

    /** The page as text, and a copy of it in the session's folder (trimitere/pas-N.html). */
    private static Page keep(Flow f, FormSessions.Session s, HttpResponse<byte[]> r) throws IOException {
        Charset cs = StandardCharsets.UTF_8;
        Matcher m = Pattern.compile("charset=([\\w-]+)", Pattern.CASE_INSENSITIVE).matcher(r.headers().firstValue("Content-Type").orElse(""));
        if (m.find()) {
            try {
                cs = Charset.forName(m.group(1));
            } catch (Exception unknown) {
                // UTF-8
            }
        }
        Path dir = FormSessions.folder(s).resolve("trimitere");
        Files.createDirectories(dir);
        Files.write(dir.resolve("pas-" + (++f.step) + ".html"), r.body());
        return new Page(r.uri(), r.statusCode(), r.body(), new String(r.body(), cs));
    }

    private static final Pattern FORM = Pattern.compile("<form\\b([^>]*)>(.*?)</form>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CONTROL = Pattern.compile("<(input|select|textarea|button)\\b([^>]*)>(?:(.*?)</\\1>)?", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern ATTR = Pattern.compile("([\\w:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final Pattern OPTION = Pattern.compile("<option\\b([^>]*)>([^<]*)", Pattern.CASE_INSENSITIVE);

    static List<Form> forms(Page page) {
        List<Form> forms = new ArrayList<>();
        Matcher m = FORM.matcher(page.html());
        while (m.find()) {
            Map<String, String> a = attrs(m.group(1));
            List<Field> fields = new ArrayList<>();
            Matcher c = CONTROL.matcher(m.group(2));
            while (c.find()) {
                String tag = c.group(1).toLowerCase(Locale.ROOT);
                Map<String, String> ca = attrs(c.group(2));
                String type = tag.equals("input") || tag.equals("button") ? ca.getOrDefault("type", tag.equals("button") ? "submit" : "text").toLowerCase(Locale.ROOT) : tag;
                String value = ca.getOrDefault("value", "");
                List<String> options = new ArrayList<>();
                if (tag.equals("select") && c.group(3) != null) {
                    Matcher o = OPTION.matcher(c.group(3));
                    String chosen = null, firstOption = null;
                    while (o.find()) {
                        Map<String, String> oa = attrs(o.group(1));
                        String v = oa.getOrDefault("value", o.group(2).trim());
                        options.add(v + (o.group(2).isBlank() ? "" : " = " + o.group(2).trim()));
                        if (firstOption == null) firstOption = v;
                        if (o.group(1).toLowerCase(Locale.ROOT).contains("selected")) chosen = v;
                    }
                    value = chosen != null ? chosen : firstOption != null ? firstOption : "";
                } else if (tag.equals("textarea") && c.group(3) != null) {
                    value = unescape(c.group(3));
                }
                if ((type.equals("checkbox") || type.equals("radio")) && !c.group(2).toLowerCase(Locale.ROOT).contains("checked")) continue;
                fields.add(new Field(tag, type, ca.getOrDefault("name", ""), unescape(value), options));
            }
            String action = unescape(a.getOrDefault("action", ""));
            URI target;
            try {
                target = action.isBlank() ? page.uri() : page.uri().resolve(action.trim());
            } catch (IllegalArgumentException e) {
                continue;
            }
            forms.add(new Form(target, "post".equalsIgnoreCase(a.getOrDefault("method", "get")), a.getOrDefault("enctype", "").toLowerCase(Locale.ROOT).contains("multipart"), fields));
        }
        return forms;
    }

    private static Map<String, String> attrs(String text) {
        Map<String, String> a = new LinkedHashMap<>();
        Matcher m = ATTR.matcher(text);
        while (m.find()) a.putIfAbsent(m.group(1).toLowerCase(Locale.ROOT), m.group(2) != null ? m.group(2) : m.group(3) != null ? m.group(3) : m.group(4));
        return a;
    }

    private static String unescape(String s) {
        return s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">");
    }

    private static Form formWith(Page page, String type) {
        for (Form f : forms(page)) if (f.post() && f.first(type) != null) return f;
        return null;
    }

    /** The form that takes a file. */
    static Form uploadForm(Page page) {
        return formWith(page, "file");
    }

    /** The form that asks for one typed value and no password: the code from the e-mail. */
    static Form codeForm(Page page) {
        for (Form f : forms(page)) if (f.post() && f.first("password") == null && f.first("file") == null && f.typed().size() == 1) return f;
        return null;
    }

    /** The page's links whose text or address matches, on ANAF's sites only, each once. */
    static List<URI> links(Page page, Pattern wanted) {
        List<URI> found = new ArrayList<>();
        Matcher m = Pattern.compile("<a\\b([^>]*)>(.*?)</a>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(page.html());
        while (m.find()) {
            String href = attrs(m.group(1)).get("href");
            if (href == null || href.startsWith("#") || href.toLowerCase(Locale.ROOT).startsWith("javascript:")) continue;
            if (!wanted.matcher(m.group(2)).find() && !wanted.matcher(href).find()) continue;
            try {
                URI u = page.uri().resolve(unescape(href.trim()));
                if (anaf(u) && !found.contains(u)) found.add(u);
            } catch (IllegalArgumentException e) {
                // not an address
            }
        }
        return found;
    }

    /** The upload index ANAF's answer names, or null. */
    static String index(String html) {
        String text = html.replaceAll("(?s)<[^>]*>", " ").replaceAll("&#?\\w+;", " ");
        Matcher m = Pattern.compile("index(?:ul)?\\D{0,80}?(\\d{5,20})", Pattern.CASE_INSENSITIVE).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    // ------------------------------------------------------------------ the user name and password

    static File loginFile() {
        String f = System.getenv("ANAF_SPV_LOGIN_FILE");
        return f != null && !f.isBlank() ? new File(f) : new File(ro.incremental.anaf.common.AppDirs.dir(), "spv-login");
    }

    /** user and password from the file, or null when it is missing or incomplete. Never logged. */
    private static Properties login() {
        File f = loginFile();
        if (!f.isFile()) return null;
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
            p.load(in);
        } catch (IOException e) {
            return null;
        }
        return p.getProperty("user", "").isBlank() || p.getProperty("password", "").isEmpty() ? null : p;
    }
}
