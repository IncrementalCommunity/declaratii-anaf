/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.common.PDNameTreeNode;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.ExternalSigningSupport;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDXFAResource;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import ro.incremental.anaf.common.Pkcs11Drivers;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Commercial edition native PDFBox + BouncyCastle (MIT) implementation for PAdES PDF signing
 * and PDF structure, attachment, signature, and XML validation checks.
 */
final class SignBackend {

    private static final Object CARD = new Object();
    private static final BouncyCastleProvider BC = new BouncyCastleProvider();

    private record CertEntry(String alias, X509Certificate cert, Certificate[] chain, PrivateKey key) {
    }

    private record TokenConfig(String algorithm, String library, String slot, String slotListIndex, File baseDir) {
    }

    private SignBackend() {
    }

    static boolean available() {
        return true;
    }

    static Response sign(String pdf, String signed, String pin, String token, String certificate, JsonObject out) {
        if (pin == null || pin.isEmpty()) {
            return signError(out, 400, "Lipseste PIN-ul");
        }
        TokenConfig cfg;
        try {
            cfg = parseConfig(token);
        } catch (IOException e) {
            return signError(out, 422, "Eroare semnare PDF: " + e.getMessage());
        }

        synchronized (CARD) {
            Provider tempProvider = null;
            try {
                KeyStore ks;
                Provider signingProvider = null;
                switch (cfg.algorithm) {
                    case "p12" -> {
                        if (cfg.library == null || cfg.library.isEmpty()) {
                            return signError(out, 422, "Eroare semnare PDF: lipseste library= pentru p12");
                        }
                        File p12 = new File(cfg.library);
                        if (!p12.isAbsolute() && cfg.baseDir != null) {
                            p12 = new File(cfg.baseDir, cfg.library);
                        }
                        if (!p12.isFile()) {
                            return signError(out, 422, "Eroare semnare PDF: nu gasesc fisierul p12: " + p12);
                        }
                        ks = KeyStore.getInstance("PKCS12");
                        try (InputStream in = Files.newInputStream(p12.toPath())) {
                            ks.load(in, pin.toCharArray());
                        }
                    }
                    case "mscapi" -> {
                        ks = KeyStore.getInstance("Windows-MY", "SunMSCAPI");
                        ks.load(null, null);
                        signingProvider = ks.getProvider();
                    }
                    default -> {
                        tempProvider = openPkcs11Provider(cfg);
                        if (tempProvider == null) {
                            return signError(out, 422, "Eroare semnare PDF: niciun driver PKCS#11 disponibil");
                        }
                        Security.addProvider(tempProvider);
                        ks = KeyStore.getInstance("PKCS11", tempProvider);
                        ks.load(null, pin.toCharArray());
                        signingProvider = tempProvider;
                    }
                }

                List<CertEntry> all = collectEntries(ks, pin.toCharArray());
                if (all.isEmpty()) {
                    return signError(out, 422, "Eroare semnare PDF: niciun certificat cu cheie privata gasit");
                }

                CertEntry chosen = selectCert(all, certificate, out);
                if (chosen == null) {
                    return FormsWebService.json(409, out);
                }

                byte[] pdfBytes = readBytes(pdf);
                byte[] signedBytes = signPdfBytes(pdfBytes, chosen, signingProvider);
                writeBytes(signed, signedBytes);
                return null;
            } catch (Throwable e) {
                return signError(out, 422, "Eroare semnare PDF: " + messageOf(e));
            } finally {
                if (tempProvider != null) {
                    Security.removeProvider(tempProvider.getName());
                }
            }
        }
    }

