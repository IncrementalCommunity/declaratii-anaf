package ro.incremental.anaf.declaratii;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommercialEditionTest {

    @Test
    void editionBridgesAreConsistent() {
        assertTrue(ValidatorBackend.available());
        assertTrue(SignBackend.available());
        assertTrue(MemBridge.available());

        boolean hasItextReader;
        try {
            Class.forName("com.itextpdf.text.pdf.PdfReader", false, CommercialEditionTest.class.getClassLoader());
            hasItextReader = true;
        } catch (ClassNotFoundException e) {
            hasItextReader = false;
        }
        assertEquals(hasItextReader, DukGui.available());
        if (!hasItextReader) {
            assertNull(DukGui.installedConfigPath());
        }
    }

    @Test
    void validatesGeneratesSignsAndChecksPdf(@TempDir Path tempDir) throws Exception {
        String xml = Files.readString(Path.of("examples", "D212.xml"), StandardCharsets.UTF_8);
        FormsWebService.Prepared p = FormsWebService.prepare("D212", null, xml, true, null, null);
        assertNull(p.error);
        byte[] unsignedPdf;
        try {
            Result r = p.chosen.result;
            assertEquals(0, r.resultCode, r.message);
            assertTrue(r.hasPdf());
            unsignedPdf = r.pdf();
        } finally {
            p.chosen.result.cleanup();
        }

        try (PDDocument doc = Loader.loadPDF(unsignedPdf)) {
            PDAcroForm form = doc.getDocumentCatalog().getAcroForm();
            assertNotNull(form);
            assertNotNull(form.getField("cif"));
            assertNotNull(form.getField("an_r"));
            assertNotNull(form.getField("universalCode"));
            assertTrue(form.getField("universalCode").getValueAsString().startsWith("D212"),
                    form.getField("universalCode").getValueAsString());
            assertTrue(hasEmbeddedFile(doc, "d212.xml"));
        }

        Path p12 = tempDir.resolve("test.p12");
        Path cfg = tempDir.resolve("test.cfg");
        String keytool = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "keytool.exe" : "keytool").toString();
        Process proc = new ProcessBuilder(
                keytool, "-genkeypair", "-alias", "testcert",
                "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=Test Signer,O=EasyForMe,C=RO",
                "-validity", "30",
                "-keystore", p12.toString(),
                "-storetype", "PKCS12",
                "-storepass", "test1234",
                "-keypass", "test1234")
                .redirectErrorStream(true)
                .start();
        String keytoolOut = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, proc.waitFor(), keytoolOut);

        Files.writeString(cfg, "algorithm=p12\nlibrary=" + p12.getFileName() + "\n", StandardCharsets.ISO_8859_1);

        Path unsignedFile = tempDir.resolve("d212.pdf");
        Path signedFile = tempDir.resolve("d212-signed.pdf");
        Files.write(unsignedFile, unsignedPdf);

        JsonObject signOut = new JsonObject();
        Response signResp = SignBackend.sign(
                unsignedFile.toString(), signedFile.toString(), "test1234", cfg.toString(), null, signOut);
        assertNull(signResp, () -> "Unexpected sign error: " + signOut);
        byte[] signedBytes = Files.readAllBytes(signedFile);
        assertTrue(signedBytes.length > unsignedPdf.length);

        Response check = SignBackend.check(null, new ByteArrayInputStream(signedBytes));
        assertEquals(200, check.status);
        String body = check.entity instanceof byte[] b ? new String(b, StandardCharsets.UTF_8) : String.valueOf(check.entity);
        JsonObject json = (JsonObject) JsonParser.parse(body);
        assertEquals("D212", json.optString("form"));
        assertEquals("ok", json.optString("structure"), json.toString());
        assertEquals(0L, ((Number) json.get("resultCode")).longValue(), json.toString());
        assertEquals("2025", json.optString("an"));
        assertTrue(!json.optString("cif").isEmpty());
        if (DukGui.available()) {
            assertTrue(!"eroare".equals(json.optString("signature")), json.toString());
        } else {
            assertEquals("ok", json.optString("signature"), json.toString());
        }
        assertEquals(0, MemBridge.size());
    }

    private static boolean hasEmbeddedFile(PDDocument doc, String expectedName) throws Exception {
        var names = doc.getDocumentCatalog().getNames();
        if (names == null || names.getEmbeddedFiles() == null) return false;
        return searchEmbeddedTree(names.getEmbeddedFiles(), expectedName);
    }

    private static boolean searchEmbeddedTree(
            org.apache.pdfbox.pdmodel.common.PDNameTreeNode<org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification> node,
            String expectedName) throws Exception {
        var map = node.getNames();
        if (map != null) {
            for (var e : map.entrySet()) {
                var spec = e.getValue();
                if (expectedName.equals(e.getKey())
                        || (spec != null && (expectedName.equals(spec.getFile()) || expectedName.equals(spec.getFileUnicode())))) {
                    return true;
                }
            }
        }
        var kids = node.getKids();
        if (kids != null) {
            for (var kid : kids) {
                if (searchEmbeddedTree(kid, expectedName)) return true;
            }
        }
        return false;
    }
}
