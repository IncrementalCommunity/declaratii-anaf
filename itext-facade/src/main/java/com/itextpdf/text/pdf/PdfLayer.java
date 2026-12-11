/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentGroup;

import java.util.ArrayList;
import java.util.List;

/** Optional content layer backed by PDFBox {@link PDOptionalContentGroup}. */
public class PdfLayer implements PdfOCG {

    private final String name;
    private final PdfWriter writer;
    private final PDOptionalContentGroup ocg;
    private final List<PdfLayer> children = new ArrayList<>();
    private boolean on = true;

    public PdfLayer(String name, PdfWriter writer) {
        this.name = name == null ? "" : name;
        this.writer = writer;
        this.ocg = new PDOptionalContentGroup(this.name);
        if (writer != null) {
            writer.registerLayer(this);
        }
    }

    private PdfLayer(String title, PdfWriter writer, boolean titleOnly) {
        this.name = title == null ? "" : title;
        this.writer = writer;
        this.ocg = null;
    }

    public static PdfLayer createTitle(String title, PdfWriter writer) {
        return new PdfLayer(title, writer, true);
    }

    public void addChild(PdfLayer child) {
        if (child != null) {
            children.add(child);
        }
    }

    public void setOn(boolean on) {
        this.on = on;
        if (writer != null && ocg != null) {
            writer.setLayerEnabled(this, on);
        }
    }

    public boolean isOn() {
        return on;
    }

    public String getName() {
        return name;
    }

    PDOptionalContentGroup getOcg() {
        return ocg;
    }

    List<PdfLayer> getChildren() {
        return children;
    }
}
