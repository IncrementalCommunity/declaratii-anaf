package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The examples validate and make PDFs, with the current version and older ones, and nothing is left behind. */
class ValidatorsTest {

    @BeforeAll
    static void requireAgplValidator() {
        Assumptions.assumeTrue(ValidatorBackend.available(), "AGPL validator engine not included in commercial edition");
    }

    private static String example(String name) throws Exception {
        return Files.readString(Path.of("examples", name), StandardCharsets.UTF_8);
    }

    private static String[] workDirEntries() {
        String[] list = new File(System.getenv("ANAF_WORKDIR")).list();
        return list == null ? new String[0] : list;
    }

    @Test
    void currentVersionsValidateTheExamplesInMemory() throws Exception {
        int before = workDirEntries().length;
        for (String form : new String[]{"d106", "d390"}) {
            Result r = Result.current(example(form.toUpperCase() + ".xml"), form, true);
            try {
                assertEquals(0, r.resultCode, form + ": " + r.message);
                assertTrue(r.inMemory, form + " runs on in-memory files");
                assertTrue(r.hasPdf());
                byte[] pdf = r.pdf();
                assertEquals("%PDF", new String(pdf, 0, 4, StandardCharsets.ISO_8859_1));
            } finally {
                r.cleanup();
            }
        }
        assertEquals(before, workDirEntries().length, "nothing was written to the work folder");
        assertEquals(0, MemBridge.size(), "every in-memory file was released");
    }

    @Test
    void validateOnlyAndErrorsLeaveNothingBehind() throws Exception {
        Result r = Result.current(example("D390.xml"), "d390", false);
        assertEquals(0, r.resultCode, r.message);
        assertFalse(r.hasPdf());
        r.cleanup();

        Result bad = Result.current("<declaratie390 xmlns=\"mfp:anaf:dgti:d390:declaratie:v1\"/>", "d390", true);
        assertTrue(bad.resultCode < 0);
        assertFalse(bad.hasPdf());
        assertFalse(bad.message.isBlank(), "the validator's report reaches the answer");
        bad.cleanup();

        assertEquals(-8, Result.current("<x/>", "nosuchform", true).resultCode);
        assertEquals(0, MemBridge.size());
    }

    @Test
    void formAndVersionAreDetected() throws Exception {
        FormsWebService.Prepared p = FormsWebService.prepare(null, null, example("D390.xml"), true, null, null);
        try {
            assertNull(p.error);
            assertEquals("D390", p.chosen.version.form);
            assertTrue(p.chosen.version.current, "the current manifest's version is tried first");
            assertEquals(0, p.chosen.result.resultCode, p.chosen.result.message);
            assertTrue(p.chosen.result.hasPdf());
            assertEquals("memory", p.out.getString("files"));
        } finally {
            p.chosen.result.cleanup();
        }
    }

    @Test
    void olderVersionsLoadSideBySide() throws Exception {
        String xml = example("D390.xml");
        for (String version : new String[]{"D390", "D390_5", "latest"}) {
            FormsWebService.Prepared p = FormsWebService.prepare("D390", version, xml, true, null, null);
            assertNull(p.error);
            assertEquals(0, p.chosen.result.resultCode, version + ": " + p.chosen.result.message);
            assertTrue(p.chosen.result.hasPdf(), version + " makes its PDF");
            p.chosen.result.cleanup();
        }
        assertNotEquals(FormRegistry.get().find("D390", "D390").validatorJar, FormRegistry.get().find("D390", "latest").validatorJar);
        assertEquals(0, MemBridge.size());
    }
}
