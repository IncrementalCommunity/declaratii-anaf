/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPageContentStream;

import java.io.IOException;
import java.io.UncheckedIOException;

/** Direct PDF content stream wrapper backed by {@link PdfWriter}. */
public class PdfContentByte {

    private final PdfWriter writer;

    PdfContentByte(PdfWriter writer) {
        this.writer = writer;
    }

    PdfWriter writer() {
        return writer;
    }

    public void beginLayer(PdfOCG layer) {
        if (layer instanceof PdfLayer pl && pl.getOcg() != null) {
            try {
                PDPageContentStream cs = writer.currentStream();
                if (cs != null) {
                    cs.beginMarkedContent(COSName.OC, pl.getOcg());
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    public void endLayer() {
        try {
            PDPageContentStream cs = writer.currentStream();
            if (cs != null) {
                cs.endMarkedContent();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
