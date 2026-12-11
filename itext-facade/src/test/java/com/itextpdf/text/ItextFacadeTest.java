/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

import com.itextpdf.text.pdf.BaseField;
import com.itextpdf.text.pdf.BaseFont;
import com.itextpdf.text.pdf.ColumnText;
import com.itextpdf.text.pdf.PdfContentByte;
import com.itextpdf.text.pdf.PdfFileSpecification;
import com.itextpdf.text.pdf.PdfLayer;
import com.itextpdf.text.pdf.PdfWriter;
import com.itextpdf.text.pdf.TextField;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItextFacadeTest {

    @Test
    void buildsPagesTextImagesFieldsLayersAndAttachments(@TempDir Path tempDir) throws Exception {
        Path pngFile = tempDir.resolve("sigla.png");
        BufferedImage bi = new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(bi, "png", pngFile.toFile());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4);
        PdfWriter writer = PdfWriter.getInstance(doc, out);
        doc.open();
        assertTrue(doc.add(new Paragraph("")));

        Rectangle bgRect = new Rectangle(30, 760, 565, 790);
        bgRect.setBackgroundColor(BaseColor.LIGHT_GRAY);
        bgRect.setBorder(Rectangle.BOX);
        bgRect.setBorderColor(BaseColor.DARK_GRAY);
        bgRect.setBorderWidth(1f);
        assertTrue(doc.add(bgRect));

        Image img = Image.getInstance(pngFile.toUri().toURL());
        img.setAbsolutePosition(35, 785);
        assertTrue(doc.add(img));

        BaseFont bf = BaseFont.createFont(BaseFont.TIMES_ROMAN, BaseFont.CP1250, false);
        Font boldFont = new Font(bf, 11f, Font.BOLD);
        Font normalFont = new Font(Font.FontFamily.TIMES_ROMAN, 9f, Font.NORMAL);

        PdfContentByte cb = writer.getDirectContent();
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT,
                new Phrase("Declarație fiscală ăâîșț ĂÂÎȘȚ", boldFont), 50, 770, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_CENTER,
                new Phrase("Centrat", normalFont), 297, 740, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT,
                new Phrase("Dreapta", normalFont), 545, 740, 0);

        TextField cif = new TextField(writer, new Rectangle(100, 700, 220, 718), "cif");
        cif.setText("12345678");
        cif.setFont(bf);
        cif.setFontSize(10f);
        cif.setAlignment(Element.ALIGN_CENTER);
        cif.setOptions(BaseField.READ_ONLY);
        cif.setVisibility(BaseField.VISIBLE);
        writer.addAnnotation(cif.getTextField());

        TextField hidden = new TextField(writer, new Rectangle(0, 0, 10, 10), "universalCode");
        hidden.setText("D212");
        hidden.setVisibility(BaseField.HIDDEN);
        writer.addAnnotation(hidden.getTextField());

        TextField dotted = new TextField(writer, new Rectangle(100, 620, 300, 640), "LINIE_sf_A.");
        dotted.setText("24000");
        writer.addAnnotation(dotted.getTextField());

        TextField multi = new TextField(writer, new Rectangle(100, 650, 300, 690), "obs");
        multi.setText("Linie ă\nLinie șț");
        multi.setOptions(BaseField.MULTILINE);
        writer.addAnnotation(multi.getTextField());

        PdfLayer titleLayer = PdfLayer.createTitle("Sectiuni", writer);
        PdfLayer layerA = new PdfLayer("OptA", writer);
        PdfLayer layerB = new PdfLayer("OptB", writer);
        layerB.setOn(false);
        titleLayer.addChild(layerA);
        titleLayer.addChild(layerB);
        ArrayList<PdfLayer> radio = new ArrayList<>();
        radio.add(layerA);
        radio.add(layerB);
        writer.addOCGRadioGroup(radio);

        cb.beginLayer(layerA);
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase("In layer A", normalFont), 50, 620, 0);
        cb.endLayer();

        assertTrue(doc.newPage());
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase("Pagina doi", normalFont), 50, 800, 0);

        byte[] xmlBytes = "<declaratie/>".getBytes(StandardCharsets.UTF_8);
        Path xmlPath = tempDir.resolve("test.xml");
        Files.write(xmlPath, xmlBytes);
        PdfFileSpecification fs = PdfFileSpecification.fileEmbedded(writer, xmlPath.toString(), "test.xml", null);
        writer.addFileAttachment("XML", fs);

        doc.close();
        byte[] pdfBytes = out.toByteArray();
        assertTrue(pdfBytes.length > 0);
        assertTrue(new String(pdfBytes, StandardCharsets.ISO_8859_1).contains("/F (test.xml)"));

        try (PDDocument loaded = Loader.loadPDF(pdfBytes)) {
            assertEquals(2, loaded.getNumberOfPages());

            String text = new PDFTextStripper().getText(loaded);
            assertTrue(text.contains("Declara"), text);
            assertTrue(text.contains("Centrat"), text);
            assertTrue(text.contains("In layer A"), text);
            assertTrue(text.contains("Pagina doi"), text);

            PDAcroForm form = loaded.getDocumentCatalog().getAcroForm();
            assertNotNull(form);
            PDField cifField = form.getField("cif");
            assertNotNull(cifField);
            assertEquals("12345678", cifField.getValueAsString());
            assertTrue(((PDTextField) cifField).isReadOnly());

            PDField ucField = form.getField("universalCode");
            assertNotNull(ucField);
            assertEquals("D212", ucField.getValueAsString());
            PDAnnotationWidget ucWidget = ((PDTextField) ucField).getWidgets().get(0);
            assertTrue(ucWidget.isHidden());
            assertFalse(ucWidget.isPrinted());

            PDField obsField = form.getField("obs");
            assertNotNull(obsField);
            assertTrue(((PDTextField) obsField).isMultiline());

            Map<String, PDComplexFileSpecification> names =
                    loaded.getDocumentCatalog().getNames().getEmbeddedFiles().getNames();
            assertTrue(names.containsKey("test.xml"));
            assertArrayEquals(xmlBytes, names.get("test.xml").getEmbeddedFile().toByteArray());

            assertNotNull(loaded.getDocumentCatalog().getOCProperties());
            assertTrue(loaded.getDocumentCatalog().getOCProperties().hasGroup("OptA"));
            assertFalse(loaded.getDocumentCatalog().getOCProperties().isGroupEnabled("OptB"));
        }
    }
}
