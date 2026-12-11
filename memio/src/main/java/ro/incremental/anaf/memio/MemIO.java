/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import org.w3c.dom.Document;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.SAXParser;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory files for ANAF's validators and PDF creators.
 *
 * Paths under {@link #ROOT} ("/anaf-mem/...") never touch the disk: their bytes live in this process's heap and are
 * dropped by {@link #release(String)}. Every other path goes to the real file system, so rewritten code behaves as
 * before for ordinary files. ANAF's code reaches this class through the bytecode rewrite ({@link Rewriter}): its
 * java.io file streams, readers and writers become the Mem* subclasses, and File.exists/delete/length and the like,
 * SAXParser.parse(String) and DocumentBuilder.parse(File) become the static methods below.
 */
public final class MemIO {

    /** Never an existing folder: a path under it is only ever in memory. */
    public static final String ROOT = "/anaf-mem/";

    private static final Map<String, Buffer> FILES = new ConcurrentHashMap<>();
    private static final Set<String> DIRS = ConcurrentHashMap.newKeySet();

    private MemIO() {
    }

    /** A file's bytes; writes append, a new writer without append starts it over. */
    static final class Buffer extends ByteArrayOutputStream {
        synchronized byte[] bytes() {
            return toByteArray();
        }
    }

    // ---------------------------------------------------------------- service side

    /** A new private folder in memory for one request, such as /anaf-mem/3f2a.../ */
    public static String newRoot() {
        String root = ROOT + UUID.randomUUID() + "/";
        DIRS.add(strip(root));
        return root;
    }

    /** Forgets every file and folder under root. */
    public static void release(String root) {
        String r = strip(normalize(root));
        FILES.keySet().removeIf(p -> p.equals(r) || p.startsWith(r + "/"));
        DIRS.removeIf(p -> p.equals(r) || p.startsWith(r + "/"));
    }

    public static void put(String path, byte[] bytes) {
        Buffer b = new Buffer();
        b.writeBytes(bytes);
        FILES.put(normalize(path), b);
    }

    /** The bytes of an in-memory file, or null. */
    public static byte[] get(String path) {
        Buffer b = FILES.get(normalize(path));
        return b == null ? null : b.bytes();
    }

    /** How many in-memory files there are (all requests); for tests and health. */
    public static int size() {
        return FILES.size();
    }

    // ---------------------------------------------------------------- paths

    public static boolean isMem(String path) {
        return path != null && normalize(path).startsWith(ROOT);
    }

    public static boolean isMem(File f) {
        return f != null && isMem(f.getPath());
    }

    static String normalize(String path) {
        String p = path.replace('\\', '/');
        if (!p.startsWith("/anaf-mem")) return p;
        String n = Path.of(p).normalize().toString().replace('\\', '/');
        return n.equals("/anaf-mem") ? ROOT : n;
    }

    private static String strip(String p) {
        return p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
    }

    // ---------------------------------------------------------------- streams

    static OutputStream openOut(String path, boolean append) throws FileNotFoundException {
        String p = normalize(path);
        Buffer b = append ? FILES.computeIfAbsent(p, k -> new Buffer()) : new Buffer();
        if (!append) FILES.put(p, b);
        return new OutputStream() {
            @Override
            public void write(int x) {
                synchronized (b) {
                    b.write(x);
                }
            }

            @Override
            public void write(byte[] buf, int off, int len) {
                synchronized (b) {
                    b.write(buf, off, len);
                }
            }
        };
    }

    static InputStream openIn(String path) throws FileNotFoundException {
        Buffer b = FILES.get(normalize(path));
        if (b == null) throw new FileNotFoundException(path + " (No such file or directory)");
        return new ByteArrayInputStream(b.bytes());
    }

    // ---------------------------------------------------------------- java.io.File, rewritten calls

    public static boolean file_exists(File f) {
        if (!isMem(f)) return f.exists();
        String p = normalize(f.getPath());
        return FILES.containsKey(p) || isMemDir(p);
    }

    public static boolean file_isFile(File f) {
        return isMem(f) ? FILES.containsKey(normalize(f.getPath())) : f.isFile();
    }

    public static boolean file_isDirectory(File f) {
        return isMem(f) ? isMemDir(normalize(f.getPath())) : f.isDirectory();
    }

    private static boolean isMemDir(String p) {
        String d = strip(p);
        if (d.equals(strip(ROOT)) || DIRS.contains(d)) return true;
        for (String k : FILES.keySet()) if (k.startsWith(d + "/")) return true;
        return false;
    }

    public static long file_length(File f) {
        if (!isMem(f)) return f.length();
        Buffer b = FILES.get(normalize(f.getPath()));
        return b == null ? 0L : b.size();
    }

    public static boolean file_delete(File f) {
        if (!isMem(f)) return f.delete();
        String p = normalize(f.getPath());
        return FILES.remove(p) != null || DIRS.remove(strip(p));
    }

    public static void file_deleteOnExit(File f) {
        if (!isMem(f)) f.deleteOnExit();
        // in memory: released with the request
    }

    public static boolean file_mkdir(File f) {
        return isMem(f) ? DIRS.add(strip(normalize(f.getPath()))) : f.mkdir();
    }

    public static boolean file_mkdirs(File f) {
        return isMem(f) ? DIRS.add(strip(normalize(f.getPath()))) | true : f.mkdirs();
    }

    public static boolean file_createNewFile(File f) throws IOException {
        if (!isMem(f)) return f.createNewFile();
        return FILES.putIfAbsent(normalize(f.getPath()), new Buffer()) == null;
    }

    public static boolean file_renameTo(File f, File to) {
        if (!isMem(f) && !isMem(to)) return f.renameTo(to);
        if (isMem(f) != isMem(to)) return false;
        Buffer b = FILES.remove(normalize(f.getPath()));
        if (b == null) return false;
        FILES.put(normalize(to.getPath()), b);
        return true;
    }

    public static String[] file_list(File f) {
        if (!isMem(f)) return f.list();
        return children(f).stream().map(File::getName).toArray(String[]::new);
    }

    public static String[] file_list(File f, FilenameFilter filter) {
        if (!isMem(f)) return f.list(filter);
        return children(f).stream().map(File::getName).filter(n -> filter == null || filter.accept(f, n)).toArray(String[]::new);
    }

    public static File[] file_listFiles(File f) {
        if (!isMem(f)) return f.listFiles();
        return children(f).toArray(File[]::new);
    }

    public static File[] file_listFiles(File f, FilenameFilter filter) {
        if (!isMem(f)) return f.listFiles(filter);
        return children(f).stream().filter(c -> filter == null || filter.accept(f, c.getName())).toArray(File[]::new);
    }

    public static File[] file_listFiles(File f, FileFilter filter) {
        if (!isMem(f)) return f.listFiles(filter);
        return children(f).stream().filter(c -> filter == null || filter.accept(c)).toArray(File[]::new);
    }

    private static List<File> children(File dir) {
        String d = strip(normalize(dir.getPath())) + "/";
        Set<String> names = new TreeSet<>();
        for (String k : FILES.keySet()) if (k.startsWith(d)) names.add(k.substring(d.length()).split("/")[0]);
        for (String k : DIRS) if (k.startsWith(d)) names.add(k.substring(d.length()).split("/")[0]);
        List<File> out = new ArrayList<>();
        for (String n : names) out.add(new File(d + n));
        return out;
    }

    // ---------------------------------------------------------------- XML parsers, rewritten calls

    public static void saxParse(SAXParser parser, String uri, DefaultHandler handler) throws SAXException, IOException {
        String path = uri != null && uri.startsWith("file:") ? new File(java.net.URI.create(uri)).getPath() : uri;
        if (!isMem(path)) {
            parser.parse(uri, handler);
            return;
        }
        InputSource source = new InputSource(openIn(path));
        source.setSystemId(new File(path).toURI().toString());
        parser.parse(source, handler);
    }

    public static void saxParse(SAXParser parser, File f, DefaultHandler handler) throws SAXException, IOException {
        if (!isMem(f)) {
            parser.parse(f, handler);
            return;
        }
        saxParse(parser, f.getPath(), handler);
    }

    public static Document domParse(DocumentBuilder builder, File f) throws SAXException, IOException {
        if (!isMem(f)) return builder.parse(f);
        InputSource source = new InputSource(openIn(f.getPath()));
        source.setSystemId(f.toURI().toString());
        return builder.parse(source);
    }

    public static Document domParse(DocumentBuilder builder, String uri) throws SAXException, IOException {
        String path = uri != null && uri.startsWith("file:") ? new File(java.net.URI.create(uri)).getPath() : uri;
        if (!isMem(path)) return builder.parse(uri);
        return domParse(builder, new File(path));
    }
}
