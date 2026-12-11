package ro.incremental.anaf.declaratii;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmartPdfTest {

    @TempDir
    Path temp;

    private static File syntheticXfaPdf(Path target) throws Exception {
        String template = """
                <template xmlns="http://www.xfa.org/schema/xfa-template/3.0/">
                  <subform name="form1">
                    <subform name="sB">
                      <field name="cif"><ui><textEdit/></ui><caption><value><text>CIF</text></value></caption></field>
                    </subform>
                    <script contentType="application/x-javascript">
                      var1 = form1.sB.cif;
                      xml += " cif=\\"" + var1.rawValue + "\\"";
                    </script>
                  </subform>
                </template>
                """;
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            PDAcroForm acro = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(acro);
            COSStream tplStream = doc.getDocument().createCOSStream();
            try (OutputStream os = tplStream.createOutputStream(COSName.FLATE_DECODE)) {
                os.write(template.getBytes(StandardCharsets.UTF_8));
            }
            COSArray packets = new COSArray();
            packets.add(new COSString("template"));
            packets.add(tplStream);
            acro.getCOSObject().setItem(COSName.XFA, packets);
            doc.save(target.toFile());
        }
        return target.toFile();
    }

    @Test
    void extractsFieldsAndSavesIncrementalDatasets() throws Exception {
        File pdf = syntheticXfaPdf(temp.resolve("synthetic-xfa.pdf"));
        List<SmartPdf.Field> fields = SmartPdf.fields(pdf);
        assertEquals(1, fields.size());
        assertEquals("cif", fields.get(0).attribute());
        assertEquals("sB.cif", fields.get(0).path());

        List<String> unplaced = new ArrayList<>();
        byte[] orig = Files.readAllBytes(pdf.toPath());
        byte[] filled = SmartPdf.fill(pdf, Map.of("cif", "RO123456"), unplaced);
        assertTrue(unplaced.isEmpty());
        assertTrue(filled.length > orig.length);
        assertTrue(Arrays.equals(orig, 0, orig.length, filled, 0, orig.length), "fill() must write an incremental update");

        try (PDDocument reloaded = Loader.loadPDF(filled)) {
            var xfa = reloaded.getDocumentCatalog().getAcroForm().getXFA();
            assertNotNull(xfa);
            String xml = new String(xfa.getBytes(), StandardCharsets.UTF_8);
            assertTrue(xml.contains("<cif>RO123456</cif>"), xml);
        }
    }

    @Test
    void fillsRealAnafSmartPdfWhenMirrorPresent() throws Exception {
        File z017 = new File("../lib/static/10/Anaf/Declaratii_R/AplicatiiDec/Z017_v1.0.1_21022023.pdf");
        Assumptions.assumeTrue(z017.isFile(), "ANAF Z017 PDF not present in local mirror");

        List<SmartPdf.Field> fields = SmartPdf.fields(z017);
        assertFalse(fields.isEmpty());
        SmartPdf.Field first = fields.stream().filter(f -> f.group() == null && "text".equals(f.kind())).findFirst().orElse(fields.get(0));

        byte[] orig = Files.readAllBytes(z017.toPath());
        List<String> unplaced = new ArrayList<>();
        byte[] filled = SmartPdf.fill(z017, Map.of(first.attribute(), "TEST_VAL"), unplaced);
        assertTrue(unplaced.isEmpty(), "Unplaced: " + unplaced);
        assertTrue(Arrays.equals(orig, 0, orig.length, filled, 0, orig.length), "Z017 fill() must preserve Reader rights via incremental update");

        try (PDDocument reloaded = Loader.loadPDF(filled)) {
            String xml = new String(reloaded.getDocumentCatalog().getAcroForm().getXFA().getBytes(), StandardCharsets.UTF_8);
            assertTrue(xml.contains("TEST_VAL"), "Filled value missing from reloaded XFA datasets");
        }
    }
}
