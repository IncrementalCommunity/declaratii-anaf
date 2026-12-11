/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import com.itextpdf.text.BaseColor;
import com.itextpdf.text.Element;
import com.itextpdf.text.Font;
import com.itextpdf.text.Phrase;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.util.Matrix;

import java.io.IOException;
import java.io.UncheckedIOException;

/** Renders aligned single-line phrases onto a {@link PdfContentByte} using PDFBox. */
public class ColumnText {

    public static void showTextAligned(PdfContentByte canvas, int alignment, Phrase phrase,
                                       float x, float y, float rotation) {
        if (canvas == null || phrase == null) return;
        String text = phrase.getContent();
        if (text == null || text.isEmpty()) return;

        PdfWriter writer = canvas.writer();
        Font font = phrase.getFont();
        float fontSize = font != null ? font.getSize() : 12f;
        int style = font != null ? font.getStyle() : Font.NORMAL;
        BaseColor color = font != null && font.getColor() != null ? font.getColor() : BaseColor.BLACK;
        String familyKey = BaseFont.familyKey(font);

        try {
            PDFont pdFont = writer.resolveFont(familyKey, style, false);
            String safe = BaseFont.safeText(pdFont, text);
            if (safe.isEmpty()) return;

            float textWidth = pdFont.getStringWidth(safe) / 1000f * fontSize;
            float dx = switch (alignment) {
                case Element.ALIGN_CENTER -> -textWidth / 2f;
                case Element.ALIGN_RIGHT -> -textWidth;
                default -> 0f;
            };

            PDPageContentStream cs = writer.currentStream();
            cs.beginText();
            cs.setNonStrokingColor(color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f);
            cs.setFont(pdFont, fontSize);
            if (rotation == 0f) {
                cs.setTextMatrix(Matrix.getTranslateInstance(x + dx, y));
            } else {
                Matrix m = Matrix.getRotateInstance(Math.toRadians(rotation), x, y);
                m.concatenate(Matrix.getTranslateInstance(dx, 0f));
                cs.setTextMatrix(m);
            }
            cs.showText(safe);
            cs.endText();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
