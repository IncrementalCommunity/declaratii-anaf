/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Commercial edition backend that lazily loads ANAF's runtime validator and PDF JARs on top of
 * the clean-room {@code :itext-facade} and {@code :memio} modules, without bundling ANAF code.
 */
final class ValidatorBackend {

    record RunOutcome(Result result, String validatorVersion, String pdfVersion, boolean failed) {
    }

    private static final String VERSIUNI_PATH = "static/10/Anaf/update5/versiuni.xml";
    private static final List<String> FALLBACK_SHARED_JARS = List.of(
            "static/10/Anaf/update5/ss8/DecValidation.jar",
            "static/10/Anaf/update5/ss8/DecPdf.jar",
            "static/10/Anaf/update5/ss8/Validator.jar");

    private static volatile ClassLoader sharedLoader;

    private ValidatorBackend() {
    }

    static boolean available() {
        return true;
    }

    static boolean sharedJarsPatched() {
        return true;
    }

    static ClassLoader sharedClassLoader(FormRegistry registry) {
        ClassLoader existing = sharedLoader;
        if (existing != null) return existing;
        synchronized (ValidatorBackend.class) {
            if (sharedLoader != null) return sharedLoader;
            sharedLoader = buildSharedClassLoader(registry);
            return sharedLoader;
        }
    }

    private static ClassLoader buildSharedClassLoader(FormRegistry registry) {
        List<String> paths = resolveSharedJarPaths(registry);
        List<File> jars = new ArrayList<>(paths.size());
        List<URL> urls = new ArrayList<>(paths.size());
        for (String path : paths) {
            File jar = registry.file(path);
            if (jar == null || !jar.isFile()) {
                throw new IllegalStateException("Nu pot incarca libraria ANAF: " + path);
            }
            jars.add(jar);
            try {
                urls.add(jar.toURI().toURL());
            } catch (MalformedURLException e) {
                throw new IllegalStateException(e);
            }
        }
        return new SharedAnafClassLoader(urls.toArray(new URL[0]), jars, FormRegistry.class.getClassLoader());
    }

