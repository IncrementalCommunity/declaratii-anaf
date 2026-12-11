/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ANAF's nomenclature of localities and streets, the one the C168 structure points to:
 *   https://webnom.anaf.ro/Nomenclatoare/api/judete/{county}          the county's localities [{denumire, cod, siruta}]
 *   https://webnom.anaf.ro/Nomenclatoare/api/judete/{county}/{cod}    the locality's streets  [{denumire, cod}]
 * The codes a declaration carries (cod_localit, cod_strada) are these "cod" values. ANAF checks them only after
 * filing, in its database, so the validator on this machine accepts any number, a 0 too. A lookup finds the code from
 * the name as a person writes it ("Voluntari", "Str. Constelatiei"); when the name matches no entry, or more than one,
 * there is no code and the caller says so. Answers are kept in memory and, for a week, in the user's easyforme.ro
 * folder (nomenclatoare/), so filling in a form again asks ANAF nothing.
 */
final class Nomenclatoare {

    static final String BASE = System.getenv().getOrDefault("ANAF_NOMENCLATOARE_URL", "https://webnom.anaf.ro/Nomenclatoare/api/");
    private static final Duration KEEP = Duration.ofDays(7);

    /** One entry of a list: its name as ANAF writes it and its code. */
    record Entry(String name, String code) {
    }

    private static final Map<String, List<Entry>> CACHE = new ConcurrentHashMap<>();

    private Nomenclatoare() {
    }

    /** The locality's code, or null when ANAF does not answer or the name is not found exactly once. */
    static Entry locality(String county, String name) {
        List<Entry> list = list("judete/" + county);
        return list == null ? null : matchLocality(list, name);
    }

    /** The street's code in that locality, or null. */
    static Entry street(String county, String localityCode, String name) {
        List<Entry> list = list("judete/" + county + "/" + localityCode);
        return list == null ? null : matchStreet(list, name);
    }

    // ------------------------------------------------------------------ matching

    // the kinds of locality ANAF adds to the name ("Voluntari Orş.", "Bragadiru Orş.", "Ploieşti Mun.")
    private static final Set<String> LOCALITY_KINDS = Set.of("MUN", "MUNICIPIUL", "ORS", "ORAS", "ORASUL", "COM", "COMUNA", "SAT", "SATUL");

    /**
     * The town itself wins over a village of the same name ("Voluntari Orş." over "Voluntari Sat - Orş. Voluntari"):
     * an entry whose name has no " - " is the town. For Bucharest the sector is the locality ("2 Sector - Mun.
     * Bucureşti"), found from "Sector 2" in the name.
     */
    static Entry matchLocality(List<Entry> list, String name) {
        String wanted = plain(name);
        java.util.regex.Matcher sector = java.util.regex.Pattern.compile("\\bSECTOR(?:UL)?\\s*([1-6])\\b").matcher(wanted);
        if (sector.find()) {
            for (Entry e : list) if (plain(e.name()).matches(sector.group(1) + "\\s+SECTOR\\b.*")) return e;
            return null;
        }
        String base = withoutKinds(wanted);
        List<Entry> found = new ArrayList<>();
        for (Entry e : list) if (withoutKinds(plain(e.name()).split(" - ")[0]).equals(base)) found.add(e);
        if (found.size() > 1) found.removeIf(e -> e.name().contains(" - "));
        return found.size() == 1 ? found.getFirst() : null;
    }

    // the kinds of street, as people write them and as ANAF does ("Str.", "Bld.", "Int.", "Şos.", "Pţa.")
    private static final Map<String, String> STREET_KINDS = Map.ofEntries(
            Map.entry("STR", "STR"), Map.entry("STRADA", "STR"),
            Map.entry("BD", "BLD"), Map.entry("BLD", "BLD"), Map.entry("BLVD", "BLD"), Map.entry("BULEVARDUL", "BLD"), Map.entry("B-DUL", "BLD"), Map.entry("BDUL", "BLD"),
            Map.entry("INT", "INT"), Map.entry("INTR", "INT"), Map.entry("INTRAREA", "INT"),
            Map.entry("AL", "ALEEA"), Map.entry("ALEEA", "ALEEA"),
            Map.entry("SOS", "SOS"), Map.entry("SOSEAUA", "SOS"),
            Map.entry("PTA", "PTA"), Map.entry("PIATA", "PTA"),
            Map.entry("DRM", "DRM"), Map.entry("DRUMUL", "DRM"),
            Map.entry("CAL", "CAL"), Map.entry("CALEA", "CAL"),
            Map.entry("PRL", "PRL"), Map.entry("PRELUNGIREA", "PRL"),
            Map.entry("SPL", "SPL"), Map.entry("SPLAIUL", "SPL"));

    /** The street by its name without the kind; when two kinds share the name, the kind written decides. */
    static Entry matchStreet(List<Entry> list, String name) {
        String[] wanted = street(plain(name));
        List<Entry> found = new ArrayList<>();
        for (Entry e : list) if (street(plain(e.name()))[1].equals(wanted[1])) found.add(e);
        if (found.size() > 1 && !wanted[0].isEmpty()) found.removeIf(e -> !street(plain(e.name()))[0].equals(wanted[0]));
        return found.size() == 1 ? found.getFirst() : null;
    }

    /** {kind or "", name}. */
    private static String[] street(String s) {
        String[] words = s.split(" ", 2);
        String kind = STREET_KINDS.get(words[0].replace(".", ""));
        if (kind != null && words.length == 2) return new String[]{kind, words[1].trim()};
        return new String[]{"", s};
    }

    private static String withoutKinds(String s) {
        List<String> kept = new ArrayList<>();
        for (String w : s.split(" ")) if (!LOCALITY_KINDS.contains(w.replace(".", ""))) kept.add(w);
        return String.join(" ", kept);
    }

    /** Upper case, without diacritics (ş and ș alike), dots kept only where they end a word, spaces single. */
    static String plain(String s) {
        String n = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9.\\- ]", " ").replaceAll("\\.(?=\\S)", ". ")
                .replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------------------------ ANAF and the cache

    private static List<Entry> list(String path) {
        List<Entry> known = CACHE.get(path);
        if (known != null) return known;
        File file = new File(new File(ro.incremental.anaf.common.AppDirs.dir(), "nomenclatoare"), path.replace('/', '_') + ".json");
        String json = null;
        try {
            if (file.isFile() && System.currentTimeMillis() - file.lastModified() < KEEP.toMillis()) json = Files.readString(file.toPath());
        } catch (Exception ignored) {
            // read again from ANAF
        }
        if (json == null) {
            try {
                HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
                HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(URI.create(BASE + path)).timeout(Duration.ofSeconds(20))
                        .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode() != 200) return null;
                json = new String(res.body(), StandardCharsets.UTF_8);
                List<Entry> parsed = parse(json);
                if (parsed == null || parsed.isEmpty()) return null;
                try {
                    Files.createDirectories(file.getParentFile().toPath());
                    Files.writeString(file.toPath(), json);
                } catch (Exception ignored) {
                    // kept in memory only
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                return null;   // no network, or ANAF does not answer: no code, the caller says so
            }
        }
        List<Entry> parsed = parse(json);
        if (parsed != null) CACHE.put(path, parsed);
        return parsed;
    }

    static List<Entry> parse(String json) {
        try {
            if (!(JsonParser.parse(json) instanceof JsonArray a)) return null;
            List<Entry> out = new ArrayList<>();
            for (Object x : a) if (x instanceof JsonObject o && !o.optString("cod").isBlank()) out.add(new Entry(o.optString("denumire").trim(), o.optString("cod").trim()));
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}
