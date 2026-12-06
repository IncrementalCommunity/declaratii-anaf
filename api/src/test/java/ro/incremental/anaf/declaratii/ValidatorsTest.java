package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The examples validate, both through the current-version classpath (old routes) and through the mirror's versions. */
class ValidatorsTest {

    private static String example(String name) throws Exception {
        return Files.readString(Path.of("examples", name), StandardCharsets.UTF_8);
    }

    @Test
    void currentVersionsValidateTheExamples() throws Exception {
        for (String form : new String[]{"d106", "d390"}) {
            Result r = Result.current(example(form.toUpperCase() + ".xml"), form, true);
            try {
                assertEquals(0, r.resultCode, form + ": " + r.message);
                assertNotNull(r.pdfFile);
                assertTrue(r.pdfFile.length() > 0);
            } finally {
                r.cleanup();
            }
        }
    }

    @Test
    void validateOnlyMakesNoPdfAndNothingIsLeftBehind() throws Exception {
        Result r = Result.current(example("D390.xml"), "d390", false);
        assertEquals(0, r.resultCode, r.message);
        assertNull(r.pdfFile);
        java.io.File folder = r.xmlFile.getParentFile();
        assertTrue(folder.isDirectory());
        r.cleanup();
        assertFalse(folder.exists(), "the request's folder is deleted");

        Result bad = Result.current("<declaratie390/>", "d390", true);
        assertTrue(bad.resultCode < 0);
        assertNull(bad.pdfFile);
        bad.cleanup();
        assertFalse(bad.xmlFile.getParentFile().exists());

        assertEquals(-8, Result.current("<x/>", "nosuchform", true).resultCode);
    }

    @Test
    void formAndVersionAreDetected() throws Exception {
        FormsWebService.Prepared p = FormsWebService.prepare(null, null, example("D390.xml"), true, null, null);
        try {
            assertNull(p.error);
            assertEquals("D390", p.chosen.version.form);
            assertTrue(p.chosen.version.current, "the current manifest's version is tried first");
            assertEquals(0, p.chosen.result.resultCode, p.chosen.result.message);
            assertTrue(p.chosen.result.pdfFile.isFile());
        } finally {
            p.chosen.result.cleanup();
        }
    }

    @Test
    void olderVersionsLoadSideBySide() throws Exception {
        String xml = example("D390.xml");
        for (String version : new String[]{"D390", "D390_5", "latest"}) {
            FormsWebService.Prepared p = FormsWebService.prepare("D390", version, xml, false, null, null);
            assertNull(p.error);
            assertEquals(0, p.chosen.result.resultCode, version + ": " + p.chosen.result.message);
            p.chosen.result.cleanup();
        }
        assertNotEquals(FormRegistry.get().find("D390", "D390").validatorJar, FormRegistry.get().find("D390", "latest").validatorJar);
    }
}
