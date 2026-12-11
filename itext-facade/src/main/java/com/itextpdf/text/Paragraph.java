/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

/** Paragraph text element. */
public class Paragraph extends Phrase {

    public Paragraph() {
        super("", null);
    }

    public Paragraph(String string) {
        super(string, null);
    }

    public Paragraph(String string, Font font) {
        super(string, font);
    }
}
