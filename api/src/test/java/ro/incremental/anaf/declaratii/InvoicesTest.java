package ro.incremental.anaf.declaratii;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

class InvoicesTest {

    private static String sampleInvoiceXml(int lineCount) {
        StringBuilder lines = new StringBuilder();
        for (int i = 1; i <= lineCount; i++) {
            lines.append("""
                    <cac:InvoiceLine>
                      <cbc:ID>%d</cbc:ID>
                      <cbc:InvoicedQuantity unitCode="HUR">2</cbc:InvoicedQuantity>
                      <cbc:LineExtensionAmount currencyID="RON">200.00</cbc:LineExtensionAmount>
                      <cac:Item>
                        <cbc:Description>Consultanță tehnică și integrare sisteme fiscale #%d</cbc:Description>
                        <cbc:Name>Servicii consultanță %d</cbc:Name>
                        <cac:ClassifiedTaxCategory>
                          <cbc:Percent>19</cbc:Percent>
                        </cac:ClassifiedTaxCategory>
                      </cac:Item>
                      <cac:Price>
                        <cbc:PriceAmount currencyID="RON">100.00</cbc:PriceAmount>
                      </cac:Price>
                    </cac:InvoiceLine>
                    """.formatted(i, i, i));
        }
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Invoice xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2"
                         xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2"
                         xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2">
                  <cbc:ID>FAC-2026-001</cbc:ID>
                  <cbc:IssueDate>2026-12-10</cbc:IssueDate>
                  <cbc:DueDate>2026-12-25</cbc:DueDate>
                  <cbc:DocumentCurrencyCode>RON</cbc:DocumentCurrencyCode>
                  <cbc:Note>Plată prin transfer bancar.</cbc:Note>
                  <cac:AccountingSupplierParty>
                    <cac:Party>
                      <cac:PartyName><cbc:Name>Ștefan Consulting SRL</cbc:Name></cac:PartyName>
                      <cac:PostalAddress>
                        <cbc:StreetName>Str. Învățătorilor 12</cbc:StreetName>
                        <cbc:CityName>București</cbc:CityName>
                        <cbc:CountrySubentity>RO-B</cbc:CountrySubentity>
                        <cac:Country><cbc:IdentificationCode>RO</cbc:IdentificationCode></cac:Country>
                      </cac:PostalAddress>
                      <cac:PartyTaxScheme><cbc:CompanyID>RO12345678</cbc:CompanyID></cac:PartyTaxScheme>
                      <cac:PartyLegalEntity><cbc:RegistrationName>Ștefan Consulting SRL</cbc:RegistrationName><cbc:CompanyID>J40/100/2020</cbc:CompanyID></cac:PartyLegalEntity>
                    </cac:Party>
                  </cac:AccountingSupplierParty>
                  <cac:AccountingCustomerParty>
                    <cac:Party>
                      <cac:PartyName><cbc:Name>Țară Nouă SA</cbc:Name></cac:PartyName>
                      <cac:PostalAddress>
                        <cbc:StreetName>Bd. Unirii 5</cbc:StreetName>
                        <cbc:CityName>Cluj-Napoca</cbc:CityName>
                        <cac:Country><cbc:IdentificationCode>RO</cbc:IdentificationCode></cac:Country>
                      </cac:PostalAddress>
                      <cac:PartyTaxScheme><cbc:CompanyID>RO87654321</cbc:CompanyID></cac:PartyTaxScheme>
                    </cac:Party>
                  </cac:AccountingCustomerParty>
                  <cac:PaymentMeans>
                    <cac:PayeeFinancialAccount><cbc:ID>RO49AAAA1B31007593840000</cbc:ID></cac:PayeeFinancialAccount>
                  </cac:PaymentMeans>
                  <cac:TaxTotal><cbc:TaxAmount currencyID="RON">38.00</cbc:TaxAmount></cac:TaxTotal>
                  <cac:LegalMonetaryTotal>
                    <cbc:TaxExclusiveAmount currencyID="RON">200.00</cbc:TaxExclusiveAmount>
                    <cbc:TaxInclusiveAmount currencyID="RON">238.00</cbc:TaxInclusiveAmount>
                    <cbc:PayableAmount currencyID="RON">238.00</cbc:PayableAmount>
                  </cac:LegalMonetaryTotal>
                %s
                </Invoice>
                """.formatted(lines);
    }

    @Test
    void rendersSinglePageInvoicePdfWithPdfBox() throws Exception {
        Invoices.Invoice inv = Invoices.parse("msg-101", sampleInvoiceXml(1).getBytes(StandardCharsets.UTF_8));
        byte[] pdf = Invoices.pdf(inv);
        assertTrue(new String(pdf, 0, 5, StandardCharsets.US_ASCII).startsWith("%PDF-"));
        try (var doc = Loader.loadPDF(pdf)) {
            assertTrue(doc.getNumberOfPages() >= 1);
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("FAC-2026-001"), text);
            assertTrue(text.contains("RO12345678"), text);
            assertTrue(text.contains("RO87654321"), text);
            assertTrue(text.contains("238.00 RON"), text);
            assertTrue(text.contains("RO49AAAA1B31007593840000"), text);
        }
    }

    @Test
    void paginatesMultiLineInvoiceCleanly() throws Exception {
        Invoices.Invoice inv = Invoices.parse("msg-102", sampleInvoiceXml(40).getBytes(StandardCharsets.UTF_8));
        byte[] pdf = Invoices.pdf(inv);
        try (var doc = Loader.loadPDF(pdf)) {
            assertTrue(doc.getNumberOfPages() > 1, "40 line items should span multiple pages");
            String text = new PDFTextStripper().getText(doc);
            assertTrue(text.contains("40"));
            assertTrue(text.contains("238.00 RON"));
        }
    }
}
