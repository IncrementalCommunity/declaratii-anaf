package ro.incremental.anaf.memio;

import org.junit.jupiter.api.Test;

import java.io.*;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class MemIOTest {

    @Test
    void inMemoryFilesBehaveLikeFiles() throws Exception {
        String root = MemIO.newRoot();
        File f = new File(root + "a.txt");
        assertFalse(MemIO.file_exists(f));
        try (Writer w = new MemFileWriter(f.getPath())) {
            w.write("prima linie\n");
        }
        try (Writer w = new MemFileWriter(f.getPath(), true)) {
            w.write("a doua");
        }
        assertTrue(MemIO.file_exists(f));
        assertTrue(MemIO.file_isFile(f));
        assertTrue(MemIO.file_isDirectory(new File(root)));
        assertEquals("prima linie\na doua".getBytes(StandardCharsets.UTF_8).length, MemIO.file_length(f));
        try (BufferedReader r = new BufferedReader(new MemFileReader(f.getPath()))) {
            assertEquals("prima linie", r.readLine());
            assertEquals("a doua", r.readLine());
        }
        assertEquals(1, MemIO.file_listFiles(new File(root)).length);
        assertTrue(MemIO.file_renameTo(f, new File(root + "b.txt")));
        assertFalse(MemIO.file_exists(f));
        try (InputStream in = new MemFileInputStream(root + "b.txt")) {
            assertEquals('p', in.read());
        }
        assertThrows(FileNotFoundException.class, () -> new MemFileInputStream(root + "missing"));
        assertTrue(MemIO.file_delete(new File(root + "b.txt")));
        MemIO.release(root);
        assertEquals(0, MemIO.size());
        assertFalse(new File(root).exists(), "nothing was ever on disk");
    }

    @Test
    void realPathsStillGoToTheDisk() throws Exception {
        File tmp = File.createTempFile("memio", ".txt");
        try (OutputStream out = new MemFileOutputStream(tmp.getPath())) {
            out.write(new byte[]{1, 2, 3});
        }
        assertEquals(3, tmp.length());
        assertTrue(MemIO.file_delete(tmp));
        assertFalse(tmp.exists());
    }
}
