package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** A tool call relayed to the tray app carries its input files, and they arrive under the names the tool expects. */
class McpRelayTest {

    @Test
    void inputFilesTravelInsideTheCall() throws Exception {
        Path dir = Files.createTempDirectory("relay");
        Path contract = Files.write(dir.resolve("contract.pdf"), "%PDF contract".getBytes());
        Path photo = Files.write(dir.resolve("pagina2.jpg"), new byte[]{1, 2, 3});
        String json = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"create_c168\",\"arguments\":"
                + "{\"contract_files\":[" + quote(contract) + "," + quote(photo) + ",\"/nu/exista.pdf\"],\"attachments\":" + quote(contract) + "}}}";
        JsonObject msg = (JsonObject) JsonParser.parse(json);

        McpRelay.embedFiles(msg);
        JsonObject sent = (JsonObject) JsonParser.parse(msg.toString());   // as it goes over HTTP
        JsonObject args = sent.getJSONObject("params").getJSONObject("arguments");
        assertEquals(2, args.getJSONObject("_files").size(), "each readable file once; a missing one is left to the tool");

        Path unpacked = McpRelay.unpackFiles(args);
        assertNotNull(unpacked);
        assertFalse(args.has("_files"));
        JsonArray files = (JsonArray) args.get("contract_files");
        Path c = Path.of(files.get(0).toString());
        assertEquals("contract.pdf", c.getFileName().toString());
        assertArrayEquals(Files.readAllBytes(contract), Files.readAllBytes(c));
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(Path.of(files.get(1).toString())));
        assertEquals("/nu/exista.pdf", files.get(2).toString());
        assertEquals(c.toString(), args.optString("attachments"));
        Folders.deleteTree(unpacked);
        assertFalse(Files.exists(unpacked));
    }

    private static String quote(Path p) {
        return "\"" + p.toString().replace("\\", "\\\\") + "\"";
    }
}
