package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The three folders: defaults, the older locations kept, moving with what they hold, refusals, back to the default. */
class FoldersTest {

    private Path home;

    @BeforeEach
    void setUp() throws IOException {
        home = Files.createTempDirectory("easyforme-home");
        Folders.home = home.toFile();
        Folders.oldDocuments = List.of();
    }

    @AfterEach
    void tearDown() {
        Folders.home = null;
        Folders.oldDocuments = null;
    }

    @Test
    void defaultsAreFoldersOfTheirOwnInTheAppsFolder() {
        if (Folders.env(Folders.Kind.ARCHIVE) != null || Folders.env(Folders.Kind.DOCUMENTS) != null) return;   // fixed by the environment
        assertEquals(home.resolve("monitorizat").toAbsolutePath().normalize(), Folders.path(Folders.Kind.WATCHED));
        assertEquals(home.resolve("arhiva").toAbsolutePath().normalize(), Folders.path(Folders.Kind.ARCHIVE));
        assertEquals(home.resolve("documente").toAbsolutePath().normalize(), Folders.path(Folders.Kind.DOCUMENTS));
        assertFalse(Folders.custom(Folders.Kind.DOCUMENTS));
        assertTrue(Files.isRegularFile(home.resolve("foldere.properties")), "the first start is recorded");
    }

    @Test
    void theFirstStartKeepsTheFoldersWhereTheyWere() throws IOException {
        if (Folders.env(Folders.Kind.DOCUMENTS) != null) return;
        Path watched = Files.createDirectories(home.resolve("declaratii"));
        Files.writeString(home.resolve("monitorizare.properties"), "folder=" + watched.toString().replace("\\", "\\\\") + "\nactive=true\n");
        Path oldDocs = Files.createDirectories(home.resolve("Documents/easyforme.ro"));
        Folders.oldDocuments = List.of(home.resolve("Documents/missing"), oldDocs);

        assertEquals(watched.toAbsolutePath().normalize(), Folders.path(Folders.Kind.WATCHED));
        assertEquals(oldDocs.toAbsolutePath().normalize(), Folders.path(Folders.Kind.DOCUMENTS));
        assertTrue(Folders.custom(Folders.Kind.DOCUMENTS));
        assertTrue(Files.isDirectory(oldDocs), "nothing is moved, only recorded");
    }

    @Test
    void movingTakesWhatItHoldsAndBackAgain() throws IOException {
        if (Folders.env(Folders.Kind.DOCUMENTS) != null) return;
        Path docs = Folders.path(Folders.Kind.DOCUMENTS);
        Files.createDirectories(docs.resolve("2026"));
        Files.writeString(docs.resolve("C168.xml"), "<x/>");
        Files.writeString(docs.resolve("2026/D212.pdf"), "%PDF");

        // an empty folder: used as it is
        Path empty = Files.createDirectories(home.resolve("elsewhere/empty"));
        String msg = Folders.move(Folders.Kind.DOCUMENTS, empty);
        assertEquals(empty.toAbsolutePath().normalize(), Folders.path(Folders.Kind.DOCUMENTS), msg);
        assertTrue(Files.exists(empty.resolve("C168.xml")) && Files.exists(empty.resolve("2026/D212.pdf")));
        assertFalse(Files.exists(docs), "the old folder, emptied, is gone");

        // a folder with other things in it: one of its own inside
        Path busy = Files.createDirectories(home.resolve("busy"));
        Files.writeString(busy.resolve("altceva.txt"), "x");
        assertEquals(busy.resolve("easyforme.app documente").toAbsolutePath().normalize(), Folders.target(Folders.Kind.DOCUMENTS, busy));
        Folders.move(Folders.Kind.DOCUMENTS, busy);
        assertTrue(Files.exists(busy.resolve("easyforme.app documente/C168.xml")));
        assertTrue(Files.exists(busy.resolve("altceva.txt")));

        // the choice is read again by another process
        assertTrue(Files.readString(home.resolve("foldere.properties")).contains("busy"));

        Folders.reset(Folders.Kind.DOCUMENTS);
        assertEquals(docs, Folders.path(Folders.Kind.DOCUMENTS));
        assertTrue(Files.exists(docs.resolve("2026/D212.pdf")));
        assertFalse(Folders.custom(Folders.Kind.DOCUMENTS));
        assertFalse(Files.readString(home.resolve("foldere.properties")).contains("documente="));
    }

    @Test
    void foldersMayNotOverlapOrGoInsideThemselves() throws IOException {
        if (Folders.env(Folders.Kind.DOCUMENTS) != null) return;
        Path docs = Files.createDirectories(Folders.path(Folders.Kind.DOCUMENTS));
        Files.writeString(docs.resolve("a.pdf"), "%PDF");
        Path watched = Folders.path(Folders.Kind.WATCHED);
        assertThrows(IOException.class, () -> Folders.moveTo(Folders.Kind.DOCUMENTS, watched.resolve("pdf")), "inside the watched folder");
        assertThrows(IOException.class, () -> Folders.moveTo(Folders.Kind.DOCUMENTS, docs.resolve("sub")), "inside itself");
        assertEquals(docs, Folders.path(Folders.Kind.DOCUMENTS), "nothing changed");
        assertTrue(Files.exists(docs.resolve("a.pdf")));
    }
}
