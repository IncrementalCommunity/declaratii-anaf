package ro.incremental.anaf.declaratii;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.File;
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
                   String customerName, String customerCif, String currency, String total, String tax, String xml) {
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
            if (withXml) o.put("xml", xml);
            return o;
        }
    }

    private Invoices() {
    }

    /** The invoice inside an archived e-Factura ZIP; null when the ZIP holds something else (an error report). */
    static Invoice read(String id, File zip) {
        try (ZipFile z = new ZipFile(zip)) {
            for (ZipEntry e : java.util.Collections.list(z.entries())) {
                String name = e.getName().toLowerCase(java.util.Locale.ROOT);
                if (!name.endsWith(".xml") || name.startsWith("semnatura")) continue;
                byte[] bytes = z.getInputStream(e).readAllBytes();
                Invoice inv = parse(id, bytes);
                if (inv != null) return inv;
            }
        } catch (Exception ignored) {
            // not a readable ZIP: the file stays in the archive as it came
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
                text(child(child(root, "TaxTotal"), "TaxAmount")), new String(xml, StandardCharsets.UTF_8));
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

    /** Invoices for archived e-Factura ZIPs that have none yet (archived before this existed, or by an older version). */
    static int backfill() {
        int added = 0;
        try {
            Archive.Store store = Archive.store();
            for (int offset = 0; ; offset += 200) {
                Archive.Page page = store.list("efactura", null, null, null, offset, 200);
                for (Archive.Message m : page.items()) {
                    if (store.invoice(m.id()) != null) continue;
                    File f = Archive.file(m);
                    Invoice inv = f == null ? null : read(m.id(), f);
                    if (inv != null) {
                        store.addInvoice(inv);
                        added++;
                    }
                }
                if (page.items().size() < 200) break;
            }
        } catch (Exception ignored) {
        }
        return added;
    }

    // ------------------------------------------------------------------ the invoice as a page

    /** A plain, printable page of the invoice, made here from its XML (nothing is sent anywhere). */
    static String html(Invoice inv) throws Exception {
        Element root = dom(inv.xml().getBytes(StandardCharsets.UTF_8)).getDocumentElement();
        boolean credit = "CreditNote".equals(inv.kind());
        StringBuilder b = new StringBuilder("<!DOCTYPE html><html lang=\"ro\"><head><meta charset=\"utf-8\"><title>Factura " + esc(inv.number()) + "</title><style>"
                + ":root{color-scheme:light dark}body{font:14px/1.45 system-ui,-apple-system,'Segoe UI',sans-serif;max-width:900px;margin:1.5rem auto;padding:0 1rem}"
                + "h1{font-size:1.3rem;margin:0}table{width:100%;border-collapse:collapse;margin-top:1rem}th,td{padding:.35rem .5rem;border-bottom:1px solid #8884;text-align:left;vertical-align:top}"
                + "th{font-size:.8rem;color:#888;font-weight:500}td.n,th.n{text-align:right;white-space:nowrap}.cols{display:grid;grid-template-columns:1fr 1fr;gap:1.5rem;margin-top:1rem}"
                + ".muted{color:#888;font-size:.85rem}.tot td{border:0}.tot tr:last-child td{font-weight:600;border-top:2px solid #8888}@media print{.noprint{display:none}}</style></head><body>");
        b.append("<h1>").append(credit ? "Notă de creditare " : "Factura ").append(esc(inv.number())).append("</h1>");
        b.append("<div class=\"muted\">Data emiterii ").append(esc(inv.issueDate()));
        if (!inv.dueDate().isEmpty()) b.append(" · scadentă la ").append(esc(inv.dueDate()));
        b.append(" · <a class=\"noprint\" href=\"#\" onclick=\"print();return false\">Tipărește sau salvează ca PDF</a></div>");
        b.append("<div class=\"cols\">");
        party(b, "Furnizor", child(child(root, "AccountingSupplierParty"), "Party"));
        party(b, "Cumpărător", child(child(root, "AccountingCustomerParty"), "Party"));
        b.append("</div><table><thead><tr><th>#</th><th>Denumire</th><th class=\"n\">Cantitate</th><th class=\"n\">Preț</th><th class=\"n\">TVA %</th><th class=\"n\">Valoare</th></tr></thead><tbody>");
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
        b.append("</tbody></table><table class=\"tot\" style=\"width:auto;margin-left:auto\">");
        row(b, "Total fără TVA", text(child(totals, "TaxExclusiveAmount")), inv.currency());
        row(b, "TVA", inv.tax(), inv.currency());
        row(b, "Total cu TVA", text(child(totals, "TaxInclusiveAmount")), inv.currency());
        row(b, "De plată", inv.total(), inv.currency());
        b.append("</table>");
        for (Element note : children(root, "Note")) b.append("<p class=\"muted\">").append(esc(text(note))).append("</p>");
        Element means = child(root, "PaymentMeans");
        String iban = text(child(child(means, "PayeeFinancialAccount"), "ID"));
        if (!iban.isEmpty()) b.append("<p class=\"muted\">Cont: ").append(esc(iban)).append("</p>");
        b.append("<p class=\"muted\">Pagină făcută de ANAF Interactive din XML-ul facturii electronice (mesajul ").append(esc(inv.id())).append("); documentul oficial este XML-ul.</p></body></html>");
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
