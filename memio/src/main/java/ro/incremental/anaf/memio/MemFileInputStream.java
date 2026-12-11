/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import java.io.*;

/** Stands in for java.io.FileInputStream in rewritten ANAF code (see MemFileOutputStream). */
public class MemFileInputStream extends FileInputStream {
    private final InputStream source;

    public MemFileInputStream(String name) throws FileNotFoundException {
        this(open(name));
    }

    public MemFileInputStream(File file) throws FileNotFoundException {
        this(open(file.getPath()));
    }

    public MemFileInputStream(FileDescriptor fd) {
        this(new FileInputStream(fd));
    }

    private MemFileInputStream(InputStream source) {
        super(source instanceof FileInputStream f ? fd(f) : new FileDescriptor());
        this.source = source;
    }

    private static InputStream open(String name) throws FileNotFoundException {
        if (name == null) throw new NullPointerException();
        return MemIO.isMem(name) ? MemIO.openIn(name) : new FileInputStream(name);
    }

    private static FileDescriptor fd(FileInputStream f) {
        try {
            return f.getFD();
        } catch (IOException e) {
            return new FileDescriptor();
        }
    }

    @Override
    public int read() throws IOException {
        return source.read();
    }

    @Override
    public int read(byte[] b) throws IOException {
        return source.read(b, 0, b.length);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        return source.read(b, off, len);
    }

    @Override
    public byte[] readAllBytes() throws IOException {
        return source.readAllBytes();
    }

    @Override
    public long skip(long n) throws IOException {
        return source.skip(n);
    }

    @Override
    public int available() throws IOException {
        return source.available();
    }

    @Override
    public void close() throws IOException {
        source.close();
    }
}
