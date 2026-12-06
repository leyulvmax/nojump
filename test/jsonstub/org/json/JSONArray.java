package org.json;

import java.util.ArrayList;
import java.util.List;

/**
 * 测试桩：行为正确的 org.json.JSONArray 最小实现。
 *
 * 原桩同样是空壳（put 不存、length 恒 0），规则导入导出里数组一旦用它就测不出问题。
 * 只用于 test/，不参与 APK 构建。
 */
public class JSONArray {

    private final List<Object> list = new ArrayList<Object>();

    public JSONArray() {
    }

    public JSONArray(String str) throws JSONException {
        Object parsed = new Parser(str).parseDocument();
        if (!(parsed instanceof List)) {
            throw new JSONException("不是 JSON 数组");
        }
        @SuppressWarnings("unchecked")
        List<Object> other = (List<Object>) parsed;
        for (Object item : other) {
            // 嵌套的对象/数组要换成 JSONObject / JSONArray（Parser 只给裸 Map / List）
            this.list.add(JSONObject.wrap(item));
        }
    }

    public JSONArray put(Object obj) {
        this.list.add(obj == null ? JSONObject.NULL : obj);
        return this;
    }

    public JSONArray put(boolean z) {
        return put(Boolean.valueOf(z));
    }

    public JSONArray put(int i) {
        return put(Long.valueOf(i));
    }

    public JSONArray put(long j) {
        return put(Long.valueOf(j));
    }

    public JSONArray put(double d) {
        return put(Double.valueOf(d));
    }

    public int length() {
        return this.list.size();
    }

    public boolean isNull(int i) {
        Object value = opt(i);
        return value == null || value == JSONObject.NULL;
    }

    public Object opt(int i) {
        if (i < 0 || i >= this.list.size()) {
            return null;
        }
        return this.list.get(i);
    }

    public Object get(int i) throws JSONException {
        if (i < 0 || i >= this.list.size()) {
            throw new JSONException("下标越界: " + i);
        }
        return this.list.get(i);
    }

    public String optString(int i) {
        return optString(i, "");
    }

    public String optString(int i, String str) {
        Object value = opt(i);
        if (value == null || value == JSONObject.NULL) {
            return str;
        }
        return String.valueOf(value);
    }

    public String getString(int i) throws JSONException {
        Object value = get(i);
        if (!(value instanceof String)) {
            throw new JSONException("不是字符串: " + i);
        }
        return (String) value;
    }

    public int optInt(int i) {
        return optInt(i, 0);
    }

    public int optInt(int i, int i2) {
        Object value = opt(i);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        return i2;
    }

    public int getInt(int i) throws JSONException {
        Object value = get(i);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        throw new JSONException("不是整数: " + i);
    }

    public long optLong(int i) {
        return optLong(i, 0L);
    }

    public long optLong(int i, long j) {
        Object value = opt(i);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        return j;
    }

    public boolean optBoolean(int i) {
        return optBoolean(i, false);
    }

    public boolean optBoolean(int i, boolean z) {
        Object value = opt(i);
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        return z;
    }

    public JSONObject optJSONObject(int i) {
        Object value = opt(i);
        return value instanceof JSONObject ? (JSONObject) value : null;
    }

    public JSONObject getJSONObject(int i) throws JSONException {
        Object value = get(i);
        if (!(value instanceof JSONObject)) {
            throw new JSONException("不是对象: " + i);
        }
        return (JSONObject) value;
    }

    public JSONArray optJSONArray(int i) {
        Object value = opt(i);
        return value instanceof JSONArray ? (JSONArray) value : null;
    }

    public JSONArray getJSONArray(int i) throws JSONException {
        Object value = get(i);
        if (!(value instanceof JSONArray)) {
            throw new JSONException("不是数组: " + i);
        }
        return (JSONArray) value;
    }

    @Override
    public String toString() {
        return toString(0);
    }

    public String toString(int indent) {
        try {
            StringBuilder sb = new StringBuilder();
            write(sb, indent, 0);
            return sb.toString();
        } catch (JSONException e) {
            return "[]";
        }
    }

    void write(StringBuilder sb, int indent, int depth) throws JSONException {
        if (this.list.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append('[');
        for (int i = 0; i < this.list.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            JSONObject.newline(sb, indent, depth + 1);
            JSONObject.value(sb, this.list.get(i), indent, depth + 1);
        }
        JSONObject.newline(sb, indent, depth);
        sb.append(']');
    }
}
