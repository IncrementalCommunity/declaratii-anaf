/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;

/** Raster image element loaded from bytes or a URL. */
public class Image implements Element {

    private final byte[] rawBytes;
    private final String sourceName;
    private float absoluteX;
    private float absoluteY;

    private Image(byte[] rawBytes, String sourceName) {
        this.rawBytes = rawBytes;
        this.sourceName = sourceName;
    }

    public static Image getInstance(URL url) throws IOException, DocumentException {
        if (url == null) throw new DocumentException("Image URL is null");
        try (InputStream in = url.openStream()) {
            return new Image(in.readAllBytes(), url.toString());
        }
    }

    public static Image getInstance(byte[] imgb) throws IOException, DocumentException {
        if (imgb == null || imgb.length == 0) throw new DocumentException("Image bytes are empty");
        return new Image(imgb.clone(), "image");
    }

    public void setAbsolutePosition(float absoluteX, float absoluteY) {
        this.absoluteX = absoluteX;
        this.absoluteY = absoluteY;
    }

    public byte[] getRawBytes() {
        return rawBytes;
    }

    public String getSourceName() {
        return sourceName;
    }

    public float getAbsoluteX() {
        return absoluteX;
    }

    public float getAbsoluteY() {
        return absoluteY;
    }
}
