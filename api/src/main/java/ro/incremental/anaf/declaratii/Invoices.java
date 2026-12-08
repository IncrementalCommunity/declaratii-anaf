package ro.incremental.anaf.declaratii;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.File;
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

    /** Moves an e-invoice archived before the folders existed (ZIP and PDF) to its folder and records the new place. */
    private static Archive.Message placed(Archive.Store store, Archive.Message m) throws Exception {
        if (m.file() == null || m.file().isBlank()) return m;
        String ext = m.file().substring(m.file().lastIndexOf('.'));
        String want = Archive.relative("efactura", m.cif(), folder(m.tip()), m.createdAt(), m.id());
        if (m.file().equals(want + ext)) return m;
        File from = new File(Archive.dir(), m.file()), to = new File(Archive.dir(), want + ext);
        if (!from.isFile()) return m;
        java.nio.file.Files.createDirectories(to.getParentFile().toPath());
        java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        File pdf = new File(from.getPath().replaceFirst("\\.[A-Za-z0-9]+$", "") + ".pdf");
        if (pdf.isFile()) java.nio.file.Files.move(pdf.toPath(), new File(Archive.dir(), want + ".pdf").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Archive.Message moved = new Archive.Message(m.source(), m.id(), m.cif(), m.tip(), m.detalii(), m.dataCreare(), m.createdAt(), m.idSolicitare(), want + ext,
                m.contentType(), m.sha256(), m.size(), m.downloadedAt());
        store.remove(m.source(), m.id());
        store.add(moved);
        // the month and tax code folders left empty go
        for (File d = from.getParentFile(); d != null && !d.equals(Archive.dir()) && d.isDirectory() && d.list() != null && d.list().length == 0; d = d.getParentFile()) d.delete();
        return moved;
    }

    /** Invoices for archived e-Factura ZIPs that have none yet (archived before this existed, or by an older version). */
    static int backfill() {
        int added = 0;
        try {
            Archive.Store store = Archive.store();
            for (int offset = 0; ; offset += 200) {
                Archive.Page page = store.list("efactura", null, null, null, offset, 200);
                for (Archive.Message old : page.items()) {
                    Archive.Message m = placed(store, old);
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

    /** The invoice as a one-document PDF, made here from its XML with ANAF's iText (nothing is sent anywhere). */
    static byte[] pdf(Invoice inv) throws Exception {
        Element root = dom(inv.xml().getBytes(StandardCharsets.UTF_8)).getDocumentElement();
        boolean credit = "CreditNote".equals(inv.kind());
        com.itextpdf.text.pdf.BaseFont base = font(false), bold = font(true);
        com.itextpdf.text.Font normal = new com.itextpdf.text.Font(base, 9.5f), strong = new com.itextpdf.text.Font(bold, 9.5f),
                title = new com.itextpdf.text.Font(bold, 16), small = new com.itextpdf.text.Font(base, 8, com.itextpdf.text.Font.NORMAL, new com.itextpdf.text.BaseColor(110, 110, 110)),
                head = new com.itextpdf.text.Font(bold, 8, com.itextpdf.text.Font.NORMAL, new com.itextpdf.text.BaseColor(90, 90, 90));
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        com.itextpdf.text.Document doc = new com.itextpdf.text.Document(com.itextpdf.text.PageSize.A4, 40, 40, 40, 40);
        com.itextpdf.text.pdf.PdfWriter.getInstance(doc, out);
        doc.addTitle((credit ? "Nota de creditare " : "Factura ") + inv.number());
        doc.open();
        doc.add(new com.itextpdf.text.Paragraph(t((credit ? "Notă de creditare " : "Factura ") + inv.number()), title));
        doc.add(new com.itextpdf.text.Paragraph(t("Data emiterii " + inv.issueDate() + (inv.dueDate().isEmpty() ? "" : "   ·   scadentă la " + inv.dueDate())), small));

        com.itextpdf.text.pdf.PdfPTable parties = new com.itextpdf.text.pdf.PdfPTable(2);
        parties.setWidthPercentage(100);
        parties.setSpacingBefore(14);
        parties.addCell(partyCell("Furnizor", child(child(root, "AccountingSupplierParty"), "Party"), small, strong, normal));
        parties.addCell(partyCell("Cumpărător", child(child(root, "AccountingCustomerParty"), "Party"), small, strong, normal));
        doc.add(parties);

        com.itextpdf.text.pdf.PdfPTable lines = new com.itextpdf.text.pdf.PdfPTable(new float[]{5, 45, 14, 13, 8, 15});
        lines.setWidthPercentage(100);
        lines.setSpacingBefore(16);
        lines.setHeaderRows(1);
        String[] heads = {"#", "Denumire", "Cantitate", "Preț", "TVA %", "Valoare"};
        for (int i = 0; i < heads.length; i++) lines.addCell(cell(heads[i], head, i >= 2, 1.2f));
        for (Element line : children(root, credit ? "CreditNoteLine" : "InvoiceLine")) {
            Element qty = child(line, credit ? "CreditedQuantity" : "InvoicedQuantity"), item = child(line, "Item");
            String name = text(child(item, "Name")), description = text(child(item, "Description"));
            lines.addCell(cell(text(child(line, "ID")), normal, false, 0.5f));
            lines.addCell(cell(name + (description.isEmpty() || description.equals(name) ? "" : "\n" + description), normal, false, 0.5f));
            lines.addCell(cell(text(qty) + (qty == null ? "" : " " + qty.getAttribute("unitCode")), normal, true, 0.5f));
            lines.addCell(cell(text(child(child(line, "Price"), "PriceAmount")), normal, true, 0.5f));
            lines.addCell(cell(text(child(child(item, "ClassifiedTaxCategory"), "Percent")), normal, true, 0.5f));
            lines.addCell(cell(text(child(line, "LineExtensionAmount")), normal, true, 0.5f));
        }
        doc.add(lines);

        Element totals = child(root, "LegalMonetaryTotal");
        com.itextpdf.text.pdf.PdfPTable sum = new com.itextpdf.text.pdf.PdfPTable(new float[]{55, 45});
        sum.setWidthPercentage(42);
        sum.setHorizontalAlignment(com.itextpdf.text.Element.ALIGN_RIGHT);
        sum.setSpacingBefore(12);
        String[][] rows = {{"Total fără TVA", text(child(totals, "TaxExclusiveAmount"))}, {"TVA", inv.tax()}, {"Total cu TVA", text(child(totals, "TaxInclusiveAmount"))}, {"De plată", inv.total()}};
        for (String[] r : rows) {
            if (r[1] == null || r[1].isEmpty()) continue;
            boolean last = r[0].equals("De plată");
            sum.addCell(cell(r[0], last ? strong : normal, false, last ? -1.5f : 0));
            sum.addCell(cell(r[1] + " " + inv.currency(), last ? strong : normal, true, last ? -1.5f : 0));
        }
        doc.add(sum);

        for (Element note : children(root, "Note")) doc.add(spaced(new com.itextpdf.text.Paragraph(t(text(note)), small)));
        String iban = text(child(child(child(root, "PaymentMeans"), "PayeeFinancialAccount"), "ID"));
        if (!iban.isEmpty()) doc.add(spaced(new com.itextpdf.text.Paragraph(t("Cont: " + iban), normal)));
        doc.add(spaced(new com.itextpdf.text.Paragraph(t("PDF făcut de easyforme din XML-ul facturii electronice (mesajul ANAF " + inv.id() + "); documentul oficial este XML-ul din arhiva ZIP."), small)));
        doc.close();
        return out.toByteArray();
    }

    private static com.itextpdf.text.Paragraph spaced(com.itextpdf.text.Paragraph p) {
        p.setSpacingBefore(10);
        return p;
    }

    private static com.itextpdf.text.pdf.PdfPCell partyCell(String label, Element party, com.itextpdf.text.Font small, com.itextpdf.text.Font strong, com.itextpdf.text.Font normal) {
        Element address = child(party, "PostalAddress");
        com.itextpdf.text.pdf.PdfPCell c = new com.itextpdf.text.pdf.PdfPCell();
        c.setBorderColor(new com.itextpdf.text.BaseColor(200, 200, 200));
        c.setPadding(8);
        c.addElement(new com.itextpdf.text.Paragraph(t(label), small));
        c.addElement(new com.itextpdf.text.Paragraph(t(partyName(party)), strong));
        String reg = text(child(child(party, "PartyLegalEntity"), "CompanyID"));
        c.addElement(new com.itextpdf.text.Paragraph(t("CIF " + partyCif(party) + (reg.isEmpty() || reg.equals(partyCif(party)) ? "" : "   ·   " + reg)), normal));
        String where = String.join(", ", java.util.stream.Stream.of(text(child(address, "StreetName")), text(child(address, "CityName")), text(child(address, "CountrySubentity")),
                text(child(child(address, "Country"), "IdentificationCode"))).filter(x -> !x.isEmpty()).toList());
        if (!where.isEmpty()) c.addElement(new com.itextpdf.text.Paragraph(t(where), normal));
        return c;
    }

    /** A cell with only a bottom line (negative: a top line of that width instead, for the last total). */
    private static com.itextpdf.text.pdf.PdfPCell cell(String text, com.itextpdf.text.Font font, boolean right, float line) {
        com.itextpdf.text.pdf.PdfPCell c = new com.itextpdf.text.pdf.PdfPCell(new com.itextpdf.text.Phrase(t(text), font));
        c.setBorder(line == 0 ? com.itextpdf.text.Rectangle.NO_BORDER : line < 0 ? com.itextpdf.text.Rectangle.TOP : com.itextpdf.text.Rectangle.BOTTOM);
        c.setBorderWidth(Math.abs(line));
        c.setBorderColor(new com.itextpdf.text.BaseColor(170, 170, 170));
        c.setPadding(4);
        c.setPaddingBottom(5);
        if (right) c.setHorizontalAlignment(com.itextpdf.text.Element.ALIGN_RIGHT);
        return c;
    }

    private static final String[][] FONTS = {
            {"/System/Library/Fonts/Supplemental/Arial.ttf", "/System/Library/Fonts/Supplemental/Arial Bold.ttf"},
            {"/Library/Fonts/Arial.ttf", "/Library/Fonts/Arial Bold.ttf"},
            {"C:\\Windows\\Fonts\\arial.ttf", "C:\\Windows\\Fonts\\arialbd.ttf"},
            {"/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"},
            {"/usr/share/fonts/dejavu/DejaVuSans.ttf", "/usr/share/fonts/dejavu/DejaVuSans-Bold.ttf"},
            {"/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf"},
            {"/usr/share/fonts/liberation-sans/LiberationSans-Regular.ttf", "/usr/share/fonts/liberation-sans/LiberationSans-Bold.ttf"}};
    private static volatile boolean unicode;

    /**
     * A font of this computer that has the Romanian letters, embedded in the PDF (only the letters used); ANAF_PDF_FONT
     * and ANAF_PDF_FONT_BOLD name others. Without one, the PDF's built-in Helvetica is used and letters with
     * diacritics are written without them.
     */
    private static com.itextpdf.text.pdf.BaseFont font(boolean bold) throws Exception {
        List<String> tries = new java.util.ArrayList<>();
        String env = System.getenv(bold ? "ANAF_PDF_FONT_BOLD" : "ANAF_PDF_FONT");
        if (env != null && !env.isBlank()) tries.add(env.trim());
        for (String[] pair : FONTS) tries.add(pair[bold ? 1 : 0]);
        for (String path : tries) {
            if (!new File(path).isFile()) continue;
            try {
                com.itextpdf.text.pdf.BaseFont f = com.itextpdf.text.pdf.BaseFont.createFont(path, com.itextpdf.text.pdf.BaseFont.IDENTITY_H, true);
                unicode = true;
                return f;
            } catch (Exception ignored) {
                // not a font iText can read: the next one
            }
        }
        unicode = false;
        return com.itextpdf.text.pdf.BaseFont.createFont(bold ? com.itextpdf.text.pdf.BaseFont.HELVETICA_BOLD : com.itextpdf.text.pdf.BaseFont.HELVETICA, "Cp1252", false);
    }

    /** The text as the PDF's font can show it: unchanged with a font of the computer, without diacritics otherwise. */
    private static String t(String s) {
        if (s == null) return "";
        if (unicode) return s;
        String plain = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").replace('\u00B7', '-');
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
        b.append("<p class=\"muted\">Pagină făcută de easyforme din XML-ul facturii electronice (mesajul ").append(esc(inv.id())).append("); documentul oficial este XML-ul.</p></body></html>");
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
