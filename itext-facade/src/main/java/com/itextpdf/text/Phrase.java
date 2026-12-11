/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

/** Text string paired with an optional {@link Font}. */
public class Phrase implements Element {

    private final String content;
    private final Font font;

    public Phrase(String string, Font font) {
        this.content = string == null ? "" : string;
        this.font = font;
    }

    public Phrase(String string) {
        this(string, null);
    }

    public String getContent() {
        return content;
    }

    public Font getFont() {
        return font;
    }
}
