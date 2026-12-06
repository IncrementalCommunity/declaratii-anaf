package ro.incremental.anaf.declaratii;

import ro.incremental.anaf.mirror.Json;

import java.util.ArrayList;
import java.util.Collection;

/** A JSON array for the service's answers; toString() is the JSON text. */
public class JsonArray extends ArrayList<Object> {

    public JsonArray() {
    }

    public JsonArray(Collection<?> items) {
        super(items);
    }

    public JsonArray put(Object value) {
        add(value);
        return this;
    }

    public int length() {
        return size();
    }

    @Override
    public String toString() {
        return Json.compact(this);
    }
}
