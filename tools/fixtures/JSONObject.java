package org.json;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Test-only data holder for the SDK stub. The fixtures use simple strings without escapes,
 * integers and booleans. This exercises the app's field mappings, not the platform parser.
 */
public class JSONObject {
    public static final Object NULL = new Object();
    final Map<String, Object> values = new LinkedHashMap<>();

    public JSONObject() {}
    public JSONObject(String text) throws JSONException {
        values.putAll(((JSONObject) new Fixture(text).read()).values);
    }
    public JSONObject put(String k, Object v) { values.put(k, v); return this; }
    public JSONObject put(String k, int v) { return put(k, Integer.valueOf(v)); }
    public JSONObject put(String k, long v) { return put(k, Long.valueOf(v)); }
    public JSONObject put(String k, boolean v) { return put(k, Boolean.valueOf(v)); }
    public boolean has(String k) { return values.containsKey(k); }
    public boolean isNull(String k) { return opt(k) == null || opt(k) == NULL; }
    public Object opt(String k) { return values.get(k); }
    public Iterator<String> keys() { return values.keySet().iterator(); }
    public String optString(String k, String fallback) { return has(k) ? opt(k).toString() : fallback; }
    public String optString(String k) { return optString(k, ""); }
    public boolean optBoolean(String k, boolean fallback) { return has(k) ? (boolean) opt(k) : fallback; }
    public int optInt(String k, int fallback) { return has(k) ? getInt(k) : fallback; }
    public long optLong(String k, long fallback) { return has(k) ? getLong(k) : fallback; }
    public double optDouble(String k, double fallback) { return has(k) ? getDouble(k) : fallback; }
    public long getLong(String k) { return ((Number) opt(k)).longValue(); }
    public int getInt(String k) { return ((Number) opt(k)).intValue(); }
    public double getDouble(String k) { return ((Number) opt(k)).doubleValue(); }
    public JSONObject optJSONObject(String k) { return opt(k) instanceof JSONObject o ? o : null; }
    public JSONObject getJSONObject(String k) { return optJSONObject(k); }
    public JSONArray optJSONArray(String k) { return (JSONArray) opt(k); }
    @Override public String toString() {
        return values.entrySet().stream().map(e -> Fixture.show(e.getKey()) + ":" + Fixture.show(e.getValue()))
                .collect(Collectors.joining(",", "{", "}"));
    }
}

final class Fixture {
    private final String text;
    private int pos;
    Fixture(String text) { this.text = text; }

    static String show(Object o) {
        if (!(o instanceof String)) return o.toString();
        if (o.toString().matches(".*[\"\\\\].*")) throw new AssertionError("Escaped fixture");
        return "\"" + o + "\"";
    }
    private char next() {
        while (Character.isWhitespace(text.charAt(pos))) pos++;
        return text.charAt(pos);
    }
    private boolean take(char c) {
        if (next() != c) return false;
        pos++;
        return true;
    }
    Object read() {
        if (take('{')) {
            JSONObject o = new JSONObject();
            if (take('}')) return o;
            do {
                String key = (String) read();
                if (!take(':')) throw new AssertionError("Missing colon");
                o.put(key, read());
            } while (take(','));
            if (!take('}')) throw new AssertionError("Unclosed object");
            return o;
        }
        if (take('[')) {
            JSONArray a = new JSONArray();
            if (take(']')) return a;
            do { a.put(read()); } while (take(','));
            if (!take(']')) throw new AssertionError("Unclosed array");
            return a;
        }
        if (take('"')) {
            int start = pos;
            pos = text.indexOf('"', pos) + 1;
            return text.substring(start, pos - 1);
        }
        int start = pos;
        while (pos < text.length() && ",}] \n\t".indexOf(text.charAt(pos)) < 0) pos++;
        String token = text.substring(start, pos);
        if (token.equals("true") || token.equals("false")) return Boolean.valueOf(token);
        return Long.valueOf(token);
    }
}
