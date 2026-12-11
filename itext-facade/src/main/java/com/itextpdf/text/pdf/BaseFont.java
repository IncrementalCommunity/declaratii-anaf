/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package com.itextpdf.text.pdf;

import com.itextpdf.text.DocumentException;
import com.itextpdf.text.Font;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Font descriptor and PDFBox font resolver supporting Romanian diacritics (Cp1250 / Unicode).
 */
public class BaseFont {

    public static final String HELVETICA = "Helvetica";
    public static final String TIMES_ROMAN = "Times-Roman";
    public static final String COURIER = "Courier";
    public static final String CP1250 = "Cp1250";
    public static final String CP1252 = "Cp1252";
    public static final String IDENTITY_H = "Identity-H";
    public static final boolean NOT_EMBEDDED = false;
    public static final boolean EMBEDDED = true;

    private static final Map<String, File> SYSTEM_FONT_CACHE = new ConcurrentHashMap<>();
    private static final File NO_FONT = new File("");

    private final String name;
    private final String encoding;
    private final boolean embedded;

    protected BaseFont(String name, String encoding, boolean embedded) {
        this.name = name == null ? TIMES_ROMAN : name;
        this.encoding = encoding == null ? CP1250 : encoding;
        this.embedded = embedded;
    }

    public static BaseFont createFont(String name, String encoding, boolean embedded)
            throws DocumentException, IOException {
        return new BaseFont(name, encoding, embedded);
    }

    public String getPostscriptFontName() {
        return name;
    }

    public String getEncoding() {
        return encoding;
    }

    public boolean isEmbedded() {
        return embedded;
    }

    static String familyKey(Font font) {
        if (font != null && font.getBaseFont() != null) {
            return familyKey(font.getBaseFont().name);
        }
        if (font != null) {
            return switch (font.getFamily()) {
                case HELVETICA -> "sans";
                case COURIER -> "mono";
                default -> "serif";
            };
        }
        return "serif";
    }

