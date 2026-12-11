/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text;

/** Marker interface and alignment constants for document layout elements. */
public interface Element {
    int ALIGN_UNDEFINED = -1;
    int ALIGN_LEFT = 0;
    int ALIGN_CENTER = 1;
    int ALIGN_RIGHT = 2;
    int ALIGN_JUSTIFIED = 3;
    int ALIGN_TOP = 4;
    int ALIGN_MIDDLE = 5;
    int ALIGN_BOTTOM = 6;
    int ALIGN_BASELINE = 7;
}
