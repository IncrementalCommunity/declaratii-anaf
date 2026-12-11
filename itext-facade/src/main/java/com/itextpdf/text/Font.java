/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

import com.itextpdf.text.pdf.BaseFont;

/** Font specification (family or BaseFont, point size, style, and color). */
public class Font {

    public enum FontFamily {
        COURIER,
        HELVETICA,
        TIMES_ROMAN,
        SYMBOL,
        ZAPFDINGBATS,
        UNDEFINED
    }

    public static final int NORMAL = 0;
    public static final int BOLD = 1;
    public static final int ITALIC = 2;
    public static final int BOLDITALIC = 3;
    public static final int UNDERLINE = 4;
    public static final int STRIKETHRU = 8;
    public static final int UNDEFINED = -1;

    private final FontFamily family;
    private final BaseFont baseFont;
    private final float size;
    private final int style;
    private final BaseColor color;

    public Font(FontFamily family, float size, int style) {
        this(family, size, style, null);
    }

    public Font(FontFamily family, float size, int style, BaseColor color) {
        this.family = family == null ? FontFamily.UNDEFINED : family;
        this.baseFont = null;
        this.size = size;
        this.style = style == UNDEFINED ? NORMAL : style;
        this.color = color == null ? BaseColor.BLACK : color;
    }

    public Font(BaseFont bf, float size, int style) {
        this(bf, size, style, null);
    }

    public Font(BaseFont bf, float size, int style, BaseColor color) {
        this.family = FontFamily.UNDEFINED;
        this.baseFont = bf;
        this.size = size;
        this.style = style == UNDEFINED ? NORMAL : style;
        this.color = color == null ? BaseColor.BLACK : color;
    }

    public Font(FontFamily family, float size) {
        this(family, size, NORMAL, null);
    }

    public Font(BaseFont bf, float size) {
        this(bf, size, NORMAL, null);
    }

    public FontFamily getFamily() {
        return family;
    }

    public BaseFont getBaseFont() {
        return baseFont;
    }

    public float getSize() {
        return size > 0f ? size : 12f;
    }

    public int getStyle() {
        return style;
    }

    public BaseColor getColor() {
        return color;
    }
}
