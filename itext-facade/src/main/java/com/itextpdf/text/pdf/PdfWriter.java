/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import com.itextpdf.text.BaseColor;
import com.itextpdf.text.Document;
import com.itextpdf.text.DocumentException;
import com.itextpdf.text.Element;
import com.itextpdf.text.Font;
import com.itextpdf.text.Image;
import com.itextpdf.text.Paragraph;
import com.itextpdf.text.Rectangle;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentGroup;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentProperties;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.pdmodel.interactive.form.PDVariableText;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** PDF writer backed by Apache PDFBox {@link PDDocument}. */
public class PdfWriter {

    private final PDDocument pdDoc;
    private final OutputStream outputStream;
    private PDPage currentPage;
    private PDPageContentStream currentStream;
    private PDAcroForm acroForm;
    private PDFont acroFormFont;
    private final Map<String, PDTextField> fieldsByName = new LinkedHashMap<>();
    private final Map<String, PDComplexFileSpecification> embeddedFiles = new LinkedHashMap<>();
    private PDOptionalContentProperties ocProperties;
    private final List<ArrayList<PdfLayer>> ocgRadioGroups = new ArrayList<>();
    private final Map<String, PDFont> fontCache = new HashMap<>();
    private int anonFieldSeq;
    private boolean closed;

    private PdfWriter(OutputStream os) {
        this.pdDoc = new PDDocument();
        this.pdDoc.setVersion(1.5f);
        this.outputStream = os;
    }

    public static PdfWriter getInstance(Document document, OutputStream os) throws DocumentException {
        if (document == null) throw new DocumentException("Document is null");
        if (os == null) throw new DocumentException("OutputStream is null");
        PdfWriter writer = new PdfWriter(os);
        document.attachWriter(writer);
        return writer;
    }

    public void onDocumentOpen(Rectangle pageSize) {
        if (currentPage == null && !closed) {
            newPage(pageSize);
        }
    }

    public void newPage(Rectangle pageSize) {
        if (closed) return;
        closeCurrentStream();
        PDRectangle mediaBox = toPdRect(pageSize);
        currentPage = new PDPage(mediaBox);
        pdDoc.addPage(currentPage);
    }

    public PdfContentByte getDirectContent() {
        return new PdfContentByte(this);
    }

    PDPageContentStream currentStream() throws IOException {
        if (closed) throw new IOException("PdfWriter is closed");
        if (currentPage == null) {
            newPage(null);
        }
        if (currentStream == null) {
            currentStream = new PDPageContentStream(pdDoc, currentPage, PDPageContentStream.AppendMode.APPEND, false, true);
        }
        return currentStream;
    }

    PDFont resolveFont(String familyKey, int style, boolean forAcroForm) throws IOException {
        int normStyle = style & (Font.BOLD | Font.ITALIC);
        String key = familyKey + ":" + normStyle + ":" + forAcroForm;
        PDFont cached = fontCache.get(key);
        if (cached != null) return cached;
        PDFont loaded = BaseFont.loadFont(pdDoc, familyKey, normStyle, forAcroForm);
        fontCache.put(key, loaded);
        return loaded;
    }

    void registerLayer(PdfLayer layer) {
        if (layer == null || layer.getOcg() == null) return;
        PDOptionalContentProperties props = ensureOcProperties();
        props.addGroup(layer.getOcg());
    }

    void setLayerEnabled(PdfLayer layer, boolean on) {
        if (layer == null || layer.getOcg() == null) return;
        PDOptionalContentProperties props = ensureOcProperties();
        if (!props.hasGroup(layer.getOcg().getName())) {
            props.addGroup(layer.getOcg());
        }
        props.setGroupEnabled(layer.getOcg(), on);
    }

    public void addOCGRadioGroup(ArrayList<PdfLayer> group) {
        if (group == null || group.isEmpty()) return;
        ensureOcProperties();
        ocgRadioGroups.add(new ArrayList<>(group));
    }

