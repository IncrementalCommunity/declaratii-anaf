/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import java.io.*;

/**
 * Stands in for java.io.FileOutputStream in rewritten ANAF code: an in-memory file for paths under MemIO.ROOT, the
 * real file otherwise. A subclass, so code that keeps it as a FileOutputStream still verifies.
 */
public class MemFileOutputStream extends FileOutputStream {
    private final OutputStream target;

    public MemFileOutputStream(String name) throws FileNotFoundException {
        this(name, false);
    }

    public MemFileOutputStream(String name, boolean append) throws FileNotFoundException {
        this(open(name, append));
    }

    public MemFileOutputStream(File file) throws FileNotFoundException {
        this(file.getPath(), false);
    }

    public MemFileOutputStream(File file, boolean append) throws FileNotFoundException {
        this(file.getPath(), append);
    }

    public MemFileOutputStream(FileDescriptor fd) {
        this(new FileOutputStream(fd));
    }

    private MemFileOutputStream(OutputStream target) {
        super(target instanceof FileOutputStream f ? fd(f) : new FileDescriptor());
        this.target = target;
    }

    private static OutputStream open(String name, boolean append) throws FileNotFoundException {
        if (name == null) throw new NullPointerException();
        return MemIO.isMem(name) ? MemIO.openOut(name, append) : new FileOutputStream(name, append);
    }

    private static FileDescriptor fd(FileOutputStream f) {
        try {
            return f.getFD();
        } catch (IOException e) {
            return new FileDescriptor();
        }
    }

    @Override
    public void write(int b) throws IOException {
        target.write(b);
    }

    @Override
    public void write(byte[] b) throws IOException {
        target.write(b, 0, b.length);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        target.write(b, off, len);
    }

    @Override
    public void flush() throws IOException {
        target.flush();
    }

    @Override
    public void close() throws IOException {
        target.close();
    }
}
