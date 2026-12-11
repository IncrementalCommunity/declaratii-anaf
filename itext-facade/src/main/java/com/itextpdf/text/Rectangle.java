/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

/** Rectangular region with optional fill and border attributes. */
public class Rectangle implements Element {

    public static final int UNDEFINED = -1;
    public static final int TOP = 1;
    public static final int BOTTOM = 2;
    public static final int LEFT = 4;
    public static final int RIGHT = 8;
    public static final int NO_BORDER = 0;
    public static final int BOX = TOP | BOTTOM | LEFT | RIGHT;

    private final float llx;
    private final float lly;
    private final float urx;
    private final float ury;
    private BaseColor backgroundColor;
    private int border = UNDEFINED;
    private float borderWidth = UNDEFINED;
    private BaseColor borderColor;

    public Rectangle(float llx, float lly, float urx, float ury) {
        this.llx = llx;
        this.lly = lly;
        this.urx = urx;
        this.ury = ury;
    }

    public Rectangle(float urx, float ury) {
        this(0f, 0f, urx, ury);
    }

    public float getLeft() {
        return llx;
    }

    public float getBottom() {
        return lly;
    }

    public float getRight() {
        return urx;
    }

    public float getTop() {
        return ury;
    }

    public float getWidth() {
        return urx - llx;
    }

    public float getHeight() {
        return ury - lly;
    }

    public BaseColor getBackgroundColor() {
        return backgroundColor;
    }

    public void setBackgroundColor(BaseColor backgroundColor) {
        this.backgroundColor = backgroundColor;
    }

    public int getBorder() {
        return border;
    }

    public void setBorder(int border) {
        this.border = border;
    }

    public float getBorderWidth() {
        return borderWidth;
    }

    public void setBorderWidth(float borderWidth) {
        this.borderWidth = borderWidth;
    }

    public BaseColor getBorderColor() {
        return borderColor;
    }

    public void setBorderColor(BaseColor borderColor) {
        this.borderColor = borderColor;
    }
}