    public void addAnnotation(PdfAnnotation annot) {
        if (!(annot instanceof PdfFormField ff) || closed) return;
        TextField tf = ff.source();
        if (currentPage == null) {
            newPage(null);
        }
        try {
            PDAcroForm form = ensureAcroForm();
            String name = tf.getFieldName();
            if (name == null || name.isEmpty()) {
                name = "field_" + (++anonFieldSeq);
            }

            PDAnnotationWidget widget = new PDAnnotationWidget();
            Rectangle box = tf.getBox();
            PDRectangle rect = box != null ? toPdRect(box) : new PDRectangle(0, 0, 0, 0);
            widget.setRectangle(rect);
            widget.setPage(currentPage);
            applyVisibility(widget, tf.getVisibility());

            int q = switch (tf.getAlignment()) {
                case Element.ALIGN_CENTER -> PDVariableText.QUADDING_CENTERED;
                case Element.ALIGN_RIGHT -> PDVariableText.QUADDING_RIGHT;
                default -> PDVariableText.QUADDING_LEFT;
            };
            float size = tf.getFontSize() > 0f ? tf.getFontSize() : 9f;
            String da = "/F1 " + size + " Tf 0 g";

            PDTextField existing = fieldsByName.get(name);
            if (existing == null) {
                PDTextField field = new PDTextField(form);
                if (name.indexOf('.') >= 0) {
                    // ANAF forms (e.g. D212) create fields whose literal name contains '.' (such as "LINIE_sf_A.").
                    field.getCOSObject().setString(COSName.T, name);
                } else {
                    field.setPartialName(name);
                }
                field.setDefaultAppearance(da);
                field.setQ(q);
                int opts = tf.getOptions();
                if ((opts & BaseField.READ_ONLY) != 0) field.setReadOnly(true);
                if ((opts & BaseField.REQUIRED) != 0) field.setRequired(true);
                if ((opts & BaseField.MULTILINE) != 0) field.setMultiline(true);

                widget.setParent(field);
                field.setWidgets(List.of(widget));
                form.getFields().add(field);
                currentPage.getAnnotations().add(widget);
                fieldsByName.put(name, field);

                if (tf.getText() != null) {
                    setFieldValueSafely(field, tf.getText());
                }
            } else {
                widget.setParent(existing);
                List<PDAnnotationWidget> widgets = new ArrayList<>(existing.getWidgets());
                widgets.add(widget);
                existing.setWidgets(widgets);
                currentPage.getAnnotations().add(widget);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to add form field " + tf.getFieldName(), e);
        }
    }

    public void addFileAttachment(String description, PdfFileSpecification fs) throws IOException {
        if (fs == null || closed) return;
        byte[] bytes = fs.getBytes();
        PDEmbeddedFile ef = new PDEmbeddedFile(pdDoc, new ByteArrayInputStream(bytes));
        ef.setSize(bytes.length);

        PDComplexFileSpecification spec = new PDComplexFileSpecification();
        spec.setFile(fs.getFileDisplay());
        spec.setFileUnicode(fs.getFileDisplay());
        spec.setEmbeddedFile(ef);
        if (description != null && !description.isEmpty()) {
            spec.setFileDescription(description);
        }

        String key = fs.getFileDisplay();
        int idx = 1;
        while (embeddedFiles.containsKey(key)) {
            key = fs.getFileDisplay() + "_" + (++idx);
        }
        embeddedFiles.put(key, spec);
    }

    public void addElement(Element element) throws DocumentException {
        if (element == null || closed) return;
        try {
            if (element instanceof Paragraph p) {
                String text = p.getContent();
                if (text != null && !text.isEmpty()) {
                    float top = currentPage != null ? currentPage.getMediaBox().getUpperRightY() : 842f;
                    ColumnText.showTextAligned(getDirectContent(), Element.ALIGN_LEFT, p, 36f, top - 36f, 0f);
                }
                return;
            }
            if (element instanceof Rectangle r) {
                drawRectangle(r);
                return;
            }
            if (element instanceof Image img) {
                drawImage(img);
            }
        } catch (IOException e) {
            throw new DocumentException(e);
        }
    }

    public void close() {
        if (closed) return;
        closed = true;
        try {
            closeCurrentStream();
            if (!embeddedFiles.isEmpty()) {
                PDDocumentNameDictionary names = pdDoc.getDocumentCatalog().getNames();
                if (names == null) {
                    names = new PDDocumentNameDictionary(pdDoc.getDocumentCatalog());
                    pdDoc.getDocumentCatalog().setNames(names);
                }
                PDEmbeddedFilesNameTreeNode efTree = new PDEmbeddedFilesNameTreeNode();
                efTree.setNames(embeddedFiles);
                names.setEmbeddedFiles(efTree);
            }
            applyOcgRadioGroups();
            // Keep classic uncompressed objects so /Filespec /F (name) stays readable by iText 5.0.4 and ANAF tools.
            pdDoc.save(outputStream, CompressParameters.NO_COMPRESSION);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to write PDF", e);
        } finally {
            try {
                pdDoc.close();
            } catch (IOException ignored) {
            }
            try {
                outputStream.flush();
                outputStream.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void drawRectangle(Rectangle r) throws IOException {
        float x = Math.min(r.getLeft(), r.getRight());
        float y = Math.min(r.getBottom(), r.getTop());
        float w = Math.abs(r.getWidth());
        float h = Math.abs(r.getHeight());
        if (w <= 0f || h <= 0f) return;

        PDPageContentStream cs = currentStream();
        BaseColor bg = r.getBackgroundColor();
        if (bg != null) {
            cs.setNonStrokingColor(bg.getRed() / 255f, bg.getGreen() / 255f, bg.getBlue() / 255f);
            cs.addRect(x, y, w, h);
            cs.fill();
        }

        int border = r.getBorder();
        float bw = r.getBorderWidth();
        if (border == Rectangle.NO_BORDER) return;
        int mask = border == Rectangle.UNDEFINED
                ? (bw > 0f ? Rectangle.BOX : 0)
                : border;
        if (mask <= 0) return;

        float strokeWidth = bw > 0f ? bw : 0.5f;
        BaseColor bc = r.getBorderColor() != null ? r.getBorderColor() : BaseColor.BLACK;
        cs.setLineWidth(strokeWidth);
        cs.setStrokingColor(bc.getRed() / 255f, bc.getGreen() / 255f, bc.getBlue() / 255f);

        if ((mask & Rectangle.TOP) != 0) {
            cs.moveTo(x, y + h);
            cs.lineTo(x + w, y + h);
        }
        if ((mask & Rectangle.BOTTOM) != 0) {
            cs.moveTo(x, y);
            cs.lineTo(x + w, y);
        }
        if ((mask & Rectangle.LEFT) != 0) {
            cs.moveTo(x, y);
            cs.lineTo(x, y + h);
        }
        if ((mask & Rectangle.RIGHT) != 0) {
            cs.moveTo(x + w, y);
            cs.lineTo(x + w, y + h);
        }
        cs.stroke();
    }

    private void drawImage(Image img) throws IOException {
        PDImageXObject pdImg = PDImageXObject.createFromByteArray(pdDoc, img.getRawBytes(), img.getSourceName());
        PDPageContentStream cs = currentStream();
        cs.drawImage(pdImg, img.getAbsoluteX(), img.getAbsoluteY(), pdImg.getWidth(), pdImg.getHeight());
    }

    private PDAcroForm ensureAcroForm() throws IOException {
        if (acroForm != null) return acroForm;
        acroForm = new PDAcroForm(pdDoc);
        PDResources resources = new PDResources();
        acroFormFont = resolveFont("serif", Font.NORMAL, true);
        resources.put(COSName.getPDFName("F1"), acroFormFont);
        acroForm.setDefaultResources(resources);
        acroForm.setDefaultAppearance("/F1 9 Tf 0 g");
        pdDoc.getDocumentCatalog().setAcroForm(acroForm);
        return acroForm;
    }

    private PDOptionalContentProperties ensureOcProperties() {
        if (ocProperties == null) {
            ocProperties = new PDOptionalContentProperties();
            pdDoc.getDocumentCatalog().setOCProperties(ocProperties);
        }
        return ocProperties;
    }

    private void applyOcgRadioGroups() {
        if (ocProperties == null || ocgRadioGroups.isEmpty()) return;
        COSDictionary d = (COSDictionary) ocProperties.getCOSObject().getDictionaryObject(COSName.D);
        if (d == null) {
            d = new COSDictionary();
            ocProperties.getCOSObject().setItem(COSName.D, d);
        }
        COSArray rbGroups = new COSArray();
        for (List<PdfLayer> group : ocgRadioGroups) {
            COSArray arr = new COSArray();
            for (PdfLayer layer : group) {
                PDOptionalContentGroup ocg = layer.getOcg();
                if (ocg != null) {
                    arr.add(ocg.getCOSObject());
                }
            }
            if (arr.size() > 0) {
                rbGroups.add(arr);
            }
        }
        if (rbGroups.size() > 0) {
            d.setItem(COSName.getPDFName("RBGroups"), rbGroups);
        }
    }

    private void setFieldValueSafely(PDTextField field, String value) {
        try {
            String safe = acroFormFont != null ? BaseFont.safeText(acroFormFont, value) : value;
            field.setValue(safe);
            if (!safe.equals(value)) {
                // Keep exact original text in /V even if appearance used sanitized glyphs.
                field.getCOSObject().setString(COSName.V, value);
            }
        } catch (IOException | IllegalArgumentException e) {
            field.getCOSObject().setString(COSName.V, value);
        }
    }

    private static void applyVisibility(PDAnnotationWidget widget, int visibility) {
        switch (visibility) {
            case BaseField.HIDDEN -> {
                widget.setHidden(true);
                widget.setPrinted(false);
                widget.setNoView(true);
            }
            case BaseField.VISIBLE_BUT_DOES_NOT_PRINT -> {
                widget.setHidden(false);
                widget.setPrinted(false);
                widget.setNoView(false);
            }
            case BaseField.HIDDEN_BUT_PRINTABLE -> {
                widget.setHidden(false);
                widget.setPrinted(true);
                widget.setNoView(true);
            }
            default -> {
                widget.setHidden(false);
                widget.setPrinted(true);
                widget.setNoView(false);
            }
        }
    }

    private void closeCurrentStream() {
        if (currentStream != null) {
            try {
                currentStream.close();
            } catch (IOException ignored) {
            }
            currentStream = null;
        }
    }

    private static PDRectangle toPdRect(Rectangle r) {
        if (r == null) return PDRectangle.A4;
        float minX = Math.min(r.getLeft(), r.getRight());
        float minY = Math.min(r.getBottom(), r.getTop());
        float w = Math.abs(r.getWidth());
        float h = Math.abs(r.getHeight());
        return new PDRectangle(minX, minY, w, h);
    }
}
