/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The e-invoices in the archive: ANAF gives each one as a ZIP with the invoice's XML (UBL Invoice or CreditNote) and
 * the ministry's signature. The XML and its main facts go into the database, so an invoice can be found, read by
 * other programs and shown in the browser without unpacking anything.
 */
final class Invoices {

    /** An archived e-invoice: the message it came with, its main facts and the whole XML. */
    record Invoice(String id, String kind, String number, String issueDate, String dueDate, String supplierName, String supplierCif,
                   String customerName, String customerCif, String currency, String total, String tax, String xml, String signature) {
        Invoice signed(String signatureXml) {
            return new Invoice(id, kind, number, issueDate, dueDate, supplierName, supplierCif, customerName, customerCif, currency, total, tax, xml, signatureXml);
        }

        JsonObject json(boolean withXml) {
            JsonObject o = new JsonObject();
            o.put("id", id);
            o.put("kind", kind);
            o.put("number", number);
            o.put("issueDate", issueDate);
            o.put("dueDate", dueDate);
            JsonObject s = new JsonObject();
            s.put("name", supplierName);
            s.put("cif", supplierCif);
            o.put("supplier", s);
            JsonObject c = new JsonObject();
            c.put("name", customerName);
            c.put("cif", customerCif);
            o.put("customer", c);
            o.put("currency", currency);
            o.put("total", total);
            o.put("tax", tax);
            if (withXml) {
                o.put("xml", xml);
                o.put("signature", signature);
            }
            return o;
        }
    }

    private Invoices() {
    }

    /** The invoice inside an archived e-Factura ZIP; null when the ZIP holds something else (an error report). */
    static Invoice read(String id, File zip) {
        try (ZipFile z = new ZipFile(zip)) {
            Invoice inv = null;
            String signature = null;
            for (ZipEntry e : java.util.Collections.list(z.entries())) {
                String name = e.getName().toLowerCase(java.util.Locale.ROOT);
                if (!name.endsWith(".xml")) continue;
                byte[] bytes = z.getInputStream(e).readAllBytes();
                if (name.startsWith("semnatura")) signature = new String(bytes, StandardCharsets.UTF_8);
                else if (inv == null) inv = parse(id, bytes);
            }
            return inv == null ? null : inv.signed(signature);
        } catch (Exception ignored) {
            // not a readable ZIP: the file stays in the archive as it came
        }
        return null;
    }

