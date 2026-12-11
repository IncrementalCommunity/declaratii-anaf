package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The two declarations a natural person files most, as simple examples (fictitious person, valid CNP checksum):
 *   C168  a landlord registers a lease contract; the contract goes into the PDF as a ZIP (examples/C168.zip)
 *   D212  the declarația unică for the rent of that lease in 2025: 2,000 lei a month, 24,000 gross, 20% flat
 *         expenses, 19,200 net, 10% tax = 1,920 lei; under 6 minimum wages, so no health contribution (CASS)
 */
class NaturalPersonsTest {

    @BeforeAll
    static void requireAgplValidator() {
        Assumptions.assumeTrue(ValidatorBackend.available(), "AGPL validator engine not included in commercial edition");
    }

    private static String example(String name) throws Exception {
        return Files.readString(Path.of("examples", name), StandardCharsets.UTF_8);
    }

    private static String embeddedNames(byte[] pdf) {
        // the names of the files attached to the PDF, as /F(name) in its file specifications
        StringBuilder names = new StringBuilder();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/F *\\(([^)]*)\\)").matcher(new String(pdf, StandardCharsets.ISO_8859_1));
        while (m.find()) names.append(m.group(1)).append(' ');
        return names.toString();
    }

    @Test
    void c168WithTheContractAttached() throws Exception {
        FormsWebService.Prepared p = FormsWebService.prepare(null, null, example("C168.xml"), true, new File("examples/C168.zip"), null);
        try {
            assertNull(p.error);
            assertEquals("C168", p.chosen.version.form, "recognised from the XML");
            assertEquals(0, p.chosen.result.resultCode, p.chosen.result.message);
            assertTrue(p.chosen.result.hasPdf());
            String names = embeddedNames(p.chosen.result.pdf());
            assertTrue(names.contains("c168.xml"), names);
            assertTrue(names.contains("C168.zip"), "the ZIP keeps its own name inside the PDF: " + names);
        } finally {
            p.chosen.result.cleanup();
        }
        assertEquals(0, MemBridge.size());
    }

    @Test
    void c168WithoutTheContractIsRefused() throws Exception {
        // the PDF creator says the ZIP is required: like the official DUKIntegrator, no PDF without it
        FormsWebService.Prepared pdf = FormsWebService.prepare(null, null, example("C168.xml"), true, null, null);
        assertNotNull(pdf.error);
        assertEquals(400, pdf.error.status);
        // validating alone needs no ZIP
        FormsWebService.Prepared check = FormsWebService.prepare(null, null, example("C168.xml"), false, null, null);
        try {
            assertNull(check.error);
            assertEquals(0, check.chosen.result.resultCode, check.chosen.result.message);
        } finally {
            check.chosen.result.cleanup();
        }
    }

    @Test
    void d212ForTheRent() throws Exception {
        FormsWebService.Prepared p = FormsWebService.prepare(null, null, example("D212.xml"), true, null, null);
        try {
            assertNull(p.error);
            assertEquals("D212", p.chosen.version.form);
            assertEquals(0, p.chosen.result.resultCode, p.chosen.result.message);
            assertTrue(p.chosen.result.hasPdf());
        } finally {
            p.chosen.result.cleanup();
        }

        // ANAF's control rule R4: totalPlata_A of a D212 is the sum of the CNP's digits (here 20). The validator does
        // not redo the arithmetic of the income section (the smart PDF does), so the sums are the filer's to get right.
        String wrong = example("D212.xml").replace("totalPlata_A=\"20\"", "totalPlata_A=\"21\"");
        FormsWebService.Prepared bad = FormsWebService.prepare("D212", null, wrong, false, null, null);
        try {
            assertTrue(bad.chosen.result.resultCode < 0, "ANAF's validator refuses it");
            assertTrue(bad.chosen.result.message.contains("R4"), bad.chosen.result.message);
        } finally {
            bad.chosen.result.cleanup();
        }
        assertEquals(0, MemBridge.size());
    }
}
