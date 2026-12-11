/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

/** AcroForm field annotation carrying {@link TextField} configuration. */
public class PdfFormField extends PdfAnnotation {

    private final TextField source;

    PdfFormField(TextField source) {
        this.source = source;
    }

    TextField source() {
        return source;
    }
}