    static String familyKey(String name) {
        if (name == null) return "serif";
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("helvetica") || lower.contains("arial") || lower.contains("sans")) return "sans";
        if (lower.contains("courier") || lower.contains("mono")) return "mono";
        return "serif";
    }

    static PDFont loadFont(PDDocument doc, String familyKey, int style, boolean forAcroForm) throws IOException {
        int normStyle = style & (Font.BOLD | Font.ITALIC);
        File ttf = findSystemTtf(familyKey, normStyle);
        if (ttf == null) {
            ttf = findSystemTtf(familyKey, Font.NORMAL);
        }
        if (ttf == null && !"serif".equals(familyKey)) {
            ttf = findSystemTtf("serif", normStyle);
            if (ttf == null) ttf = findSystemTtf("serif", Font.NORMAL);
        }
        if (ttf == null && !"sans".equals(familyKey)) {
            ttf = findSystemTtf("sans", Font.NORMAL);
        }
        if (ttf != null) {
            if (forAcroForm) {
                try (InputStream in = new FileInputStream(ttf)) {
                    return PDType0Font.load(doc, in, false);
                }
            }
            return PDType0Font.load(doc, ttf);
        }
        return standard14(familyKey, normStyle);
    }

    private static PDFont standard14(String familyKey, int style) {
        boolean bold = (style & Font.BOLD) != 0;
        boolean italic = (style & Font.ITALIC) != 0;
        Standard14Fonts.FontName fn = switch (familyKey) {
            case "sans" -> bold && italic ? Standard14Fonts.FontName.HELVETICA_BOLD_OBLIQUE
                    : bold ? Standard14Fonts.FontName.HELVETICA_BOLD
                    : italic ? Standard14Fonts.FontName.HELVETICA_OBLIQUE
                    : Standard14Fonts.FontName.HELVETICA;
            case "mono" -> bold && italic ? Standard14Fonts.FontName.COURIER_BOLD_OBLIQUE
                    : bold ? Standard14Fonts.FontName.COURIER_BOLD
                    : italic ? Standard14Fonts.FontName.COURIER_OBLIQUE
                    : Standard14Fonts.FontName.COURIER;
            default -> bold && italic ? Standard14Fonts.FontName.TIMES_BOLD_ITALIC
                    : bold ? Standard14Fonts.FontName.TIMES_BOLD
                    : italic ? Standard14Fonts.FontName.TIMES_ITALIC
                    : Standard14Fonts.FontName.TIMES_ROMAN;
        };
        return new PDType1Font(fn);
    }

    private static File findSystemTtf(String familyKey, int style) {
        String key = familyKey + ":" + style;
        File cached = SYSTEM_FONT_CACHE.computeIfAbsent(key, k -> {
            for (String path : candidatePaths(familyKey, style)) {
                File f = new File(path);
                if (f.isFile() && f.canRead()) return f;
            }
            return NO_FONT;
        });
        return cached == NO_FONT ? null : cached;
    }

    private static List<String> candidatePaths(String familyKey, int style) {
        boolean bold = (style & Font.BOLD) != 0;
        boolean italic = (style & Font.ITALIC) != 0;
        return switch (familyKey) {
            case "sans" -> {
                if (bold && italic) yield List.of(
                        "/System/Library/Fonts/Supplemental/Arial Bold Italic.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSans-BoldOblique.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSans-BoldItalic.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSans-BoldItalic.ttf",
                        "C:\\Windows\\Fonts\\arialbi.ttf");
                if (bold) yield List.of(
                        "/System/Library/Fonts/Supplemental/Arial Bold.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf",
                        "C:\\Windows\\Fonts\\arialbd.ttf");
                if (italic) yield List.of(
                        "/System/Library/Fonts/Supplemental/Arial Italic.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Oblique.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSans-Italic.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSans-Italic.ttf",
                        "C:\\Windows\\Fonts\\ariali.ttf");
                yield List.of(
                        "/System/Library/Fonts/Supplemental/Arial.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
                        "C:\\Windows\\Fonts\\arial.ttf");
            }
            case "mono" -> {
                if (bold && italic) yield List.of(
                        "/System/Library/Fonts/Supplemental/Courier New Bold Italic.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSansMono-BoldOblique.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationMono-BoldItalic.ttf",
                        "C:\\Windows\\Fonts\\courbi.ttf");
                if (bold) yield List.of(
                        "/System/Library/Fonts/Supplemental/Courier New Bold.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationMono-Bold.ttf",
                        "C:\\Windows\\Fonts\\courbd.ttf");
                if (italic) yield List.of(
                        "/System/Library/Fonts/Supplemental/Courier New Italic.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Oblique.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationMono-Italic.ttf",
                        "C:\\Windows\\Fonts\\couri.ttf");
                yield List.of(
                        "/System/Library/Fonts/Supplemental/Courier New.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationMono-Regular.ttf",
                        "C:\\Windows\\Fonts\\cour.ttf");
            }
            default -> {
                if (bold && italic) yield List.of(
                        "/System/Library/Fonts/Supplemental/Times New Roman Bold Italic.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSerif-BoldItalic.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSerif-BoldItalic.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSerif-BoldItalic.ttf",
                        "C:\\Windows\\Fonts\\timesbi.ttf");
                if (bold) yield List.of(
                        "/System/Library/Fonts/Supplemental/Times New Roman Bold.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSerif-Bold.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSerif-Bold.ttf",
                        "C:\\Windows\\Fonts\\timesbd.ttf");
                if (italic) yield List.of(
                        "/System/Library/Fonts/Supplemental/Times New Roman Italic.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSerif-Italic.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSerif-Italic.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSerif-Italic.ttf",
                        "C:\\Windows\\Fonts\\timesi.ttf");
                yield List.of(
                        "/System/Library/Fonts/Supplemental/Times New Roman.ttf",
                        "/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf",
                        "/usr/share/fonts/truetype/liberation/LiberationSerif-Regular.ttf",
                        "/usr/share/fonts/truetype/noto/NotoSerif-Regular.ttf",
                        "C:\\Windows\\Fonts\\times.ttf");
            }
        };
    }

    /** Sanitizes text for single-line rendering so unencodable characters never abort PDF creation. */
    static String safeText(PDFont font, String text) {
        if (text == null || text.isEmpty()) return "";
        String clean = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        if (canEncode(font, clean)) return clean;

        StringBuilder out = new StringBuilder(clean.length());
        for (int i = 0; i < clean.length(); ) {
            int cp = clean.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            if (canEncode(font, ch)) {
                out.append(ch);
            } else {
                String fallback = transliterate(cp);
                if (canEncode(font, fallback)) {
                    out.append(fallback);
                } else if (canEncode(font, "?")) {
                    out.append('?');
                }
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    static boolean canEncode(PDFont font, String text) {
        try {
            font.encode(text);
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    private static String transliterate(int cp) {
        return switch (cp) {
            case 0x0103 -> "a";
            case 0x0102 -> "A";
            case 0x00E2 -> "a";
            case 0x00C2 -> "A";
            case 0x00EE -> "i";
            case 0x00CE -> "I";
            case 0x0219, 0x015F -> "s";
            case 0x0218, 0x015E -> "S";
            case 0x021B, 0x0163 -> "t";
            case 0x021A, 0x0162 -> "T";
            case 0x00A0 -> " ";
            default -> {
                String decomposed = Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFD)
                        .replaceAll("\\p{M}+", "");
                yield decomposed.isEmpty() ? "?" : decomposed;
            }
        };
    }
}
