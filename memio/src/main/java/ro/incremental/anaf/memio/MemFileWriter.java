/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import java.io.*;
import java.nio.charset.Charset;

/** Stands in for java.io.FileWriter in rewritten ANAF code (see MemFileOutputStream). */
public class MemFileWriter extends FileWriter {
    private final Writer target;

    public MemFileWriter(String name) throws IOException {
        this(name, Charset.defaultCharset(), false);
    }

    public MemFileWriter(String name, boolean append) throws IOException {
        this(name, Charset.defaultCharset(), append);
    }

    public MemFileWriter(File file) throws IOException {
        this(file.getPath(), Charset.defaultCharset(), false);
    }

    public MemFileWriter(File file, boolean append) throws IOException {
        this(file.getPath(), Charset.defaultCharset(), append);
    }

    public MemFileWriter(String name, Charset cs) throws IOException {
        this(name, cs, false);
    }

    public MemFileWriter(String name, Charset cs, boolean append) throws IOException {
        this(new OutputStreamWriter(new MemFileOutputStream(name, append), cs), 0);
    }

    public MemFileWriter(File file, Charset cs) throws IOException {
        this(file.getPath(), cs, false);
    }

    public MemFileWriter(File file, Charset cs, boolean append) throws IOException {
        this(file.getPath(), cs, append);
    }

    public MemFileWriter(FileDescriptor fd) {
        this(new OutputStreamWriter(new FileOutputStream(fd), Charset.defaultCharset()), 0);
    }

    private MemFileWriter(Writer target, int marker) {
        super(new FileDescriptor());
        this.target = target;
    }

    @Override
    public void write(int c) throws IOException {
        target.write(c);
    }

    @Override
    public void write(char[] cbuf, int off, int len) throws IOException {
        target.write(cbuf, off, len);
    }

    @Override
    public void write(String str, int off, int len) throws IOException {
        target.write(str, off, len);
    }

    @Override
    public Writer append(CharSequence csq) throws IOException {
        target.append(csq);
        return this;
    }

    @Override
    public void flush() throws IOException {
        target.flush();
    }

    @Override
    public String getEncoding() {
        return target instanceof OutputStreamWriter w ? w.getEncoding() : null;
    }

    @Override
    public void close() throws IOException {
        target.close();
    }
}
