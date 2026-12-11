/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The local archive of what ANAF keeps only for a while: SPV messages and e-invoices. The files sit in a folder
 * (Folders: ANAF_ARCHIVE, the person's choice, else "arhiva" in the user's easyforme.ro folder; not a cache: nothing
 * here may be purged), and a
 * small database says which messages are already here.
 *
 * The database is behind Store, so another one can replace it. The one shipped is JDBC with plain SQL: DuckDB by
 * default (arhiva.duckdb in the archive folder), or any JDBC database whose driver is on the class path, named by
 * ANAF_DB_URL (with ANAF_DB_USER and ANAF_DB_PASSWORD). The connection is opened for each operation and closed, so
 * the DuckDB file can be read with other tools while the app runs.
 */
final class Archive {

    /** One archived message. createdAt is ANAF's data_creare as yyyy-MM-dd HH:mm, for sorting. */
    record Message(String source, String id, String cif, String tip, String detalii, String dataCreare, String createdAt,
                   String idSolicitare, String file, String contentType, String sha256, long size, String downloadedAt) {
        JsonObject json() {
            JsonObject o = new JsonObject();
            o.put("source", source);
            o.put("id", id);
            o.put("cif", cif);
            o.put("tip", tip);
            o.put("detalii", detalii);
            o.put("data_creare", createdAt != null ? createdAt : dataCreare);
            o.put("id_solicitare", idSolicitare);
            o.put("contentType", contentType);
            o.put("size", size);
            o.put("sha256", sha256);
            o.put("downloadedAt", downloadedAt);
            return o;
        }
    }

    record Page(long total, List<Message> items) {
    }

    /** What the archive needs from a database. */
    interface Store {
        boolean has(String source, String id) throws Exception;

        void add(Message m) throws Exception;

        Message get(String source, String id) throws Exception;

        /** Takes a record out, so a fuller one can replace it (a receipt noted without its PDF, whose PDF came later). */
        void remove(String source, String id) throws Exception;

        /** Newest first; null or empty filters match everything. */
        default Page list(String source, String tip, String cif, String text, int offset, int limit) throws Exception {
            return list(source, tip, cif, text, null, offset, limit);
        }

        /** The same, only what was archived at or after "since" (an ISO instant, as downloadedAt gives it). */
        Page list(String source, String tip, String cif, String text, String since, int offset, int limit) throws Exception;

        /** The distinct values of "tip" or "cif". */
        List<String> distinct(String column) throws Exception;

        /** The e-invoice that came with the e-Factura message of this id, or null. */
        Invoices.Invoice invoice(String id) throws Exception;

        void addInvoice(Invoices.Invoice invoice) throws Exception;

        /** The ministry's signature XML that came in the ZIP beside the invoice. */
        void setSignature(String id, String signatureXml) throws Exception;

        /** Adds or replaces a form session (FormSessions). */
        void saveSession(FormSessions.Session s) throws Exception;

        FormSessions.Session session(String id) throws Exception;

        /** Every form session, the one changed last first. */
        List<FormSessions.Session> sessions() throws Exception;

        /** Adds or replaces an e-invoice submission (Einvoice), keyed by the caller's documentId. */
        void saveSubmission(JsonObject submission) throws Exception;

        JsonObject submission(String documentId) throws Exception;

        /** The submissions in this status, oldest first. */
        List<JsonObject> submissions(String status) throws Exception;

        /** The ids of the archived e-Factura messages whose invoice has this number and supplier. */
        List<String> invoiceIds(String number, String supplierCif) throws Exception;
    }

    private static volatile Store store;

    private Archive() {
    }

    /** ANAF_ARCHIVE, else where the person put it, else "arhiva" in the user's easyforme.ro folder (Folders). */
    static File dir() {
        return Folders.path(Folders.Kind.ARCHIVE).toFile();
    }

    /** The archive moved: the database is opened again at its new place. */
    static void reset() {
        synchronized (Archive.class) {
            store = null;
        }
    }

