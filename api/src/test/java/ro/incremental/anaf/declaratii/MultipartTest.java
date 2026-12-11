package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MultipartTest {

    private static byte[] body(String s) {
        return s.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void browserAndCurlForm() throws Exception {
        String b = "----WebKitFormBoundaryAbc";
        Map<String, Multipart.Part> parts = Multipart.parse("multipart/form-data; boundary=" + b, body(
                "--" + b + "\n"
                        + "Content-Disposition: form-data; name=\"file\"; filename=\"d 106 ț.xml\"\n"
                        + "Content-Type: text/xml\n\n"
                        + "<x>ă</x>\n"
                        + "--" + b + "\n"
                        + "Content-Disposition: form-data; name=\"decName\"\n\n"
                        + "d106\n"
                        + "--" + b + "--\n"));
        assertEquals("<x>ă</x>", new String(parts.get("file").bytes(), StandardCharsets.UTF_8));
        assertEquals("d 106 ț.xml", parts.get("file").fileName());
        assertEquals("d106", new String(parts.get("decName").bytes(), StandardCharsets.UTF_8));
    }

    @Test
    void dotNetFormWithUnquotedNames() throws Exception {
        String b = "\"5b1f0c2e-9d3a-4b8e-a1f0-0123456789ab\"";
        Map<String, Multipart.Part> parts = Multipart.parse("multipart/form-data; boundary=" + b, body(
                "--5b1f0c2e-9d3a-4b8e-a1f0-0123456789ab\n"
                        + "Content-Type: application/xml\n"
                        + "Content-Disposition: form-data; name=file; filename=D112.xml; filename*=utf-8''D112.xml\n\n"
                        + "<d/>\n"
                        + "--5b1f0c2e-9d3a-4b8e-a1f0-0123456789ab\n"
                        + "Content-Type: text/plain; charset=utf-8\n"
                        + "Content-Disposition: form-data; name=decName\n\n"
                        + "D112\n"
                        + "--5b1f0c2e-9d3a-4b8e-a1f0-0123456789ab--\n"));
        assertEquals("<d/>", new String(parts.get("file").bytes(), StandardCharsets.UTF_8));
        assertEquals("D112.xml", parts.get("file").fileName());
        assertEquals("D112", new String(parts.get("decName").bytes(), StandardCharsets.UTF_8));
    }

    @Test
    void binaryContentKeepsEveryByte() throws Exception {
        String b = "xyz";
        byte[] head = body("--xyz\nContent-Disposition: form-data; name=\"zip\"; filename=\"a.zip\"\n\n");
        byte[] data = new byte[256];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        byte[] tail = body("\n--xyz--\n");
        byte[] all = new byte[head.length + data.length + tail.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(data, 0, all, head.length, data.length);
        System.arraycopy(tail, 0, all, head.length + data.length, tail.length);
        assertArrayEquals(data, Multipart.parse("multipart/form-data; boundary=" + b, all).get("zip").bytes());
    }
}
