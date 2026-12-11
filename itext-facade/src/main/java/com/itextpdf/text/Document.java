/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

import com.itextpdf.text.pdf.PdfWriter;

/** High-level PDF document container delegating output to {@link PdfWriter}. */
public class Document {

    private final Rectangle pageSize;
    private PdfWriter writer;
    private boolean open;
    private boolean closed;

    public Document() {
        this(PageSize.A4);
    }

    public Document(Rectangle pageSize) {
        this.pageSize = pageSize == null ? PageSize.A4 : pageSize;
    }

    public void attachWriter(PdfWriter writer) {
        this.writer = writer;
    }

    public Rectangle getPageSize() {
        return pageSize;
    }

    public void open() {
        if (open || closed) return;
        open = true;
        if (writer != null) {
            writer.onDocumentOpen(pageSize);
        }
    }

    public boolean newPage() {
        if (!open || closed) return false;
        if (writer != null) {
            writer.newPage(pageSize);
        }
        return true;
    }

    public boolean add(Element element) throws DocumentException {
        if (!open || closed || element == null) return false;
        if (writer != null) {
            writer.addElement(element);
        }
        return true;
    }

    public void close() {
        if (closed) return;
        closed = true;
        open = false;
        if (writer != null) {
            writer.close();
        }
    }
}
