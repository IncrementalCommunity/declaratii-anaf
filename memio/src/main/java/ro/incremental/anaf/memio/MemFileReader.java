/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import java.io.*;
import java.nio.charset.Charset;

/** Stands in for java.io.FileReader in rewritten ANAF code (see MemFileOutputStream). */
public class MemFileReader extends FileReader {
    private final Reader source;

    public MemFileReader(String name) throws FileNotFoundException {
        this(name, Charset.defaultCharset());
    }

    public MemFileReader(File file) throws FileNotFoundException {
        this(file.getPath(), Charset.defaultCharset());
    }

    public MemFileReader(String name, Charset cs) throws FileNotFoundException {
        this(new InputStreamReader(new MemFileInputStream(name), cs), 0);
    }

    public MemFileReader(File file, Charset cs) throws FileNotFoundException {
        this(file.getPath(), cs);
    }

    public MemFileReader(FileDescriptor fd) {
        this(new InputStreamReader(new FileInputStream(fd), Charset.defaultCharset()), 0);
    }

    private MemFileReader(Reader source, int marker) {
        super(new FileDescriptor());
        this.source = source;
    }

    @Override
    public int read() throws IOException {
        return source.read();
    }

    @Override
    public int read(char[] cbuf, int off, int len) throws IOException {
        return source.read(cbuf, off, len);
    }

    @Override
    public boolean ready() throws IOException {
        return source.ready();
    }

    @Override
    public String getEncoding() {
        return source instanceof InputStreamReader r ? r.getEncoding() : null;
    }

    @Override
    public void close() throws IOException {
        source.close();
    }
}
