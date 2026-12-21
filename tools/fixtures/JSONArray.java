package org.json;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

// JVM fixtures only. See JSONObject.
public class JSONArray {
    final List<Object> values = new ArrayList<>();
    public JSONArray() {}
    public JSONArray(String text) throws JSONException {
        values.addAll(((JSONArray) new Fixture(text).read()).values);
    }
    public JSONArray put(Object value) { values.add(value); return this; }
    public int length() { return values.size(); }
    public Object opt(int i) { return values.get(i); }
    public JSONObject optJSONObject(int i) { return (JSONObject) opt(i); }
    public JSONObject getJSONObject(int i) { return optJSONObject(i); }
    @Override public String toString() {
        return values.stream().map(Fixture::show).collect(Collectors.joining(",", "[", "]"));
    }
}