    private static List<String> resolveSharedJarPaths(FormRegistry registry) {
        File manifest = registry.file(VERSIUNI_PATH);
        if (manifest == null || !manifest.isFile()) return FALLBACK_SHARED_JARS;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = factory.newDocumentBuilder().parse(manifest);
            NodeList sJars = doc.getElementsByTagName("sJars");
            if (sJars.getLength() == 0) return FALLBACK_SHARED_JARS;
            List<String> out = new ArrayList<>();
            Element el = (Element) sJars.item(0);
            NodeList jarUrls = el.getElementsByTagName("jarURL");
            for (int i = 0; i < jarUrls.getLength(); i++) {
                String raw = jarUrls.item(i).getTextContent().trim().replace(" ", "%20").replace('\\', '/');
                URI uri = URI.create(raw);
                if ("static.anaf.ro".equalsIgnoreCase(uri.getHost())) {
                    String path = uri.getPath().replaceFirst("^/+", "");
                    if (!path.isEmpty() && !path.contains("..")) {
                        out.add(path);
                    }
                }
            }
            return out.isEmpty() ? FALLBACK_SHARED_JARS : out;
        } catch (Exception e) {
            return FALLBACK_SHARED_JARS;
        }
    }

    /** Loads ANAF's shared validator/PDF classes, rewriting file I/O in memory via MemBridge. */
    private static final class SharedAnafClassLoader extends URLClassLoader {
        private final Map<String, byte[]> rewritten = new HashMap<>();

        SharedAnafClassLoader(URL[] urls, List<File> jars, ClassLoader parent) {
            super(urls, parent);
            if (!FormRegistry.IN_MEMORY) return;
            for (File jar : jars) {
                try (ZipFile z = new ZipFile(jar)) {
                    for (ZipEntry e : Collections.list(z.entries())) {
                        if (!e.getName().endsWith(".class")) continue;
                        byte[] bytes;
                        try (InputStream in = z.getInputStream(e)) {
                            bytes = in.readAllBytes();
                        }
                        MemBridge.RewriteOutcome o = MemBridge.rewrite(bytes);
                        if (o.changed()) {
                            String name = e.getName().substring(0, e.getName().length() - 6).replace('/', '.');
                            rewritten.putIfAbsent(name, o.bytes());
                        }
                    }
                } catch (IOException ex) {
                    throw new IllegalStateException("Eroare la rescrierea librariei " + jar.getName(), ex);
                }
            }
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] b = rewritten.get(name);
            if (b != null) return defineClass(name, b, 0, b.length);
            return super.findClass(name);
        }
    }

    static Result runCurrent(String xml, String declName, boolean createPdf) {
        FormRegistry registry = FormRegistry.get();
        FormRegistry.Version v = registry.find(declName, "latest");
        if (v == null) return new Result("Tip declaratie necunoscut \"" + declName + "\"", Result.TIP_DECLARATIE_NECUNOSCUT);
        try {
            FormRegistry.Loaded loaded = registry.load(v);
            return run(loaded, xml, declName.toLowerCase(Locale.ROOT), createPdf, null, null).result();
        } catch (RuntimeException e) {
            return new Result(e.toString(), Result.UNKNOWN_ERROR);
        }
    }

    static RunOutcome run(FormRegistry.Loaded loaded, String xml, String declName, boolean wantPdf,
                          String zipPath, Long optionMask) {
        try {
            Object validator = newValidator(loaded);
            Object creator = wantPdf ? newPdfCreator(loaded) : null;
            String validatorVersion = null, pdfVersion = null;
            try { validatorVersion = (String) invoke(validator, "getLastVersion"); } catch (Throwable ignored) { }
            try { if (creator != null) pdfVersion = (String) invoke(creator, "getLastVersion"); } catch (Throwable ignored) { }
            if (optionMask != null) {
                invoke(validator, "useOptions", new Class<?>[]{long.class}, optionMask.longValue());
            }
            Result result = fromXml(xml, declName, validator, creator, zipPath, loaded.inMemory());
            boolean failed = result.resultCode == Result.UNKNOWN_ERROR && !result.hasPdf();
            return new RunOutcome(result, validatorVersion, pdfVersion, failed);
        } catch (Throwable e) {
            Throwable cause = unwrap(e);
            return new RunOutcome(new Result(cause.getClass().getSimpleName() + ": " + cause.getMessage(),
                    Result.UNKNOWN_ERROR), null, null, true);
        }
    }

    static Response options(FormRegistry.Version v) {
        JsonObject out = new JsonObject();
        out.put("form", v.form);
        out.put("version", v.id);
        JsonArray list = new JsonArray();
        try {
            FormRegistry.Loaded loaded = FormRegistry.get().load(v);
            Object validator = newValidator(loaded);
            Object rawOpts = invoke(validator, "getOptions");
            if (rawOpts instanceof Object[] opts) {
                for (Object o : opts) {
                    if (o == null) continue;
                    JsonObject j = new JsonObject();
                    Field fVal = o.getClass().getField("_options");
                    Field fName = o.getClass().getField("_name");
                    Field fComments = o.getClass().getField("_comments");
                    j.put("value", ((Number) fVal.get(o)).longValue());
                    j.put("name", (String) fName.get(o));
                    String comments = (String) fComments.get(o);
                    if (comments != null) j.put("comments", comments);
                    list.put(j);
                }
            }
            Object creator = newPdfCreator(loaded);
            if (creator != null) {
                int zip = ((Number) invoke(creator, "getZipOption")).intValue();
                out.put("zip", zip < 0 ? "not-allowed" : zip == 0 ? "optional" : "required");
            }
        } catch (Throwable e) {
            Throwable cause = unwrap(e);
            return FormsWebService.error(500, cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
        out.put("options", list);
        return FormsWebService.json(200, out);
    }

    static int zipOption(FormRegistry.Version v) {
        try {
            Object creator = newPdfCreator(FormRegistry.get().load(v));
            return creator == null ? -1 : ((Number) invoke(creator, "getZipOption")).intValue();
        } catch (Throwable e) {
            return 0;
        }
    }

    private static Object newValidator(FormRegistry.Loaded loaded) throws ReflectiveOperationException {
        String pkg = loaded.version.form.toLowerCase(Locale.ROOT) + "validator";
        return Class.forName(pkg + ".Validator", true, loaded.loader()).getDeclaredConstructor().newInstance();
    }

    private static Object newPdfCreator(FormRegistry.Loaded loaded) throws ReflectiveOperationException {
        if (loaded.version.pdfJar == null) return null;
        String pkg = loaded.version.form.toLowerCase(Locale.ROOT);
        return Class.forName(pkg + ".PdfCreator", true, loaded.loader()).getDeclaredConstructor().newInstance();
    }

    private static Result fromXml(String xml, String declName, Object validator, Object pdfCreation,
                                  String zipFile, boolean inMemory) {
        String folder = null;
        try {
            byte[] xmlBytes = xml.getBytes(StandardCharsets.UTF_8);
            String zip = zipFile == null ? "" : zipFile;
            if (inMemory) {
                folder = MemBridge.newRoot();
                MemBridge.put(folder + declName + ".xml", xmlBytes);
                if (zipFile != null) {
                    zip = folder + new File(zipFile).getName();
                    MemBridge.put(zip, Files.readAllBytes(Path.of(zipFile)));
                }
            } else {
                folder = Result.newFolder().getAbsolutePath() + File.separator;
                Files.write(Path.of(folder + declName + ".xml"), xmlBytes);
            }
            return runWithLock(validator, pdfCreation, folder + declName + ".xml", declName, zip, folder, inMemory);
        } catch (Throwable e) {
            e.printStackTrace();
            return new Result(String.valueOf(e.getMessage()), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    private static Result runWithLock(Object validator, Object pdfCreation, String xmlPath, String declName,
                                      String zip, String folder, boolean inMemory) {
        try {
            return Result.withAnafLock(() -> runLocked(validator, pdfCreation, xmlPath, declName, zip, folder, inMemory));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result("Validarea a fost intrerupta", Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        } catch (IllegalStateException e) {
            return new Result(e.getMessage(), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        } catch (Exception e) {
            return new Result(String.valueOf(e.getMessage()), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    private static Result runLocked(Object validator, Object pdfCreation, String xmlPath, String declName,
                                    String zip, String folder, boolean inMemory) {
        String errPath = xmlPath + ".err.txt";
        String pdfPath = xmlPath + ".pdf";
        try {
            String finalMessage = "";
            String newLine = System.lineSeparator();

            int returnCode = ((Number) invoke(validator, "parseDocument",
                    new Class<?>[]{String.class, String.class}, xmlPath, errPath)).intValue();

            switch (returnCode) {
                case Result.PERIOADA_RAPORTARE_ERONATA:
                    finalMessage += "Perioada raportare eronata \"" + declName + "\" " + newLine;
                    break;
                case Result.TIP_DECLARATIE_NECUNOSCUT:
                    finalMessage += "Tip declaratie necunoscut \"" + declName + "\" " + newLine;
                    break;
                case Result.FISIER_VALID:
                    finalMessage += "Validare fara erori " + newLine;
                    break;
                default:
                    String errors = readText(errPath, inMemory);
                    if (returnCode > Result.FISIER_VALID) {
                        finalMessage += "Atentionari la validare fisier " + newLine + errors;
                        break;
                    }
                    if (returnCode > Result.PERIOADA_RAPORTARE_ERONATA) {
                        finalMessage += "Erori la validare fisier " + newLine + errors;
                        break;
                    }
                    finalMessage += "Erori la validare fisier; cod eroare=" + returnCode + newLine;
                    break;
            }

            if (returnCode >= Result.FISIER_VALID && pdfCreation != null) {
                Object info = invoke(validator, "getInfo");
                String pdfError = createPdf(pdfCreation, info, pdfPath, xmlPath, zip);
                if (pdfError != null && !pdfError.isEmpty()) {
                    finalMessage += "Eroare la crearea PDF: " + pdfError + newLine;
                    return new Result(finalMessage, returnCode, declName, inMemory, null, folder);
                }
                return new Result(finalMessage, returnCode, declName, inMemory, pdfPath, folder);
            }
            return new Result(finalMessage, returnCode, declName, inMemory, null, folder);
        } catch (Throwable e) {
            Throwable cause = unwrap(e);
            cause.printStackTrace();
            return new Result(String.valueOf(cause.getMessage()), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    private static String createPdf(Object creator, Object info, String pdfPath, String xmlPath, String zip)
            throws ReflectiveOperationException {
        for (Method m : creator.getClass().getMethods()) {
            if ("createPdf".equals(m.getName()) && m.getParameterCount() == 4) {
                Class<?>[] p = m.getParameterTypes();
                if (p[1] == String.class && p[2] == String.class && p[3] == String.class) {
                    return (String) m.invoke(creator, info, pdfPath, xmlPath, zip);
                }
            }
        }
        throw new NoSuchMethodException(creator.getClass().getName() + ".createPdf(..., String, String, String)");
    }

    private static Object invoke(Object target, String name) throws ReflectiveOperationException {
        return target.getClass().getMethod(name).invoke(target);
    }

    private static Object invoke(Object target, String name, Class<?>[] paramTypes, Object... args)
            throws ReflectiveOperationException {
        return target.getClass().getMethod(name, paramTypes).invoke(target, args);
    }

    private static Throwable unwrap(Throwable t) {
        return t instanceof InvocationTargetException ite && ite.getCause() != null ? ite.getCause() : t;
    }

    private static String readText(String path, boolean inMemory) throws IOException {
        byte[] bytes = inMemory ? MemBridge.get(path) : (new File(path).isFile() ? Files.readAllBytes(Path.of(path)) : null);
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder out = new StringBuilder();
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\r?\\n", -1)) {
            out.append(line).append(System.lineSeparator());
        }
        String s = out.toString();
        return s.endsWith(System.lineSeparator() + System.lineSeparator())
                ? s.substring(0, s.length() - System.lineSeparator().length()) : s;
    }
}
