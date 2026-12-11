/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import com.itextpdf.text.DocumentException;
import com.itextpdf.text.Rectangle;

import java.io.IOException;

/** AcroForm text field builder producing a {@link PdfFormField}. */
public class TextField extends BaseField {

    public TextField(PdfWriter writer, Rectangle box, String fieldName) {
        super(writer, box, fieldName);
    }

    public PdfFormField getTextField() throws IOException, DocumentException {
        return new PdfFormField(this);
    }
}
