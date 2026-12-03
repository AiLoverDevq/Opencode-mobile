package dev.openport.mobile;

import org.json.JSONArray;
import org.json.JSONObject;

/** Small explicit JSON helpers shared by the provider adapters and tools. */
final class Json {
    private Json() {}
    static JSONObject obj(Object... pairs) {
        try {
            JSONObject result = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
            return result;
        } catch (org.json.JSONException e) { throw new IllegalArgumentException(e); }
    }
    static JSONArray arr(Object... values) {
        JSONArray result = new JSONArray();
        for (Object value : values) result.put(value);
        return result;
    }
}
