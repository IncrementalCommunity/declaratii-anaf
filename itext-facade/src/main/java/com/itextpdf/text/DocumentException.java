/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

/** Checked exception thrown when PDF construction fails. */
public class DocumentException extends Exception {

    public DocumentException() {
        super();
    }

    public DocumentException(String message) {
        super(message);
    }

    public DocumentException(Exception ex) {
        super(ex);
    }

    public DocumentException(String message, Throwable cause) {
        super(message, cause);
    }
}
