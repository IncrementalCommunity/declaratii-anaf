/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import ro.incremental.anaf.mirror.Json;

import java.util.LinkedHashMap;

/** A JSON object for the service's answers: keys keep their order, toString() is the JSON text. */
public class JsonObject extends LinkedHashMap<String, Object> {

    public boolean has(String key) {
        return containsKey(key);
    }

    public String getString(String key) {
        return String.valueOf(get(key));
    }

    public String optString(String key) {
        Object v = get(key);
        return v == null ? "" : v.toString();
    }

    public JsonObject optJSONObject(String key) {
        return get(key) instanceof JsonObject o ? o : null;
    }

    public JsonObject getJSONObject(String key) {
        return (JsonObject) get(key);
    }

    @Override
    public String toString() {
        return Json.compact(this);
    }
}