    /** The ministry's signature XML from the ZIP (semnatura_<id>.xml), or null. */
    static String signature(File zip) {
        try (ZipFile z = new ZipFile(zip)) {
            for (ZipEntry e : java.util.Collections.list(z.entries())) {
                String name = e.getName().toLowerCase(java.util.Locale.ROOT);
                if (name.startsWith("semnatura") && name.endsWith(".xml")) return new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static Document dom(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    static Invoice parse(String id, byte[] xml) throws Exception {
        Element root = dom(xml).getDocumentElement();
        String kind = root.getLocalName();
        if (!"Invoice".equals(kind) && !"CreditNote".equals(kind)) return null;
        Element supplier = child(child(root, "AccountingSupplierParty"), "Party"), customer = child(child(root, "AccountingCustomerParty"), "Party");
        Element totals = child(root, "LegalMonetaryTotal");
        Element payable = child(totals, "PayableAmount");
        return new Invoice(id, kind, text(child(root, "ID")), text(child(root, "IssueDate")), text(child(root, "DueDate")),
                partyName(supplier), partyCif(supplier), partyName(customer), partyCif(customer),
                payable == null ? text(child(root, "DocumentCurrencyCode")) : payable.getAttribute("currencyID"), text(payable),
                text(child(child(root, "TaxTotal"), "TaxAmount")), new String(xml, StandardCharsets.UTF_8), null);
    }

    static String partyName(Element party) {
        String n = text(child(child(party, "PartyLegalEntity"), "RegistrationName"));
        return n.isEmpty() ? text(child(child(party, "PartyName"), "Name")) : n;
    }

    static String partyCif(Element party) {
        String c = text(child(child(party, "PartyTaxScheme"), "CompanyID"));
        return c.isEmpty() ? text(child(child(party, "PartyLegalEntity"), "CompanyID")) : c;
    }

    /** The first child element with this local name. */
    static Element child(Element parent, String local) {
        if (parent == null) return null;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element e && local.equals(e.getLocalName())) return e;
        return null;
    }

    static java.util.List<Element> children(Element parent, String local) {
        java.util.List<Element> out = new java.util.ArrayList<>();
        if (parent != null) for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element e && local.equals(e.getLocalName())) out.add(e);
        return out;
    }

    static String text(Element e) {
        return e == null ? "" : e.getTextContent().trim();
    }

    /** The folder of an e-Factura message under its tax code: achizitii (received), vanzari (sent), altele (errors, notes). */
    static String folder(String tip) {
        String t = tip == null ? "" : tip.toUpperCase(java.util.Locale.ROOT);
        return t.contains("PRIMIT") ? "achizitii" : t.contains("TRIMIS") ? "vanzari" : "altele";
    }

    /** Invoices for archived e-Factura ZIPs that have none yet (archived before this existed, or by an older version). */
    static int backfill() {
        int added = 0;
        if (Archive.relocate() < 0) return -1;
        try {
            Archive.Store store = Archive.store();
            for (int offset = 0; ; offset += 200) {
                Archive.Page page = store.list("efactura", null, null, null, offset, 200);
                for (Archive.Message m : page.items()) {
                    Invoice inv = store.invoice(m.id());
                    if (inv == null) {
                        File f = Archive.file(m);
                        inv = f == null ? null : read(m.id(), f);
                        if (inv != null) {
                            store.addInvoice(inv);
                            added++;
                        }
                    }
                    if (inv != null && inv.signature() == null) {   // archived before the signature was kept
                        File f = Archive.file(m);
                        String sig = f == null ? null : signature(f);
                        if (sig != null) store.setSignature(m.id(), sig);
                    }
                    ensurePdf(m, inv);
                }
                if (page.items().size() < 200) break;
            }
        } catch (Exception e) {
            return -1;   // the database is busy (open in another program): tried again at the next reading
        }
        return added;
    }

    // ------------------------------------------------------------------ the invoice as a PDF, kept beside the ZIP

    /** Where the invoice's PDF sits: beside the ZIP ANAF gave, with the same name. */
    static File pdfFile(Archive.Message m) {
        if (m == null || m.file() == null || m.file().isBlank()) return null;
        return new File(Archive.dir(), m.file().replaceFirst("\\.[A-Za-z0-9]+$", "") + ".pdf");
    }

    /** The PDF beside the ZIP, made now if it is not there yet; null when there is no invoice to make it from. */
    static File ensurePdf(Archive.Message m, Invoice inv) {
        File f = pdfFile(m);
        if (f == null || inv == null) return null;
        if (f.isFile() && f.length() > 0) return f;
        try {
            byte[] bytes = pdf(inv);
            File tmp = new File(f.getPath() + ".part");
            java.nio.file.Files.write(tmp.toPath(), bytes);
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return f;
        } catch (Exception e) {
            System.err.println("Factura " + m.id() + ": PDF-ul nu a putut fi facut (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    /** The invoice as a one-document PDF, made here from its XML with Apache PDFBox (nothing is sent anywhere). */
    static byte[] pdf(Invoice inv) throws Exception {
        Element root = dom(inv.xml().getBytes(StandardCharsets.UTF_8)).getDocumentElement();
        boolean credit = "CreditNote".equals(inv.kind());
        try (var doc = new org.apache.pdfbox.pdmodel.PDDocument()) {
            doc.getDocumentInformation().setTitle((credit ? "Nota de creditare " : "Factura ") + inv.number());
            var regularFont = loadFont(doc, false);
            var boldFont = loadFont(doc, true);
            boolean unicode = regularFont.unicode && boldFont.unicode;
            var p = new PdfBuilder(doc, regularFont.font, boldFont.font, unicode);

            p.drawText(t((credit ? "Notă de creditare " : "Factura ") + inv.number(), unicode), p.bold, 16, PdfBuilder.BLACK, p.left, p.y);
            p.y -= 18;
            p.drawText(t("Data emiterii " + inv.issueDate() + (inv.dueDate().isEmpty() ? "" : "   ·   scadentă la " + inv.dueDate()), unicode),
                    p.regular, 8, PdfBuilder.MUTED, p.left, p.y);
            p.y -= 18;

            // Side-by-side supplier and buyer boxes
            float gap = 10f;
            float boxW = (p.width - gap) / 2f;
            List<PdfLine> supLines = partyLines("Furnizor", child(child(root, "AccountingSupplierParty"), "Party"), p, boxW - 16f);
            List<PdfLine> custLines = partyLines("Cumpărător", child(child(root, "AccountingCustomerParty"), "Party"), p, boxW - 16f);
            float boxH = Math.max(boxHeight(supLines), boxHeight(custLines));
            p.ensureSpace(boxH + 10f);
            p.drawPartyBox(p.left, p.y, boxW, boxH, supLines);
            p.drawPartyBox(p.left + boxW + gap, p.y, boxW, boxH, custLines);
            p.y -= boxH + 16f;

            // Line items table: {5, 45, 14, 13, 8, 15}
            float[] pct = {0.05f, 0.45f, 0.14f, 0.13f, 0.08f, 0.15f};
            float[] colW = new float[pct.length];
            for (int i = 0; i < pct.length; i++) colW[i] = p.width * pct[i];
            String[] heads = {"#", "Denumire", "Cantitate", "Preț", "TVA %", "Valoare"};
            p.drawTableHeader(heads, colW);

            for (Element line : children(root, credit ? "CreditNoteLine" : "InvoiceLine")) {
                Element qty = child(line, credit ? "CreditedQuantity" : "InvoicedQuantity"), item = child(line, "Item");
                String name = text(child(item, "Name")), description = text(child(item, "Description"));
                String[] cells = {
                        text(child(line, "ID")),
                        name + (description.isEmpty() || description.equals(name) ? "" : "\n" + description),
                        text(qty) + (qty == null ? "" : " " + qty.getAttribute("unitCode")),
                        text(child(child(line, "Price"), "PriceAmount")),
                        text(child(child(item, "ClassifiedTaxCategory"), "Percent")),
                        text(child(line, "LineExtensionAmount"))
                };
                p.drawTableRow(cells, colW, heads);
            }

            // Right-aligned totals (42% width, 55/45 split)
            p.y -= 12f;
            Element totals = child(root, "LegalMonetaryTotal");
            String[][] rows = {
                    {"Total fără TVA", text(child(totals, "TaxExclusiveAmount"))},
                    {"TVA", inv.tax()},
                    {"Total cu TVA", text(child(totals, "TaxInclusiveAmount"))},
                    {"De plată", inv.total()}
            };
            float totW = p.width * 0.42f;
            float totX = p.left + p.width - totW;
            for (String[] r : rows) {
                if (r[1] == null || r[1].isEmpty()) continue;
                boolean last = r[0].equals("De plată");
                p.ensureSpace(20f);
                if (last) p.drawRule(totX, p.y + 11f, totW, 1.5f, PdfBuilder.RULE);
                var f = last ? p.bold : p.regular;
                p.drawText(t(r[0], unicode), f, 9.5f, PdfBuilder.BLACK, totX + 4f, p.y);
                p.drawRightText(t(r[1] + " " + inv.currency(), unicode), f, 9.5f, PdfBuilder.BLACK, totX + totW - 4f, p.y);
                p.y -= 15f;
            }

            for (Element note : children(root, "Note")) p.drawParagraph(text(note), p.regular, 8f, PdfBuilder.MUTED, 10f);
            String iban = text(child(child(child(root, "PaymentMeans"), "PayeeFinancialAccount"), "ID"));
            if (!iban.isEmpty()) p.drawParagraph("Cont: " + iban, p.regular, 9.5f, PdfBuilder.BLACK, 10f);
            p.drawParagraph("PDF făcut de easyforme.ro din XML-ul facturii electronice (mesajul ANAF " + inv.id() + "); documentul oficial este XML-ul din arhiva ZIP.",
                    p.regular, 8f, PdfBuilder.MUTED, 10f);

            p.close();
            var out = new java.io.ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private record PdfLine(String text, org.apache.pdfbox.pdmodel.font.PDFont font, float size, java.awt.Color color) {
    }

    private record LoadedFont(org.apache.pdfbox.pdmodel.font.PDFont font, boolean unicode) {
    }

    private static List<PdfLine> partyLines(String label, Element party, PdfBuilder p, float maxW) throws IOException {
        List<PdfLine> out = new ArrayList<>();
        out.add(new PdfLine(t(label, p.unicode), p.regular, 8f, PdfBuilder.MUTED));
        for (String w : wrap(t(partyName(party), p.unicode), p.bold, 9.5f, maxW)) {
            out.add(new PdfLine(w, p.bold, 9.5f, PdfBuilder.BLACK));
        }
        String reg = text(child(child(party, "PartyLegalEntity"), "CompanyID"));
        String cifLine = "CIF " + partyCif(party) + (reg.isEmpty() || reg.equals(partyCif(party)) ? "" : "   ·   " + reg);
        for (String w : wrap(t(cifLine, p.unicode), p.regular, 9.5f, maxW)) {
            out.add(new PdfLine(w, p.regular, 9.5f, PdfBuilder.BLACK));
        }
        Element address = child(party, "PostalAddress");
        String where = String.join(", ", java.util.stream.Stream.of(text(child(address, "StreetName")), text(child(address, "CityName")),
                text(child(address, "CountrySubentity")), text(child(child(address, "Country"), "IdentificationCode"))).filter(x -> !x.isEmpty()).toList());
        if (!where.isEmpty()) {
            for (String w : wrap(t(where, p.unicode), p.regular, 9.5f, maxW)) {
                out.add(new PdfLine(w, p.regular, 9.5f, PdfBuilder.BLACK));
            }
        }
        return out;
    }

    private static float boxHeight(List<PdfLine> lines) {
        float h = 14f;
        for (PdfLine l : lines) h += l.size() + 3.5f;
        return h;
    }

    private static List<String> wrap(String text, org.apache.pdfbox.pdmodel.font.PDFont font, float size, float maxWidth) throws IOException {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        for (String para : text.split("\\r?\\n", -1)) {
            if (para.isEmpty()) {
                out.add("");
                continue;
            }
            StringBuilder line = new StringBuilder();
            for (String word : para.split("\\s+")) {
                if (word.isEmpty()) continue;
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (font.getStringWidth(candidate) / 1000f * size <= maxWidth) {
                    line.setLength(0);
                    line.append(candidate);
                } else {
                    if (!line.isEmpty()) {
                        out.add(line.toString());
                        line.setLength(0);
                    }
                    if (font.getStringWidth(word) / 1000f * size <= maxWidth) {
                        line.append(word);
                    } else {
                        for (int i = 0; i < word.length(); i++) {
                            char ch = word.charAt(i);
                            if (!line.isEmpty() && font.getStringWidth(line.toString() + ch) / 1000f * size > maxWidth) {
                                out.add(line.toString());
                                line.setLength(0);
                            }
                            line.append(ch);
                        }
                    }
                }
            }
            if (!line.isEmpty()) out.add(line.toString());
        }
        return out;
    }

    private static final class PdfBuilder {
        static final java.awt.Color BLACK = new java.awt.Color(20, 20, 20);
        static final java.awt.Color MUTED = new java.awt.Color(110, 110, 110);
        static final java.awt.Color HEAD = new java.awt.Color(90, 90, 90);
        static final java.awt.Color BOX = new java.awt.Color(200, 200, 200);
        static final java.awt.Color RULE = new java.awt.Color(170, 170, 170);

        final org.apache.pdfbox.pdmodel.PDDocument doc;
        final org.apache.pdfbox.pdmodel.font.PDFont regular;
        final org.apache.pdfbox.pdmodel.font.PDFont bold;
        final boolean unicode;
        final float left = 40f;
        final float bottom = 40f;
        final float width = org.apache.pdfbox.pdmodel.common.PDRectangle.A4.getWidth() - 80f;
        final float top = org.apache.pdfbox.pdmodel.common.PDRectangle.A4.getHeight() - 45f;
        float y = top;
        org.apache.pdfbox.pdmodel.PDPageContentStream cs;

        PdfBuilder(org.apache.pdfbox.pdmodel.PDDocument doc, org.apache.pdfbox.pdmodel.font.PDFont regular,
                   org.apache.pdfbox.pdmodel.font.PDFont bold, boolean unicode) throws IOException {
            this.doc = doc;
            this.regular = regular;
            this.bold = bold;
            this.unicode = unicode;
            newPage();
        }

        void newPage() throws IOException {
            close();
            var page = new org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle.A4);
            doc.addPage(page);
            cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page);
            y = top;
        }

        void ensureSpace(float needed) throws IOException {
            if (y - needed < bottom) newPage();
        }

        void drawText(String text, org.apache.pdfbox.pdmodel.font.PDFont font, float size, java.awt.Color color, float x, float baselineY) throws IOException {
            if (text == null || text.isEmpty()) return;
            cs.beginText();
            cs.setFont(font, size);
            cs.setNonStrokingColor(color);
            cs.newLineAtOffset(x, baselineY);
            cs.showText(text);
            cs.endText();
        }

        void drawRightText(String text, org.apache.pdfbox.pdmodel.font.PDFont font, float size, java.awt.Color color, float rightX, float baselineY) throws IOException {
            if (text == null || text.isEmpty()) return;
            float w = font.getStringWidth(text) / 1000f * size;
            drawText(text, font, size, color, rightX - w, baselineY);
        }

        void drawRule(float x, float lineY, float w, float thickness, java.awt.Color color) throws IOException {
            cs.setStrokingColor(color);
            cs.setLineWidth(thickness);
            cs.moveTo(x, lineY);
            cs.lineTo(x + w, lineY);
            cs.stroke();
        }

        void drawPartyBox(float x, float topY, float w, float h, List<PdfLine> lines) throws IOException {
            cs.setStrokingColor(BOX);
            cs.setLineWidth(0.75f);
            cs.addRect(x, topY - h, w, h);
            cs.stroke();
            float cy = topY - 16f;
            for (PdfLine l : lines) {
                drawText(l.text(), l.font(), l.size(), l.color(), x + 8f, cy);
                cy -= l.size() + 3.5f;
            }
        }

        void drawTableHeader(String[] heads, float[] colW) throws IOException {
            ensureSpace(24f);
            float x = left;
            for (int i = 0; i < heads.length; i++) {
                String txt = t(heads[i], unicode);
                if (i >= 2) drawRightText(txt, bold, 8f, HEAD, x + colW[i] - 4f, y);
                else drawText(txt, bold, 8f, HEAD, x + 4f, y);
                x += colW[i];
            }
            drawRule(left, y - 5f, width, 1.2f, RULE);
            y -= 19f;
        }

        void drawTableRow(String[] cells, float[] colW, String[] heads) throws IOException {
            List<List<String>> wrapped = new ArrayList<>(cells.length);
            int maxLines = 1;
            for (int i = 0; i < cells.length; i++) {
                List<String> ls = wrap(t(cells[i], unicode), regular, 9.5f, colW[i] - 8f);
                wrapped.add(ls);
                if (ls.size() > maxLines) maxLines = ls.size();
            }
            float rowH = maxLines * 12.5f + 7f;
            if (y - rowH < bottom) {
                newPage();
                drawTableHeader(heads, colW);
            }
            float x = left;
            for (int i = 0; i < cells.length; i++) {
                float cy = y;
                for (String line : wrapped.get(i)) {
                    if (i >= 2) drawRightText(line, regular, 9.5f, BLACK, x + colW[i] - 4f, cy);
                    else drawText(line, regular, 9.5f, BLACK, x + 4f, cy);
                    cy -= 12.5f;
                }
                x += colW[i];
            }
            float ruleY = y - (maxLines - 1) * 12.5f - 6f;
            drawRule(left, ruleY, width, 0.5f, RULE);
            y = ruleY - 13f;
        }

        void drawParagraph(String raw, org.apache.pdfbox.pdmodel.font.PDFont font, float size, java.awt.Color color, float spaceBefore) throws IOException {
            y -= spaceBefore;
            float lh = size + 3.5f;
            for (String line : wrap(t(raw, unicode), font, size, width)) {
                ensureSpace(lh + 4f);
                drawText(line, font, size, color, left, y);
                y -= lh;
            }
        }

        void close() throws IOException {
            if (cs != null) {
                cs.close();
                cs = null;
            }
        }
    }

    private static final String[][] FONTS = {
            {"/System/Library/Fonts/Supplemental/Arial.ttf", "/System/Library/Fonts/Supplemental/Arial Bold.ttf"},
            {"/Library/Fonts/Arial.ttf", "/Library/Fonts/Arial Bold.ttf"},
            {"C:\\Windows\\Fonts\\arial.ttf", "C:\\Windows\\Fonts\\arialbd.ttf"},
            {"/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"},
            {"/usr/share/fonts/dejavu/DejaVuSans.ttf", "/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf"},
            {"/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf"},
            {"/usr/share/fonts/liberation-sans/LiberationSans-Regular.ttf", "/usr/share/fonts/liberation-sans/LiberationSans-Bold.ttf"}};

    /**
     * A font of this computer that has the Romanian letters, embedded in the PDF (only the letters used); ANAF_PDF_FONT
     * and ANAF_PDF_FONT_BOLD name others. Without one, the PDF's built-in Helvetica is used and letters with
     * diacritics are written without them.
     */
    private static LoadedFont loadFont(org.apache.pdfbox.pdmodel.PDDocument doc, boolean bold) {
        List<String> tries = new java.util.ArrayList<>();
        String env = System.getenv(bold ? "ANAF_PDF_FONT_BOLD" : "ANAF_PDF_FONT");
        if (env != null && !env.isBlank()) tries.add(env.trim());
        for (String[] pair : FONTS) tries.add(pair[bold ? 1 : 0]);
        for (String path : tries) {
            File f = new File(path);
            if (!f.isFile()) continue;
            try {
                return new LoadedFont(org.apache.pdfbox.pdmodel.font.PDType0Font.load(doc, f), true);
            } catch (Exception ignored) {
                // not a font PDFBox can read: the next one
            }
        }
        return new LoadedFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                bold ? org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA_BOLD
                        : org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), false);
    }

    /** The text as the PDF's font can show it: unchanged with a font of the computer, without diacritics otherwise. */
    private static String t(String s, boolean unicode) {
        if (s == null) return "";
        String clean = s.replace('\t', ' ').replaceAll("[\\p{Cntrl}&&[^\\r\\n]]", "");
        if (unicode) return clean;
        String plain = java.text.Normalizer.normalize(clean, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").replace('\u00B7', '-');
        StringBuilder b = new StringBuilder(plain.length());
        for (char c : plain.toCharArray()) b.append(c < 256 ? c : '?');
        return b.toString();
    }

    // ------------------------------------------------------------------ the invoice as a page

    /** A plain, printable page of the invoice, made here from its XML (nothing is sent anywhere). */
    static String html(Invoice inv) throws Exception {
        Element root = dom(inv.xml().getBytes(StandardCharsets.UTF_8)).getDocumentElement();
        boolean credit = "CreditNote".equals(inv.kind());
        StringBuilder b = new StringBuilder("<!DOCTYPE html><html lang=\"ro\"><head><meta charset=\"utf-8\"><title>Factura " + esc(inv.number()) + "</title><style>"
                // a document: always dark text on white, whatever the system's theme (it is shown in a white frame and printed)
                + ":root{color-scheme:light}html{background:#fff}body{font:14px/1.5 system-ui,-apple-system,'Segoe UI',sans-serif;color:#1a1a1a;background:#fff;"
                + "max-width:820px;margin:0 auto;padding:1.5rem 1.5rem 2rem}h1{font-size:1.35rem;margin:0 0 .2rem;color:#111}a{color:#1565c0}"
                + "table{width:100%;border-collapse:collapse;margin-top:1.25rem}th,td{padding:.45rem .5rem;border-bottom:1px solid #ddd;text-align:left;vertical-align:top}"
                + "th{font-size:.78rem;color:#666;font-weight:600;border-bottom:2px solid #bbb;white-space:nowrap}td.n,th.n{text-align:right;white-space:nowrap}"
                + ".cols{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:1rem;margin-top:1.1rem}"
                + ".cols>div{border:1px solid #ddd;border-radius:8px;padding:.7rem .9rem;overflow-wrap:anywhere}"
                + ".muted{color:#666;font-size:.85rem}.lines{overflow-x:auto}.tot{width:auto;min-width:260px;margin:1rem 0 0 auto}.tot td{border:0;padding:.2rem .5rem}"
                + ".tot tr:last-child td{font-weight:700;border-top:2px solid #333;padding-top:.45rem}"
                + "@media print{.noprint{display:none}body{padding:0}}</style></head><body>");
        b.append("<h1>").append(credit ? "Notă de creditare " : "Factura ").append(esc(inv.number())).append("</h1>");
        b.append("<div class=\"muted\">Data emiterii ").append(esc(inv.issueDate()));
        if (!inv.dueDate().isEmpty()) b.append(" · scadentă la ").append(esc(inv.dueDate()));
        b.append(" · <a class=\"noprint\" href=\"#\" onclick=\"print();return false\">Tipărește sau salvează ca PDF</a></div>");
        b.append("<div class=\"cols\">");
        party(b, "Furnizor", child(child(root, "AccountingSupplierParty"), "Party"));
        party(b, "Cumpărător", child(child(root, "AccountingCustomerParty"), "Party"));
        b.append("</div><div class=\"lines\"><table><thead><tr><th>#</th><th>Denumire</th><th class=\"n\">Cantitate</th><th class=\"n\">Preț</th><th class=\"n\">TVA %</th><th class=\"n\">Valoare</th></tr></thead><tbody>");
        for (Element line : children(root, credit ? "CreditNoteLine" : "InvoiceLine")) {
            Element qty = child(line, credit ? "CreditedQuantity" : "InvoicedQuantity"), item = child(line, "Item");
            String name = text(child(item, "Name")), description = text(child(item, "Description"));
            b.append("<tr><td>").append(esc(text(child(line, "ID")))).append("</td><td>").append(esc(name))
                    .append(description.isEmpty() || description.equals(name) ? "" : "<div class=\"muted\">" + esc(description) + "</div>")
                    .append("</td><td class=\"n\">").append(esc(text(qty))).append(qty == null ? "" : " " + esc(qty.getAttribute("unitCode")))
                    .append("</td><td class=\"n\">").append(esc(text(child(child(line, "Price"), "PriceAmount"))))
                    .append("</td><td class=\"n\">").append(esc(text(child(child(item, "ClassifiedTaxCategory"), "Percent"))))
                    .append("</td><td class=\"n\">").append(esc(text(child(line, "LineExtensionAmount")))).append("</td></tr>");
        }
        Element totals = child(root, "LegalMonetaryTotal");
        b.append("</tbody></table></div><table class=\"tot\">");
        row(b, "Total fără TVA", text(child(totals, "TaxExclusiveAmount")), inv.currency());
        row(b, "TVA", inv.tax(), inv.currency());
        row(b, "Total cu TVA", text(child(totals, "TaxInclusiveAmount")), inv.currency());
        row(b, "De plată", inv.total(), inv.currency());
        b.append("</table>");
        for (Element note : children(root, "Note")) b.append("<p class=\"muted\">").append(esc(text(note))).append("</p>");
        Element means = child(root, "PaymentMeans");
        String iban = text(child(child(means, "PayeeFinancialAccount"), "ID"));
        if (!iban.isEmpty()) b.append("<p class=\"muted\">Cont: ").append(esc(iban)).append("</p>");
        b.append("<p class=\"muted\">Pagină făcută de easyforme.ro din XML-ul facturii electronice (mesajul ").append(esc(inv.id())).append("); documentul oficial este XML-ul.</p></body></html>");
        return b.toString();
    }

    private static void party(StringBuilder b, String title, Element party) {
        Element address = child(party, "PostalAddress");
        b.append("<div><div class=\"muted\">").append(title).append("</div><b>").append(esc(partyName(party))).append("</b><br>CIF ").append(esc(partyCif(party)));
        String reg = text(child(child(party, "PartyLegalEntity"), "CompanyID"));
        if (!reg.isEmpty() && !reg.equals(partyCif(party))) b.append(" · ").append(esc(reg));
        String line = String.join(", ", java.util.stream.Stream.of(text(child(address, "StreetName")), text(child(address, "CityName")), text(child(address, "CountrySubentity")),
                text(child(child(address, "Country"), "IdentificationCode"))).filter(s -> !s.isEmpty()).toList());
        if (!line.isEmpty()) b.append("<br>").append(esc(line));
        b.append("</div>");
    }

    private static void row(StringBuilder b, String label, String amount, String currency) {
        if (amount == null || amount.isEmpty()) return;
        b.append("<tr><td>").append(label).append("</td><td class=\"n\">").append(esc(amount)).append(" ").append(esc(currency)).append("</td></tr>");
    }

    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
