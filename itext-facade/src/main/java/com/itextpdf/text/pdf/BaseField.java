/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import com.itextpdf.text.Element;
import com.itextpdf.text.Rectangle;

/** Common field properties and constants for AcroForm form fields. */
public abstract class BaseField {

    public static final int VISIBLE = 0;
    public static final int HIDDEN = 1;
    public static final int VISIBLE_BUT_DOES_NOT_PRINT = 2;
    public static final int HIDDEN_BUT_PRINTABLE = 3;

    public static final int READ_ONLY = 1;
    public static final int REQUIRED = 2;
    public static final int MULTILINE = 4096;
    public static final int PASSWORD = 1 << 13;
    public static final int EDIT = 1 << 18;
    public static final int FILE_SELECTION = 1 << 20;
    public static final int DO_NOT_SPELL_CHECK = 1 << 22;
    public static final int DO_NOT_SCROLL = 1 << 23;
    public static final int COMB = 1 << 24;

    protected final PdfWriter writer;
    protected final Rectangle box;
    protected final String fieldName;
    protected String text;
    protected BaseFont font;
    protected float fontSize;
    protected int alignment = Element.ALIGN_LEFT;
    protected int visibility = VISIBLE;
    protected int options;

    protected BaseField(PdfWriter writer, Rectangle box, String fieldName) {
        this.writer = writer;
        this.box = box;
        this.fieldName = fieldName;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public BaseFont getFont() {
        return font;
    }

    public void setFont(BaseFont font) {
        this.font = font;
    }

    public float getFontSize() {
        return fontSize;
    }

    public void setFontSize(float fontSize) {
        this.fontSize = fontSize;
    }

    public int getAlignment() {
        return alignment;
    }

    public void setAlignment(int alignment) {
        this.alignment = alignment;
    }

    public int getVisibility() {
        return visibility;
    }

    public void setVisibility(int visibility) {
        this.visibility = visibility;
    }

    public int getOptions() {
        return options;
    }

    public void setOptions(int options) {
        this.options = options;
    }

    public Rectangle getBox() {
        return box;
    }

    public String getFieldName() {
        return fieldName;
    }
}
