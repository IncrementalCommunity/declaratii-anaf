package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class FormDetectorTest {

    private static final List<String> FORMS = List.of("D112", "D300", "D390", "D406", "S1002", "DAC6", "D169N");

    private static FormDetector.Detection detect(String xml) {
        return FormDetector.detect(xml, FORMS);
    }

    @Test
    void namespaceNamesTheForm() {
        FormDetector.Detection d = detect("<declaratie300 xmlns=\"mfp:anaf:dgti:d300:declaratie:v12\" luna=\"1\"/>");
        assertEquals("D300", d.form);
        assertEquals("namespace", d.by);
    }

    @Test
    void declaratieUnicaIsD112() {
        assertEquals("D112", detect("<declaratieUnica xmlns=\"mfp:anaf:dgti:declaratie_unica:declaratie:v7\"/>").form);
    }

    @Test
    void balanceSheetNamespace() {
        assertEquals("S1002", detect("<Bilant1002 xmlns=\"mfp:anaf:dgti:s1002:declaratie:v12\"/>").form);
    }

    @Test
    void rootNameWhenTheNamespaceSaysNothing() {
        FormDetector.Detection d = detect("<declaratie390 luna=\"4\"/>");
        assertEquals("D390", d.form);
        assertEquals("root", d.by);
        assertEquals("S1002", detect("<Bilant1002 xmlns=\"mfp:anaf:dgti:xsd:declaratie:v1\"/>").form);
        assertEquals("D406", detect("<D406/>").form);
    }

    @Test
    void unknownXml() {
        assertNull(detect("<foo/>").form);
        assertNull(detect("not xml").form);
    }
}