    static Store store() throws Exception {
        Store s = store;
        if (s == null) {
            synchronized (Archive.class) {
                if ((s = store) == null) {
                    Files.createDirectories(dir().toPath());
                    String url = System.getenv("ANAF_DB_URL");
                    if (url == null || url.isBlank()) url = "jdbc:duckdb:" + new File(dir(), "arhiva.duckdb").getAbsolutePath();
                    store = s = new JdbcStore(url, System.getenv("ANAF_DB_USER"), System.getenv("ANAF_DB_PASSWORD"));
                }
            }
        }
        return s;
    }

    /** Writes the file under the archive folder and returns its path relative to it. */
    static String save(String source, String cif, String createdAt, String id, byte[] bytes) throws IOException {
        return save(source, cif, null, createdAt, id, bytes);
    }

    /** kind: a folder under the tax code (e-invoices: achizitii, vanzari, altele); null for none. */
    static String save(String source, String cif, String kind, String createdAt, String id, byte[] bytes) throws IOException {
        String ext = bytes.length > 4 && bytes[0] == '%' && bytes[1] == 'P' ? "pdf" : bytes.length > 2 && bytes[0] == 'P' && bytes[1] == 'K' ? "zip" : "bin";
        String rel = relative(source, cif, kind, createdAt, id) + "." + ext;
        File f = new File(dir(), rel);
        Files.createDirectories(f.getParentFile().toPath());
        File tmp = new File(f.getPath() + ".part");
        Files.write(tmp.toPath(), bytes);
        Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        return rel;
    }

    /**
     * Where a document goes, without its extension: tax code/source[/kind]/year/month/id. The tax code is on top, so
     * one company's documents are one folder, to copy or hand over as it is.
     */
    static String relative(String source, String cif, String kind, String createdAt, String id) {
        String ym = createdAt != null && createdAt.length() >= 7 ? createdAt.substring(0, 4) + "/" + createdAt.substring(5, 7) : "fara-data";
        return (cif == null || cif.isBlank() ? "fara-cif" : cif.replaceAll("[^0-9A-Za-z]", "")) + "/" + source + "/" + (kind == null ? "" : kind + "/") + ym + "/"
                + id.replaceAll("[^0-9A-Za-z_-]", "");
    }

