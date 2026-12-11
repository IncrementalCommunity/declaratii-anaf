package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class UploadsTest {

    private static byte[] zip(String... nameAndContent) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (int i = 0; i < nameAndContent.length; i += 2) {
                z.putNextEntry(new ZipEntry(nameAndContent[i]));
                z.write(nameAndContent[i + 1].getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String read(java.io.InputStream in) throws IOException {
        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void plainFilesPassThrough() throws Exception {
        assertEquals("<d/>", read(Uploads.xml(new ByteArrayInputStream("<d/>".getBytes(StandardCharsets.UTF_8)))));
        assertNull(Uploads.xml(null));
    }

    @Test
    void theOneXmlInsideAZip() throws Exception {
        byte[] z = zip("readme.txt", "x", "__MACOSX/._d300.xml", "junk", "folder/D300.XML", "<declaratie300/>");
        assertEquals("<declaratie300/>", read(Uploads.xml(new ByteArrayInputStream(z))));
        assertEquals("%PDF-1.4", read(Uploads.pdf(new ByteArrayInputStream(zip("d.pdf", "%PDF-1.4")))));
    }

    @Test
    void zipWithNoneOrSeveral() throws Exception {
        IOException none = assertThrows(IOException.class, () -> Uploads.xml(new ByteArrayInputStream(zip("a.txt", "x"))));
        assertTrue(none.getMessage().contains("niciun fisier .xml"));
        IOException two = assertThrows(IOException.class, () -> Uploads.xml(new ByteArrayInputStream(zip("a.xml", "1", "b.xml", "2"))));
        assertTrue(two.getMessage().contains("mai multe"));
    }
}
