package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** The MCP server as an assistant would use it: list the tools, fill in a D212 for rent, get a helpful refusal. */
class McpServerTest {

    private static JsonObject call(String json) throws Exception {
        return (JsonObject) McpServer.dispatch(JsonParser.parse(json));
    }

    private static String text(JsonObject answer) {
        JsonObject result = answer.getJSONObject("result");
        return ((JsonObject) ((JsonArray) result.get("content")).get(0)).optString("text");
    }

    @Test
    void initializeAndListTools() throws Exception {
        JsonObject init = call("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}");
        assertEquals("2025-06-18", init.getJSONObject("result").optString("protocolVersion"));
        assertNull(McpServer.dispatch(JsonParser.parse("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")), "a notification gets no answer");
        String tools = call("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").toString();
        for (String t : new String[]{"create_c168", "create_d212_rent", "validate_xml", "create_pdf", "get_structure"}) {
            assertTrue(tools.contains("\"" + t + "\""), t);
        }
        assertTrue(call("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"nu/exista\"}").containsKey("error"));
    }

    @Test
    void d212ForRentWritesThePdf() throws Exception {
        Assumptions.assumeTrue(ValidatorBackend.available(), "AGPL validator engine not included in commercial edition");
        JsonObject a = call("""
                {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"create_d212_rent","arguments":{
                  "year":2025,"last_name":"Popescu","first_name":"Ion","cnp":"1800101410013",
                  "address":"Bucuresti Sector 1, Str. Exemplu nr. 10",
                  "rentals":[{"property_address":"Bucuresti Sector 1, Str. Exemplu nr. 12","monthly_rent":2000,"months":12}]}}}""");
        String t = text(a);
        assertEquals(Boolean.FALSE, a.getJSONObject("result").get("isError"), t);
        assertTrue(t.contains("fara erori"), t);
        assertTrue(t.contains("1.920") || t.contains("1,920"), "10% of 19,200: " + t);
        Path pdf = Path.of(t.lines().filter(l -> l.startsWith("PDF creat: ")).findFirst().orElseThrow().substring("PDF creat: ".length()));
        assertEquals("%PDF", new String(Files.readAllBytes(pdf), 0, 4, java.nio.charset.StandardCharsets.ISO_8859_1));
    }

    @Test
    void c168CorrectionWithAmendment() throws Exception {
        Assumptions.assumeTrue(ValidatorBackend.available(), "AGPL validator engine not included in commercial edition");
        java.nio.file.Path contract = java.nio.file.Files.createTempFile("act-aditional", ".pdf");
        java.nio.file.Files.writeString(contract, "%PDF-1.4 act aditional");
        JsonObject a = call("""
                {"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"create_c168","arguments":{
                  "landlord":{"last_name":"Georgescu","first_name":"Ana","cnp":"2900303120042","address":{"county_code":12,"locality":"Cluj-Napoca","street":"Str. Memorandumului","number":"7"}},
                  "contract":{"number":"14","date":"10.01.2025","start":"01.02.2025","end":"31.01.2027","monthly_rent":2500,
                    "property_address":{"county_code":12,"locality":"Cluj-Napoca","street":"Str. Horea","number":"21"}},
                  "tenants":[{"name":"Marinescu Radu","address":{"county_code":41,"locality":"Bucuresti Sector 1","street":"Str. Exemplu","number":"10"}}],
                  "contract_files":["%s"],
                  "amendment":{"number":"14/1","date":"20.06.2025","start":"01.07.2025","monthly_rent":2800},
                  "correction":true}}}""".formatted(contract.toString().replace("\\", "\\\\")));
        String t = text(a);
        assertEquals(Boolean.FALSE, a.getJSONObject("result").get("isError"), t);
        String xml = Files.readString(Path.of(t.lines().filter(l -> l.startsWith("XML: ")).findFirst().orElseThrow().substring(5)));
        assertTrue(xml.contains("d_rec=\"1\"") && xml.contains("bifa_modif=\"1\"") && xml.contains("chirie2=\"2800\""), xml);
        // Bucharest is county 40 for ANAF (a sector's 41-46 is refused after filing, I007); the sector stays in the locality
        assertTrue(xml.contains("judet_Ch=\"40\"") && xml.contains("localit_Ch=\"BUCURESTI SECTOR 1\""), xml);
    }

    @Test
    void refusalsExplainWhatIsWrong() throws Exception {
        JsonObject badCnp = call("""
                {"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"create_d212_rent","arguments":{
                  "year":2025,"last_name":"A","first_name":"B","cnp":"1800101410012","address":"x",
                  "rentals":[{"property_address":"y","monthly_rent":2000,"months":12}]}}}""");
        assertEquals(Boolean.TRUE, badCnp.getJSONObject("result").get("isError"));
        assertTrue(text(badCnp).contains("cifra de control"));

        JsonObject cass = call("""
                {"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"create_d212_rent","arguments":{
                  "year":2025,"last_name":"A","first_name":"B","cnp":"1800101410013","address":"x",
                  "rentals":[{"property_address":"y","monthly_rent":5000,"months":12}]}}}""");
        assertEquals(Boolean.TRUE, cass.getJSONObject("result").get("isError"));
        assertTrue(text(cass).contains("CASS"), "above 6 minimum wages the tool says CASS is not covered");
    }
}