    /**
     * Moves documents archived under an older layout to where they belong now (with an e-invoice's PDF beside its
     * ZIP) and records the new places. Returns how many moved, -1 when the database could not be used.
     */
    static synchronized int relocate() {
        int moved = 0;
        try {
            Store store = store();
            for (String source : new String[]{"spv", "efactura", "recipisa"}) {
                List<Message> all = new ArrayList<>();
                for (int offset = 0; ; offset += 200) {
                    Page page = store.list(source, null, null, null, offset, 200);
                    all.addAll(page.items());
                    if (page.items().size() < 200) break;
                }
                for (Message m : all) {
                    if (m.file() == null || m.file().isBlank()) continue;
                    String ext = m.file().substring(m.file().lastIndexOf('.'));
                    String want = relative(source, m.cif(), source.equals("efactura") ? Invoices.folder(m.tip()) : null, m.createdAt(), m.id());
                    if (m.file().equals(want + ext)) continue;
                    File from = new File(dir(), m.file()), to = new File(dir(), want + ext);
                    if (!from.isFile()) continue;
                    Files.createDirectories(to.getParentFile().toPath());
                    Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    File pdf = new File(from.getPath().replaceFirst("\\.[A-Za-z0-9]+$", "") + ".pdf");
                    if (!ext.equals(".pdf") && pdf.isFile()) Files.move(pdf.toPath(), new File(dir(), want + ".pdf").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    store.remove(m.source(), m.id());
                    store.add(new Message(m.source(), m.id(), m.cif(), m.tip(), m.detalii(), m.dataCreare(), m.createdAt(), m.idSolicitare(), want + ext,
                            m.contentType(), m.sha256(), m.size(), m.downloadedAt()));
                    moved++;
                    // folders left empty (but for Finder's own file) go
                    for (File d = from.getParentFile(); d != null && !d.equals(dir()) && d.isDirectory(); d = d.getParentFile()) {
                        String[] left = d.list();
                        if (left == null || left.length > 1 || left.length == 1 && !left[0].equals(".DS_Store")) break;
                        if (left.length == 1) new File(d, ".DS_Store").delete();
                        if (!d.delete()) break;
                    }
                }
            }
        } catch (Exception e) {
            return -1;
        }
        return moved;
    }

    /**
     * An export for handing over or backing up: a ZIP with the folders of the chosen tax codes and an arhiva.duckdb
     * holding only their records (messages, invoices with XML and signature). Unpacked as the archive folder of
     * another easyforme.ro, it is that company's archive. Returns the ZIP, a temporary file.
     */
    static synchronized File export(java.util.Collection<String> cifs) throws Exception {
        Store store = store();
        File work = Files.createTempDirectory("easyforme-export").toFile();
        // exports left by earlier runs go
        File[] old = work.getParentFile().listFiles((d, n) -> n.startsWith("easyforme-export") && !n.equals(work.getName()));
        if (old != null) for (File o : old) {
            File[] in = o.listFiles();
            if (in != null) for (File f : in) f.delete();
            o.delete();
        }
        File db = new File(work, "arhiva.duckdb");
        Store copy = new JdbcStore("jdbc:duckdb:" + db.getAbsolutePath(), null, null);
        File zip = new File(work, "easyforme.app-arhiva-" + java.time.LocalDate.now() + ".zip");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(zip)))) {
            for (String cif : new java.util.TreeSet<>(cifs)) {
                if (!cif.matches("[0-9A-Za-z-]{1,20}")) continue;
                for (int offset = 0; ; offset += 200) {
                    Page page = store.list(null, null, cif, null, offset, 200);
                    for (Message m : page.items()) {
                        copy.add(m);
                        if (m.source().equals("efactura")) {
                            Invoices.Invoice inv = store.invoice(m.id());
                            if (inv != null) copy.addInvoice(inv);
                        }
                    }
                    if (page.items().size() < 200) break;
                }
                File folder = new File(dir(), cif);
                if (!folder.isDirectory()) continue;
                java.nio.file.Path base = dir().toPath();
                try (java.util.stream.Stream<java.nio.file.Path> walk = Files.walk(folder.toPath())) {
                    for (java.nio.file.Path f : (Iterable<java.nio.file.Path>) walk.filter(Files::isRegularFile)::iterator) {
                        String name = base.relativize(f).toString().replace(File.separatorChar, '/');
                        if (name.endsWith(".DS_Store") || name.endsWith(".part")) continue;
                        out.putNextEntry(new java.util.zip.ZipEntry(name));
                        Files.copy(f, out);
                        out.closeEntry();
                    }
                }
            }
            out.putNextEntry(new java.util.zip.ZipEntry("arhiva.duckdb"));
            Files.copy(db.toPath(), out);
            out.closeEntry();
        }
        db.delete();
        zip.deleteOnExit();
        work.deleteOnExit();
        return zip;
    }

    /** The archived file, only if it is really inside the archive folder. */
    static File file(Message m) throws IOException {
        if (m.file() == null || m.file().isBlank()) return null;
        File f = new File(dir(), m.file()).getCanonicalFile();
        return f.getPath().startsWith(dir().getCanonicalPath() + File.separator) && f.isFile() ? f : null;
    }

    private static final Pattern DMY = Pattern.compile("(\\d{2})\\.(\\d{2})\\.(\\d{4})(?:\\s+(\\d{2}):(\\d{2}))?.*");
    private static final Pattern COMPACT = Pattern.compile("(\\d{4})(\\d{2})(\\d{2})(\\d{2})?(\\d{2})?.*");

    /** ANAF's dates (dd.MM.yyyy HH:mm:ss in SPV, yyyyMMddHHmm in e-Factura) as yyyy-MM-dd HH:mm. */
    static String normalDate(String s) {
        if (s == null) return null;
        Matcher m = DMY.matcher(s.trim());
        if (m.matches()) return m.group(3) + "-" + m.group(2) + "-" + m.group(1) + " " + (m.group(4) == null ? "00" : m.group(4)) + ":" + (m.group(5) == null ? "00" : m.group(5));
        m = COMPACT.matcher(s.trim());
        if (m.matches()) return m.group(1) + "-" + m.group(2) + "-" + m.group(3) + " " + (m.group(4) == null ? "00" : m.group(4)) + ":" + (m.group(5) == null ? "00" : m.group(5));
        return s.trim();
    }

    /** JDBC with SQL every common database understands. */
    static final class JdbcStore implements Store {
        private final String url, user, password;

        JdbcStore(String url, String user, String password) throws Exception {
            this.url = url;
            this.user = user;
            this.password = password;
            if (url.startsWith("jdbc:duckdb:")) Class.forName("org.duckdb.DuckDBDriver");
            try (Connection c = open(); Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS messages (source VARCHAR(20) NOT NULL, id VARCHAR(40) NOT NULL, cif VARCHAR(20), "
                        + "tip VARCHAR(200), detalii VARCHAR(4000), data_creare VARCHAR(40), created_at VARCHAR(20), id_solicitare VARCHAR(60), "
                        + "file VARCHAR(500), content_type VARCHAR(100), sha256 VARCHAR(64), size BIGINT, downloaded_at VARCHAR(40), "
                        + "PRIMARY KEY (source, id))");
                st.execute("CREATE TABLE IF NOT EXISTS invoices (id VARCHAR(40) NOT NULL PRIMARY KEY, kind VARCHAR(20), number VARCHAR(100), issue_date VARCHAR(20), "
                        + "due_date VARCHAR(20), supplier_name VARCHAR(500), supplier_cif VARCHAR(40), customer_name VARCHAR(500), customer_cif VARCHAR(40), "
                        + "currency VARCHAR(10), total VARCHAR(40), tax VARCHAR(40), xml TEXT, signature_xml TEXT)");
                st.execute("CREATE TABLE IF NOT EXISTS einvoice_submissions (document_id VARCHAR(100) NOT NULL PRIMARY KEY, status VARCHAR(20), updated_at VARCHAR(40), data TEXT)");
                st.execute("CREATE TABLE IF NOT EXISTS form_sessions (id VARCHAR(40) NOT NULL PRIMARY KEY, form VARCHAR(20), cif VARCHAR(20), name VARCHAR(200), "
                        + "status VARCHAR(20), created_at VARCHAR(40), updated_at VARCHAR(40), data TEXT)");
                try {
                    st.execute("ALTER TABLE invoices ADD COLUMN signature_xml TEXT");   // tables made before the signature was kept
                } catch (SQLException alreadyThere) {
                    // the column exists
                }
            }
        }

        @Override
        public synchronized void saveSession(FormSessions.Session s) throws SQLException {
            try (Connection c = open()) {
                try (PreparedStatement d = c.prepareStatement("DELETE FROM form_sessions WHERE id = ?")) {
                    d.setString(1, s.id());
                    d.executeUpdate();
                }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO form_sessions (id, form, cif, name, status, created_at, updated_at, data) VALUES (?,?,?,?,?,?,?,?)")) {
                    p.setString(1, s.id());
                    p.setString(2, s.form());
                    p.setString(3, s.cif());
                    p.setString(4, s.name());
                    p.setString(5, s.status());
                    p.setString(6, s.createdAt());
                    p.setString(7, s.updatedAt());
                    p.setString(8, s.data().toString());
                    p.executeUpdate();
                }
            }
        }

        @Override
        public synchronized void saveSubmission(JsonObject o) throws SQLException {
            try (Connection c = open()) {
                try (PreparedStatement d = c.prepareStatement("DELETE FROM einvoice_submissions WHERE document_id = ?")) {
                    d.setString(1, o.optString("documentId"));
                    d.executeUpdate();
                }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO einvoice_submissions (document_id, status, updated_at, data) VALUES (?,?,?,?)")) {
                    p.setString(1, o.optString("documentId"));
                    p.setString(2, o.optString("status"));
                    p.setString(3, Instant.now().toString());
                    p.setString(4, o.toString());
                    p.executeUpdate();
                }
            }
        }

        @Override
        public synchronized JsonObject submission(String documentId) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("SELECT data FROM einvoice_submissions WHERE document_id = ?")) {
                p.setString(1, documentId);
                try (ResultSet r = p.executeQuery()) {
                    return r.next() ? json(r.getString(1)) : null;
                }
            }
        }

        @Override
        public synchronized List<JsonObject> submissions(String status) throws SQLException {
            List<JsonObject> all = new ArrayList<>();
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("SELECT data FROM einvoice_submissions WHERE status = ? ORDER BY updated_at")) {
                p.setString(1, status);
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) all.add(json(r.getString(1)));
                }
            }
            return all;
        }

        @Override
        public synchronized List<String> invoiceIds(String number, String supplierCif) throws SQLException {
            List<String> ids = new ArrayList<>();
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("SELECT id, supplier_cif FROM invoices WHERE number = ?")) {
                p.setString(1, number);
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) {
                        String cif = r.getString(2) == null ? "" : r.getString(2).replaceAll("\\D", "");
                        if (cif.equals(supplierCif.replaceAll("\\D", ""))) ids.add(r.getString(1));
                    }
                }
            }
            return ids;
        }

        private static JsonObject json(String text) {
            try {
                return JsonParser.parse(text) instanceof JsonObject o ? o : new JsonObject();
            } catch (IOException e) {
                return new JsonObject();
            }
        }

        @Override
        public synchronized FormSessions.Session session(String id) throws SQLException {
            for (FormSessions.Session s : sessions()) if (s.id().equals(id)) return s;
            return null;
        }

        @Override
        public synchronized List<FormSessions.Session> sessions() throws SQLException {
            List<FormSessions.Session> all = new ArrayList<>();
            try (Connection c = open(); Statement st = c.createStatement();
                 ResultSet r = st.executeQuery("SELECT id, form, cif, name, status, created_at, updated_at, data FROM form_sessions ORDER BY updated_at DESC")) {
                while (r.next()) {
                    JsonObject data;
                    try {
                        data = JsonParser.parse(r.getString(8)) instanceof JsonObject o ? o : new JsonObject();
                    } catch (IOException e) {
                        data = new JsonObject();
                    }
                    all.add(new FormSessions.Session(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getString(7), data));
                }
            }
            return all;
        }

        private Connection open() throws SQLException {
            return user == null || user.isBlank() ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password);
        }

        @Override
        public synchronized boolean has(String source, String id) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("SELECT 1 FROM messages WHERE source = ? AND id = ?")) {
                p.setString(1, source);
                p.setString(2, id);
                try (ResultSet r = p.executeQuery()) {
                    return r.next();
                }
            }
        }

        @Override
        public synchronized void add(Message m) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("INSERT INTO messages (source, id, cif, tip, detalii, data_creare, "
                    + "created_at, id_solicitare, file, content_type, sha256, size, downloaded_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                String[] v = {m.source(), m.id(), m.cif(), m.tip(), cut(m.detalii(), 4000), m.dataCreare(), m.createdAt(), m.idSolicitare(), m.file(), m.contentType(), m.sha256()};
                for (int i = 0; i < v.length; i++) p.setString(i + 1, v[i]);
                p.setLong(12, m.size());
                p.setString(13, m.downloadedAt() != null ? m.downloadedAt() : Instant.now().toString());
                p.executeUpdate();
            }
        }

        @Override
        public synchronized void remove(String source, String id) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("DELETE FROM messages WHERE source = ? AND id = ?")) {
                p.setString(1, source);
                p.setString(2, id);
                p.executeUpdate();
            }
        }

        @Override
        public synchronized Message get(String source, String id) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement(SELECT + " WHERE source = ? AND id = ?")) {
                p.setString(1, source);
                p.setString(2, id);
                try (ResultSet r = p.executeQuery()) {
                    return r.next() ? read(r) : null;
                }
            }
        }

        @Override
        public synchronized Page list(String source, String tip, String cif, String text, String since, int offset, int limit) throws SQLException {
            StringBuilder where = new StringBuilder(" WHERE 1 = 1");
            List<String> args = new ArrayList<>();
            if (source != null && !source.isBlank()) { where.append(" AND source = ?"); args.add(source); }
            if (tip != null && !tip.isBlank()) { where.append(" AND tip = ?"); args.add(tip); }
            if (cif != null && !cif.isBlank()) { where.append(" AND cif = ?"); args.add(cif); }
            if (since != null && !since.isBlank()) { where.append(" AND downloaded_at >= ?"); args.add(since.trim()); }
            if (text != null && !text.isBlank()) {
                where.append(" AND (LOWER(detalii) LIKE ? OR id_solicitare LIKE ? OR id LIKE ?)");
                String like = "%" + text.trim().toLowerCase(Locale.ROOT) + "%";
                args.add(like);
                args.add(like);
                args.add(like);
            }
            try (Connection c = open()) {
                long total;
                try (PreparedStatement p = c.prepareStatement("SELECT COUNT(*) FROM messages" + where)) {
                    for (int i = 0; i < args.size(); i++) p.setString(i + 1, args.get(i));
                    try (ResultSet r = p.executeQuery()) {
                        r.next();
                        total = r.getLong(1);
                    }
                }
                List<Message> items = new ArrayList<>();
                try (PreparedStatement p = c.prepareStatement(SELECT + where + " ORDER BY created_at DESC, id DESC LIMIT " + Math.max(1, Math.min(limit, 200)) + " OFFSET " + Math.max(0, offset))) {
                    for (int i = 0; i < args.size(); i++) p.setString(i + 1, args.get(i));
                    try (ResultSet r = p.executeQuery()) {
                        while (r.next()) items.add(read(r));
                    }
                }
                return new Page(total, items);
            }
        }

        @Override
        public synchronized List<String> distinct(String column) throws SQLException {
            String col = column.equals("cif") ? "cif" : "tip";
            List<String> out = new ArrayList<>();
            try (Connection c = open(); Statement st = c.createStatement();
                 ResultSet r = st.executeQuery("SELECT DISTINCT " + col + " FROM messages WHERE " + col + " IS NOT NULL ORDER BY " + col)) {
                while (r.next()) out.add(r.getString(1));
            }
            return out;
        }

        @Override
        public synchronized Invoices.Invoice invoice(String id) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("SELECT id, kind, number, issue_date, due_date, supplier_name, supplier_cif, "
                    + "customer_name, customer_cif, currency, total, tax, xml, signature_xml FROM invoices WHERE id = ?")) {
                p.setString(1, id);
                try (ResultSet r = p.executeQuery()) {
                    return !r.next() ? null : new Invoices.Invoice(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6),
                            r.getString(7), r.getString(8), r.getString(9), r.getString(10), r.getString(11), r.getString(12), r.getString(13), r.getString(14));
                }
            }
        }

        @Override
        public synchronized void setSignature(String id, String signatureXml) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("UPDATE invoices SET signature_xml = ? WHERE id = ?")) {
                p.setString(1, signatureXml);
                p.setString(2, id);
                p.executeUpdate();
            }
        }

        @Override
        public synchronized void addInvoice(Invoices.Invoice v) throws SQLException {
            try (Connection c = open(); PreparedStatement p = c.prepareStatement("INSERT INTO invoices (id, kind, number, issue_date, due_date, supplier_name, "
                    + "supplier_cif, customer_name, customer_cif, currency, total, tax, xml, signature_xml) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                String[] a = {v.id(), v.kind(), cut(v.number(), 100), v.issueDate(), v.dueDate(), cut(v.supplierName(), 500), cut(v.supplierCif(), 40),
                        cut(v.customerName(), 500), cut(v.customerCif(), 40), v.currency(), v.total(), v.tax(), v.xml(), v.signature()};
                for (int i = 0; i < a.length; i++) p.setString(i + 1, a[i]);
                p.executeUpdate();
            }
        }

        private static final String SELECT = "SELECT source, id, cif, tip, detalii, data_creare, created_at, id_solicitare, file, content_type, sha256, size, downloaded_at FROM messages";

        private static Message read(ResultSet r) throws SQLException {
            return new Message(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getString(7),
                    r.getString(8), r.getString(9), r.getString(10), r.getString(11), r.getLong(12), r.getString(13));
        }

        private static String cut(String s, int n) {
            return s != null && s.length() > n ? s.substring(0, n) : s;
        }
    }
}
