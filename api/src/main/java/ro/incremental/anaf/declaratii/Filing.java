/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Documents that go straight to ANAF's systems, not through a PDF: the e-invoice (RO e-Factura, UBL) and the
 * transport notification (RO e-Transport). Here: building and checking them, and uploading them to ANAF's TEST
 * environment with the card's certificate. Production uploads are not built: an upload there is a legal act.
 *   e-Factura test:   POST https://webserviceapl.anaf.ro/test/FCTEL/rest/upload?standard=UBL&cif=...
 *   e-Transport test: POST https://webserviceapl.anaf.ro/test/ETRANSPORT/ws/v1/upload/ETRANSP/{cif}/2
 * (ANAF's "Prezentare servicii web" for each system, read on 2026-12-08.)
 */
final class Filing {

    static final String TEST = System.getenv().getOrDefault("ANAF_TEST_URL", "https://webserviceapl.anaf.ro/test/");

    private Filing() {
    }

    static String resource(String name) {
        try (InputStream in = Filing.class.getResourceAsStream("/etransport/" + name)) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ e-Transport

    /** null when the XML follows ANAF's schema (v2), else the schema's complaints, one per line. */
    static String etransportProblems(String xml) {
        List<String> problems = new ArrayList<>();
        try {
            javax.xml.validation.SchemaFactory f = javax.xml.validation.SchemaFactory.newInstance(javax.xml.XMLConstants.W3C_XML_SCHEMA_NS_URI);
            f.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            javax.xml.validation.Validator v = f.newSchema(new javax.xml.transform.stream.StreamSource(new StringReader(resource("schema_ETR_v2_20230126.xsd")))).newValidator();
            v.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            v.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            v.setErrorHandler(new org.xml.sax.ErrorHandler() {
                public void warning(org.xml.sax.SAXParseException e) { }
                public void error(org.xml.sax.SAXParseException e) { problems.add("linia " + e.getLineNumber() + ": " + e.getMessage()); }
                public void fatalError(org.xml.sax.SAXParseException e) { problems.add("linia " + e.getLineNumber() + ": " + e.getMessage()); }
            });
            v.validate(new javax.xml.transform.stream.StreamSource(new StringReader(xml)));
        } catch (Exception e) {
            if (problems.isEmpty()) problems.add(String.valueOf(e.getMessage()));
        }
        return problems.isEmpty() ? null : String.join("\n", problems.size() > 30 ? problems.subList(0, 30) : problems);
    }

    // ------------------------------------------------------------------ e-Factura

    /**
     * A UBL invoice in ANAF's CIUS-RO form from plain facts. Amounts: line value = quantity x price, rounded to two
     * decimals; VAT per rate on the sum of its lines. Returns the XML; totals go into "summary".
     */
    static String invoiceXml(JsonObject a, Map<String, String> summary) {
        String currency = or(a.optString("currency"), "RON");
        JsonObject supplier = object(a, "supplier"), customer = object(a, "customer");
        if (!(a.get("lines") instanceof JsonArray lines) || lines.isEmpty()) throw new IllegalArgumentException("Lipsesc liniile facturii ('lines')");
        StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<Invoice xmlns=\"urn:oasis:names:specification:ubl:schema:xsd:Invoice-2\" xmlns:cac=\"urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2\" "
                + "xmlns:cbc=\"urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2\">\n");
        tag(x, 1, "cbc:CustomizationID", "urn:cen.eu:en16931:2017#compliant#urn:efactura.mfinante.ro:CIUS-RO:1.0.1");
        tag(x, 1, "cbc:ID", need(a, "number"));
        tag(x, 1, "cbc:IssueDate", isoDate(need(a, "issue_date")));
        if (!a.optString("due_date").isBlank()) tag(x, 1, "cbc:DueDate", isoDate(a.optString("due_date")));
        tag(x, 1, "cbc:InvoiceTypeCode", or(a.optString("type_code"), "380"));
        if (!a.optString("note").isBlank()) tag(x, 1, "cbc:Note", a.optString("note"));
        tag(x, 1, "cbc:DocumentCurrencyCode", currency);
        party(x, "cac:AccountingSupplierParty", supplier);
        party(x, "cac:AccountingCustomerParty", customer);
        if (!a.optString("iban").isBlank()) {
            x.append("  <cac:PaymentMeans>\n");
            tag(x, 2, "cbc:PaymentMeansCode", "31");
            x.append("    <cac:PayeeFinancialAccount>\n");
            tag(x, 3, "cbc:ID", a.optString("iban").replace(" ", ""));
            x.append("    </cac:PayeeFinancialAccount>\n  </cac:PaymentMeans>\n");
        }
        Map<BigDecimal, BigDecimal> byRate = new LinkedHashMap<>();
        StringBuilder body = new StringBuilder();
        BigDecimal net = BigDecimal.ZERO;
        int n = 0;
        for (Object l : lines) {
            if (!(l instanceof JsonObject line)) continue;
            BigDecimal qty = number(line, "quantity"), price = number(line, "price"), rate = line.get("vat_percent") == null ? new BigDecimal("21") : number(line, "vat_percent");
            BigDecimal value = qty.multiply(price).setScale(2, RoundingMode.HALF_UP);
            net = net.add(value);
            byRate.merge(rate.stripTrailingZeros(), value, BigDecimal::add);
            body.append("  <cac:InvoiceLine>\n");
            tag(body, 2, "cbc:ID", String.valueOf(++n));
            body.append("    <cbc:InvoicedQuantity unitCode=\"").append(esc(or(line.optString("unit"), "H87"))).append("\">").append(qty.toPlainString()).append("</cbc:InvoicedQuantity>\n");
            amount(body, 2, "cbc:LineExtensionAmount", value, currency);
            body.append("    <cac:Item>\n");
            tag(body, 3, "cbc:Name", need(line, "name"));
            body.append("      <cac:ClassifiedTaxCategory>\n");
            tag(body, 4, "cbc:ID", category(rate, line));
            tag(body, 4, "cbc:Percent", rate.setScale(2, RoundingMode.HALF_UP).toPlainString());
            body.append("        <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n      </cac:ClassifiedTaxCategory>\n    </cac:Item>\n    <cac:Price>\n");
            amount(body, 3, "cbc:PriceAmount", price, currency);
            body.append("    </cac:Price>\n  </cac:InvoiceLine>\n");
        }
        BigDecimal tax = BigDecimal.ZERO;
        StringBuilder subtotals = new StringBuilder();
        for (Map.Entry<BigDecimal, BigDecimal> e : byRate.entrySet()) {
            BigDecimal t = e.getValue().multiply(e.getKey()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            tax = tax.add(t);
            subtotals.append("    <cac:TaxSubtotal>\n");
            amount(subtotals, 3, "cbc:TaxableAmount", e.getValue(), currency);
            amount(subtotals, 3, "cbc:TaxAmount", t, currency);
            subtotals.append("      <cac:TaxCategory>\n");
            tag(subtotals, 4, "cbc:ID", e.getKey().signum() == 0 ? "Z" : "S");
            tag(subtotals, 4, "cbc:Percent", e.getKey().setScale(2, RoundingMode.HALF_UP).toPlainString());
            subtotals.append("        <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n      </cac:TaxCategory>\n    </cac:TaxSubtotal>\n");
        }
        x.append("  <cac:TaxTotal>\n");
        amount(x, 2, "cbc:TaxAmount", tax, currency);
        x.append(subtotals).append("  </cac:TaxTotal>\n  <cac:LegalMonetaryTotal>\n");
        amount(x, 2, "cbc:LineExtensionAmount", net, currency);
        amount(x, 2, "cbc:TaxExclusiveAmount", net, currency);
        amount(x, 2, "cbc:TaxInclusiveAmount", net.add(tax), currency);
        amount(x, 2, "cbc:PayableAmount", net.add(tax), currency);
        x.append("  </cac:LegalMonetaryTotal>\n").append(body).append("</Invoice>\n");
        summary.put("net", net.toPlainString());
        summary.put("tax", tax.toPlainString());
        summary.put("total", net.add(tax).toPlainString());
        summary.put("currency", currency);
        return x.toString();
    }

    private static String category(BigDecimal rate, JsonObject line) {
        String c = line.optString("vat_category");
        return !c.isBlank() ? c : rate.signum() == 0 ? "Z" : "S";
    }

    private static void party(StringBuilder x, String element, JsonObject p) {
        String cif = need(p, "cif").trim().toUpperCase(java.util.Locale.ROOT).replace(" ", "");
        boolean vat = cif.startsWith("RO");
        x.append("  <").append(element).append(">\n    <cac:Party>\n      <cac:PostalAddress>\n");
        tag(x, 4, "cbc:StreetName", need(p, "street"));
        tag(x, 4, "cbc:CityName", need(p, "city"));
        tag(x, 4, "cbc:CountrySubentity", need(p, "county"));
        x.append("        <cac:Country><cbc:IdentificationCode>").append(esc(or(p.optString("country"), "RO"))).append("</cbc:IdentificationCode></cac:Country>\n      </cac:PostalAddress>\n");
        if (vat) {
            x.append("      <cac:PartyTaxScheme>\n");
            tag(x, 4, "cbc:CompanyID", cif);
            x.append("        <cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme>\n      </cac:PartyTaxScheme>\n");
        }
        x.append("      <cac:PartyLegalEntity>\n");
        tag(x, 4, "cbc:RegistrationName", need(p, "name"));
        tag(x, 4, "cbc:CompanyID", vat ? or(p.optString("registration"), cif.substring(2)) : cif);
        x.append("      </cac:PartyLegalEntity>\n    </cac:Party>\n  </").append(element).append(">\n");
    }

    private static void tag(StringBuilder x, int depth, String name, String value) {
        x.append("  ".repeat(depth)).append('<').append(name).append('>').append(esc(value)).append("</").append(name).append(">\n");
    }

    private static void amount(StringBuilder x, int depth, String name, BigDecimal v, String currency) {
        x.append("  ".repeat(depth)).append('<').append(name).append(" currencyID=\"").append(esc(currency)).append("\">")
                .append(name.equals("cbc:PriceAmount") ? v.toPlainString() : v.setScale(2, RoundingMode.HALF_UP).toPlainString()).append("</").append(name).append(">\n");
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String or(String s, String fallback) {
        return s == null || s.isBlank() || s.equals("null") ? fallback : s.trim();
    }

    private static String need(JsonObject o, String key) {
        String v = o.optString(key).trim();
        if (v.isEmpty() || v.equals("null")) throw new IllegalArgumentException("Lipseste '" + key + "'");
        return v;
    }

    private static JsonObject object(JsonObject a, String key) {
        if (a.get(key) instanceof JsonObject o) return o;
        throw new IllegalArgumentException("Lipseste '" + key + "'");
    }

    private static BigDecimal number(JsonObject o, String key) {
        try {
            return new BigDecimal(need(o, key).replace(",", "."));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + key + "' trebuie sa fie un numar");
        }
    }

    /** zz.ll.aaaa or aaaa-ll-zz as aaaa-ll-zz. */
    private static String isoDate(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,2})[./](\\d{1,2})[./](\\d{4})").matcher(s.trim());
        if (m.matches()) return m.group(3) + "-" + (m.group(2).length() == 1 ? "0" : "") + m.group(2) + "-" + (m.group(1).length() == 1 ? "0" : "") + m.group(1);
        if (!s.trim().matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException("Data trebuie sa fie zz.ll.aaaa sau aaaa-ll-zz: " + s);
        return s.trim();
    }

    // ------------------------------------------------------------------ ANAF's test environment, with the card

    /** Uploads to ANAF's TEST environment and returns ANAF's answer as text. kind: efactura or etransport. */
    static String testUpload(String kind, String cif, String xml) throws Exception {
        if (!cif.matches("\\d{2,13}")) throw new IllegalArgumentException("CIF-ul este numeric, fara RO");
        String url;
        String type;
        if (kind.equals("efactura")) {
            url = TEST + "FCTEL/rest/upload?standard=UBL&cif=" + cif;
            type = "text/plain";
        } else if (kind.equals("etransport")) {
            String bad = etransportProblems(xml);
            if (bad != null) throw new IllegalArgumentException("XML-ul nu respecta schema e-Transport:\n" + bad);
            url = TEST + "ETRANSPORT/ws/v1/upload/ETRANSP/" + cif + "/2";
            type = "application/xml";
        } else throw new IllegalArgumentException("kind: efactura sau etransport");
        return withCard(http -> http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofString(xml, StandardCharsets.UTF_8)).build(), HttpResponse.BodyHandlers.ofString()));
    }

    /** The state of a test upload by ANAF's id_incarcare. */
    static String testStatus(String kind, String id) throws Exception {
        if (!id.matches("\\d{1,20}")) throw new IllegalArgumentException("id_incarcare este numeric");
        String url = kind.equals("efactura") ? TEST + "FCTEL/rest/stareMesaj?id_incarcare=" + id
                : kind.equals("etransport") ? TEST + "ETRANSPORT/ws/v1/stareMesaj/" + id : null;
        if (url == null) throw new IllegalArgumentException("kind: efactura sau etransport");
        return withCard(http -> http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET().build(), HttpResponse.BodyHandlers.ofString()));
    }

    interface Call {
        HttpResponse<String> with(HttpClient http) throws Exception;
    }

    /** One call with the card's certificate: opens the session with the PIN file if none is open, and closes what it opened. */
    private static String withCard(Call call) throws Exception {
        SpvSession session = SpvSession.get();
        boolean opened = !session.isOpen();
        if (opened && !session.openForSync(false)) throw new IllegalStateException("Sesiunea cu cardul nu s-a deschis: " + session.closedReason());
        session.hold(true);
        try {
            HttpClient http = session.client();
            if (http == null) throw new IllegalStateException("Sesiunea cu cardul s-a inchis");
            HttpResponse<String> res = call.with(http);
            String body = res.body() == null ? "" : res.body().trim();
            return "ANAF (test) a raspuns " + res.statusCode() + ":\n" + (body.length() > 4000 ? body.substring(0, 4000) : body);
        } finally {
            session.hold(false);
            if (opened) session.close("call_done");
        }
    }
}