    static Response check(String form, InputStream file) {
        if (file == null) return FormsWebService.error(400, "Lipseste fisierul PDF");
        try {
            byte[] pdfBytes = file.readAllBytes();
            if (pdfBytes.length == 0) return FormsWebService.error(400, "Fisierul PDF este gol");

            Map<String, String> fields = new LinkedHashMap<>();
            String xmlContent = null;
            String universal = null;
            String sigStatus;
            String sigMessage;

            try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
                readFields(doc, fields);
                universal = normalizeUniversalCode(firstNonBlank(fields.get("universalCode")));
                xmlContent = extractEmbeddedXml(doc);

                SignatureOutcome sig = verifySignatures(doc, pdfBytes);
                sigStatus = sig.status;
                sigMessage = sig.message;
            }

            boolean hasStructure = !FormsWebService.blank(universal) || !FormsWebService.blank(fields.get("cif"));
            String structure = hasStructure && xmlContent != null ? "ok" : "eroare";
            String decl = FormsWebService.blank(form) ? universal : form.trim();

            JsonObject out = new JsonObject();
            out.put("universalCode", universal == null ? "" : universal);
            out.put("structure", structure);
            out.put("an", nullToEmpty(fields.get("an_r")));
            out.put("luna", nullToEmpty(fields.get("luna_r")));
            out.put("cif", nullToEmpty(fields.get("cif")));
            out.put("totalPlata", nullToEmpty(fields.get("totalPlata_A")));
            out.put("signature", sigStatus);
            if (sigMessage != null && !sigMessage.isEmpty()) out.put("signatureMessage", sigMessage);

            if (FormsWebService.blank(decl)) {
                out.put("resultCode", Result.UNKNOWN_ERROR);
                out.put("message", "PDF-ul nu spune ce declaratie este (universalCode lipsa); trimiteti parametrul form");
                return FormsWebService.json(422, out);
            }
            out.put("form", decl.toUpperCase(Locale.ROOT));

            if (xmlContent == null) {
                out.put("resultCode", Result.UNKNOWN_ERROR);
                out.put("message", "PDF-ul nu contine fisier XML atasat");
                return FormsWebService.json(200, out);
            }

            Result vr = ValidatorBackend.runCurrent(xmlContent, decl, false);
            try {
                out.put("resultCode", vr.resultCode);
                out.put("message", vr.message);
            } finally {
                vr.cleanup();
            }
            return FormsWebService.json(200, out);
        } catch (Throwable e) {
            return FormsWebService.error(500, e.getClass().getSimpleName() + ": " + messageOf(e));
        }
    }

    private static TokenConfig parseConfig(String token) throws IOException {
        if (SignWebService.AUTO.equalsIgnoreCase(String.valueOf(token).trim())) {
            return new TokenConfig("sunpkcs11", "autodetect", null, null, SignWebService.configDir());
        }
        File direct = new File(token);
        File dir = SignWebService.configDir();
        File cfg = direct.isFile() ? direct : new File(dir, token + ".cfg");
        if (!cfg.isFile()) {
            throw new IOException("Configurare card inexistenta: " + token);
        }
        String algorithm = "sunpkcs11";
        String library = null;
        String slot = null;
        String slotListIndex = null;
        for (String raw : Files.readAllLines(cfg.toPath(), StandardCharsets.ISO_8859_1)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("algorithm=")) {
                algorithm = line.substring(10).trim().replace("!", "").toLowerCase(Locale.ROOT);
            } else if (line.startsWith("library=")) {
                library = line.substring(8).trim();
            } else if (line.startsWith("slot=")) {
                slot = line.substring(5).trim();
            } else if (line.startsWith("slotListIndex=")) {
                slotListIndex = line.substring(14).trim();
            }
        }
        return new TokenConfig(algorithm, library, slot, slotListIndex, cfg.getParentFile());
    }

    private static Provider openPkcs11Provider(TokenConfig cfg) {
        List<String> candidates;
        if (cfg.library == null || cfg.library.isEmpty() || "autodetect".equalsIgnoreCase(cfg.library)) {
            candidates = Pkcs11Drivers.candidates(null, null);
        } else {
            candidates = List.of(cfg.library);
        }
        Provider base = Security.getProvider("SunPKCS11");
        if (base == null) return null;
        for (String driver : candidates) {
            if (driver == null || driver.isEmpty()) continue;
            File f = new File(driver);
            if (!f.isFile()) continue;
            StringBuilder conf = new StringBuilder();
            conf.append("--name=EasyForMe-").append(System.nanoTime()).append('\n');
            conf.append("library=").append(f.getAbsolutePath()).append('\n');
            if (cfg.slot != null && !cfg.slot.isEmpty()) {
                conf.append("slot=").append(cfg.slot).append('\n');
            } else if (cfg.slotListIndex != null && !cfg.slotListIndex.isEmpty()) {
                conf.append("slotListIndex=").append(cfg.slotListIndex).append('\n');
            }
            try {
                return base.configure(conf.toString());
            } catch (RuntimeException ignored) {
                // try next PKCS#11 library candidate
            }
        }
        return null;
    }

    private static List<CertEntry> collectEntries(KeyStore ks, char[] pin) throws Exception {
        List<CertEntry> out = new ArrayList<>();
        Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (!ks.isKeyEntry(alias)) continue;
            Certificate[] chain = ks.getCertificateChain(alias);
            if (chain == null || chain.length == 0 || !(chain[0] instanceof X509Certificate x)) continue;
            PrivateKey key = (PrivateKey) ks.getKey(alias, pin);
            if (key == null) continue;
            out.add(new CertEntry(alias, x, chain, key));
        }
        return out;
    }

    private static CertEntry selectCert(List<CertEntry> entries, String certificate, JsonObject out) {
        String wanted = FormsWebService.blank(certificate) ? null : certificate.trim();
        JsonArray choices = new JsonArray();
        List<CertEntry> matches = new ArrayList<>();
        for (CertEntry e : entries) {
            X509Certificate x = e.cert;
            JsonObject j = new JsonObject();
            j.put("alias", e.alias);
            j.put("subject", x.getSubjectX500Principal().getName());
            j.put("issuer", x.getIssuerX500Principal().getName());
            j.put("serial", x.getSerialNumber().toString(16));
            j.put("notAfter", x.getNotAfter().toInstant().toString());
            choices.put(j);
            if (wanted != null && (wanted.equals(e.alias)
                    || wanted.equalsIgnoreCase(x.getSerialNumber().toString(16))
                    || x.getSubjectX500Principal().getName().toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT)))) {
                matches.add(e);
            }
        }
        if (wanted == null && entries.size() == 1) {
            return entries.get(0);
        }
        if (wanted != null && matches.size() == 1) {
            return matches.get(0);
        }
        out.put("resultCode", -200);
        out.put("message", wanted == null
                ? "Pe card sunt mai multe certificate: alegeti unul (parametrul certificate)"
                : "Niciun certificat de pe card nu se potriveste cu: " + wanted);
        out.put("certificates", choices);
        return null;
    }

    private static byte[] signPdfBytes(byte[] pdfBytes, CertEntry entry, Provider signingProvider) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdfBytes);
             SignatureOptions sigOpts = new SignatureOptions()) {
            PDSignature sig = new PDSignature();
            sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            sig.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
            sig.setName(entry.cert.getSubjectX500Principal().getName());
            sig.setReason("Depunere declaratie");
            sig.setSignDate(Calendar.getInstance());

            sigOpts.setPreferredSignatureSize(16384);
            doc.addSignature(sig, sigOpts);

            ByteArrayOutputStream signedOut = new ByteArrayOutputStream(pdfBytes.length + 16384);
            ExternalSigningSupport ext = doc.saveIncrementalForExternalSigning(signedOut);
            byte[] content;
            try (InputStream in = ext.getContent()) {
                content = in.readAllBytes();
            }

            String alg = signatureAlgorithm(entry.key);
            JcaContentSignerBuilder csb = new JcaContentSignerBuilder(alg);
            if (signingProvider != null) {
                csb.setProvider(signingProvider);
            }
            ContentSigner signer = csb.build(entry.key);

            CMSSignedDataGenerator gen = new CMSSignedDataGenerator();
            gen.addSignerInfoGenerator(
                    new JcaSignerInfoGeneratorBuilder(new JcaDigestCalculatorProviderBuilder().build())
                            .build(signer, entry.cert));
            gen.addCertificates(new JcaCertStore(Arrays.asList(entry.chain)));

            CMSSignedData cms = gen.generate(new CMSProcessableByteArray(content), false);
            ext.setSignature(cms.getEncoded());
            return signedOut.toByteArray();
        }
    }

    private static String signatureAlgorithm(PrivateKey key) {
        String alg = key.getAlgorithm();
        if ("EC".equalsIgnoreCase(alg) || "ECDSA".equalsIgnoreCase(alg)) {
            return "SHA256withECDSA";
        }
        if ("DSA".equalsIgnoreCase(alg)) {
            return "SHA256withDSA";
        }
        return "SHA256withRSA";
    }

    private record SignatureOutcome(String status, String message) {
    }

    private static SignatureOutcome verifySignatures(PDDocument doc, byte[] pdfBytes) {
        List<PDSignature> sigs = doc.getSignatureDictionaries();
        if (sigs == null || sigs.isEmpty()) {
            return new SignatureOutcome("eroare", "Documentul PDF nu este semnat");
        }
        boolean anyWarning = false;
        StringBuilder details = new StringBuilder();
        for (int i = 0; i < sigs.size(); i++) {
            PDSignature sig = sigs.get(i);
            try {
                int[] br = sig.getByteRange();
                if (br == null || br.length != 4) {
                    return new SignatureOutcome("eroare", "Semnatura invalida: ByteRange lipsa");
                }
                if (i == sigs.size() - 1 && br[2] + br[3] != pdfBytes.length) {
                    return new SignatureOutcome("eroare", "Document modificat dupa semnare");
                }
                byte[] signedContent = sig.getSignedContent(pdfBytes);
                byte[] contents = sig.getContents(pdfBytes);
                CMSSignedData cms = new CMSSignedData(new CMSProcessableByteArray(signedContent), contents);
                Collection<SignerInformation> signers = cms.getSignerInfos().getSigners();
                if (signers.isEmpty()) {
                    return new SignatureOutcome("eroare", "Semnatura nu contine SignerInfo");
                }
                for (SignerInformation si : signers) {
                    @SuppressWarnings("unchecked")
                    Collection<X509CertificateHolder> matches = cms.getCertificates().getMatches(si.getSID());
                    if (matches.isEmpty()) {
                        return new SignatureOutcome("eroare", "Lipseste certificatul semnatarului");
                    }
                    X509CertificateHolder holder = matches.iterator().next();
                    if (!si.verify(new JcaSimpleSignerInfoVerifierBuilder().setProvider(BC).build(holder))) {
                        return new SignatureOutcome("eroare", "Semnatura digitala invalida");
                    }
                    X509Certificate cert = new JcaX509CertificateConverter().setProvider(BC).getCertificate(holder);
                    if (details.length() > 0) details.append("; ");
                    details.append(cert.getSubjectX500Principal().getName());
                    try {
                        cert.checkValidity();
                    } catch (CertificateExpiredException | CertificateNotYetValidException ex) {
                        anyWarning = true;
                        details.append(" (certificat expirat/nevalid la data curenta)");
                    }
                }
            } catch (Exception e) {
                return new SignatureOutcome("eroare", "Eroare verificare semnatura: " + messageOf(e));
            }
        }
        return new SignatureOutcome(anyWarning ? "atentionare" : "ok", details.toString());
    }

    private static void readFields(PDDocument doc, Map<String, String> out) {
        PDAcroForm acro = doc.getDocumentCatalog().getAcroForm();
        if (acro == null) return;
        for (PDField f : acro.getFieldTree()) {
            String name = f.getPartialName();
            if (name == null || name.isEmpty()) name = f.getFullyQualifiedName();
            if (name != null) {
                String val = f.getValueAsString();
                if (val != null && !val.isEmpty()) {
                    out.putIfAbsent(name, val);
                }
            }
        }
        // Fallback to XFA datasets XML when fields are absent from AcroForm dictionary
        PDXFAResource xfa = acro.getXFA();
        if (xfa != null) {
            try {
                byte[] bytes = xfa.getBytes();
                if (bytes != null && bytes.length > 0) {
                    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                    Document dom = factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
                    for (String wanted : new String[]{"cif", "cifS", "an_r", "luna_r", "d_rec", "totalPlata_A", "universalCode"}) {
                        if (out.containsKey(wanted)) continue;
                        NodeList nl = dom.getElementsByTagName(wanted);
                        if (nl.getLength() > 0) {
                            Node n = nl.item(0);
                            String val = n.getTextContent();
                            if (val != null && !val.isEmpty()) out.put(wanted, val.trim());
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static String extractEmbeddedXml(PDDocument doc) throws IOException {
        PDDocumentNameDictionary names = doc.getDocumentCatalog().getNames();
        if (names == null) return null;
        PDEmbeddedFilesNameTreeNode efTree = names.getEmbeddedFiles();
        if (efTree == null) return null;
        return findXmlInTree(efTree);
    }

    private static String findXmlInTree(PDNameTreeNode<PDComplexFileSpecification> node) throws IOException {
        Map<String, PDComplexFileSpecification> map = node.getNames();
        if (map != null) {
            for (Map.Entry<String, PDComplexFileSpecification> e : map.entrySet()) {
                PDComplexFileSpecification spec = e.getValue();
                if (spec == null) continue;
                String fname = firstNonBlank(spec.getFileUnicode(), spec.getFile(), e.getKey());
                if (fname != null && fname.toLowerCase(Locale.ROOT).endsWith(".xml")) {
                    PDEmbeddedFile ef = spec.getEmbeddedFile();
                    if (ef == null) ef = spec.getEmbeddedFileUnicode();
                    if (ef != null) {
                        return new String(ef.toByteArray(), StandardCharsets.UTF_8);
                    }
                }
            }
        }
        List<PDNameTreeNode<PDComplexFileSpecification>> kids = node.getKids();
        if (kids != null) {
            for (PDNameTreeNode<PDComplexFileSpecification> kid : kids) {
                String found = findXmlInTree(kid);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static byte[] readBytes(String path) throws IOException {
        if (MemBridge.isMem(path)) {
            byte[] b = MemBridge.get(path);
            if (b == null) throw new IOException("Fisier lipsa din memorie: " + path);
            return b;
        }
        return Files.readAllBytes(Path.of(path));
    }

    private static void writeBytes(String path, byte[] bytes) throws IOException {
        if (MemBridge.isMem(path)) {
            MemBridge.put(path, bytes);
        } else {
            Files.write(Path.of(path), bytes);
        }
    }

    private static Response signError(JsonObject out, int status, String message) {
        out.put("resultCode", -200);
        out.put("message", message);
        return FormsWebService.json(status, out);
    }

    private static String normalizeUniversalCode(String code) {
        if (code == null || code.isEmpty()) return code;
        int underscore = code.indexOf('_');
        if (underscore == 0) return code.substring(1);
        if (underscore > 0) return code.substring(0, underscore);
        return code;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return null;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String messageOf(Throwable t) {
        return t.getMessage() != null && !t.getMessage().isEmpty() ? t.getMessage() : t.getClass().getSimpleName();
    }
}
