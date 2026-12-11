/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

/** Standard PDF page dimensions in points. */
public final class PageSize {

    public static final Rectangle A4 = new Rectangle(595f, 842f);
    public static final Rectangle LETTER = new Rectangle(612f, 792f);

    private PageSize() {
    }
}
