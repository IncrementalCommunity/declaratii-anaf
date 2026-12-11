package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The watched folder: subfolders, an attached ZIP, errors, nothing done twice, deleting the marker redoes it. */
class FolderWatcherTest {

    @Test
    void processesOnceAndAgainWhenTheMarkerIsDeleted() throws Exception {
        Assumptions.assumeTrue(ValidatorBackend.available(), "AGPL validator engine not included in commercial edition");
        Path root = Files.createTempDirectory("watched");
        Path sub = Files.createDirectories(root.resolve("2025/chirii"));
        Files.copy(Path.of("examples/C168.xml"), sub.resolve("test1_168.xml"));
        Files.copy(Path.of("examples/C168.zip"), sub.resolve("test1_168.zip"));
        Files.copy(Path.of("examples/D212.xml"), root.resolve("test2_212.xml"));
        Files.writeString(root.resolve("rau.xml"), "<declaratie390 xmlns=\"mfp:anaf:dgti:d390:declaratie:v1\"/>");

        List<String> messages = new ArrayList<>();
        FolderWatcher w = new FolderWatcher(root.resolve(".settings.properties").toFile(), 0, messages::add);
        w.setFolder(root.toFile());
        w.scan();   // first sight: sizes noted, nothing taken yet
        assertFalse(Files.exists(root.resolve("test2_212.pdf")));
        w.scan();

        assertTrue(Files.exists(sub.resolve("test1_168.pdf")), "found in a subfolder, with its ZIP");
        assertTrue(Files.readString(sub.resolve("test1_168.ok.txt")).contains("fara erori") || Files.readString(sub.resolve("test1_168.ok.txt")).contains("Validare"));
        String pdf = new String(Files.readAllBytes(sub.resolve("test1_168.pdf")), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertTrue(pdf.contains("test1_168.zip"), "the ZIP beside the XML is attached");
        assertTrue(Files.exists(root.resolve("test2_212.pdf")) && Files.exists(root.resolve("test2_212.ok.txt")));
        assertTrue(Files.exists(root.resolve("rau.err.txt")) && !Files.exists(root.resolve("rau.pdf")));
        assertFalse(messages.isEmpty(), "the tray is told");

        // done once: a new scan changes nothing
        long when = Files.getLastModifiedTime(root.resolve("test2_212.pdf")).toMillis();
        Thread.sleep(20);
        w.scan();
        w.scan();
        assertEquals(when, Files.getLastModifiedTime(root.resolve("test2_212.pdf")).toMillis());

        // the marker deleted: processed again
        Files.delete(root.resolve("test2_212.ok.txt"));
        w.scan();
        w.scan();
        assertTrue(Files.exists(root.resolve("test2_212.ok.txt")));
        assertTrue(Files.getLastModifiedTime(root.resolve("test2_212.pdf")).toMillis() >= when);
    }
}
