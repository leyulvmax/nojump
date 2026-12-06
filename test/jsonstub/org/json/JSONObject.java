package org.json;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 测试桩：行为正确的 org.json.JSONObject 最小实现。
 *
 * 原桩是空壳（put 不存、toString 恒返回 "{}"），用它验规则导入导出、诊断读取只会得到假结果。
 * 这里的语义对齐 Android org.json：键保序、字符串不带引号、toString 输出标准 JSON。
 * 只用于 test/，不参与 APK 构建（build.sh 只编 src/）。
 */
public class JSONObject {

    /** 与 Android 同名的 null 占位：能放进集合，序列化成 null */
    public static final Object NULL = new Object() {
        @Override
        public boolean equals(Object obj) {
            return obj == this || obj == null;
        }

        @Override
        public int hashCode() {
            return 0;
        }

        @Override
        public String toString() {
            return "null";
        }
    };

    private final Map<String, Object> map = new LinkedHashMap<String, Object>();

    public JSONObject() {
    }

    public JSONObject(String str) throws JSONException {
        Object parsed = new Parser(str).parseDocument();
        if (!(parsed instanceof Map)) {
            throw new JSONException("不是 JSON 对象");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> other = (Map<String, Object>) parsed;
        for (Map.Entry<String, Object> entry : other.entrySet()) {
            this.map.put(entry.getKey(), wrap(entry.getValue()));
        }
    }

    /**
     * 把 Parser 产出的裸 Map / List 换成 JSONObject / JSONArray。
     *
     * <p>不做这一步的话，`optJSONArray("rules")` 恒为 null（值是个 ArrayList），
     * 于是「解析出来的规则全被忽略」而测试还以为是通过的 —— 这正是以前空壳桩埋下的坑。
     */
    static Object wrap(Object value) {
        if (value instanceof Map) {
            JSONObject obj = new JSONObject();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                obj.map.put(String.valueOf(entry.getKey()), wrap(entry.getValue()));
            }
            return obj;
        }
        if (value instanceof java.util.List) {
            JSONArray array = new JSONArray();
            for (Object item : (java.util.List<?>) value) {
                array.put(wrap(item));
            }
            return array;
        }
        return value;
    }

    // ---- 写入 ----

    public JSONObject put(String str, Object obj) throws JSONException {
        if (str == null) {
            throw new JSONException("键不能为空");
        }
        if (obj == null) {
            this.map.put(str, NULL);
        } else {
            this.map.put(str, obj);
        }
        return this;
    }

    public JSONObject put(String str, boolean z) throws JSONException {
        return put(str, Boolean.valueOf(z));
    }

    public JSONObject put(String str, int i) throws JSONException {
        return put(str, Long.valueOf(i));
    }

    public JSONObject put(String str, long j) throws JSONException {
        return put(str, Long.valueOf(j));
    }

    public JSONObject put(String str, double d) throws JSONException {
        return put(str, Double.valueOf(d));
    }

    public JSONObject remove(String str) {
        this.map.remove(str);
        return this;
    }

    // ---- 查询 ----

    public boolean has(String str) {
        return this.map.containsKey(str);
    }

    public boolean isNull(String str) {
        Object value = this.map.get(str);
        return value == null || value == NULL;
    }

    public int length() {
        return this.map.size();
    }

    public Iterator<String> keys() {
        return this.map.keySet().iterator();
    }

    public Object opt(String str) {
        return this.map.get(str);
    }

    public Object get(String str) throws JSONException {
        Object value = this.map.get(str);
        if (value == null) {
            throw new JSONException("没有这个键: " + str);
        }
        return value;
    }

    public String optString(String str) {
        return optString(str, "");
    }

    public String optString(String str, String str2) {
        Object value = this.map.get(str);
        if (value == null || value == NULL) {
            return str2;
        }
        return String.valueOf(value);
    }

    public String getString(String str) throws JSONException {
        Object value = get(str);
        if (!(value instanceof String)) {
            throw new JSONException("不是字符串: " + str);
        }
        return (String) value;
    }

    public int optInt(String str) {
        return optInt(str, 0);
    }

    public int optInt(String str, int i) {
        long j = optLong(str, i);
        return (int) j;
    }

    public int getInt(String str) throws JSONException {
        Object value = get(str);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof String) {
            try {
                return Integer.parseInt((String) value);
            } catch (NumberFormatException e) {
                throw new JSONException("不是整数: " + str);
            }
        }
        throw new JSONException("不是整数: " + str);
    }

    public long optLong(String str) {
        return optLong(str, 0L);
    }

    public long optLong(String str, long j) {
        Object value = this.map.get(str);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong((String) value);
            } catch (NumberFormatException unused) {
                return j;
            }
        }
        return j;
    }

    public long getLong(String str) throws JSONException {
        Object value = get(str);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong((String) value);
            } catch (NumberFormatException e) {
                throw new JSONException("不是长整数: " + str);
            }
        }
        throw new JSONException("不是长整数: " + str);
    }

    public double optDouble(String str) {
        return optDouble(str, Double.NaN);
    }

    public double optDouble(String str, double d) {
        Object value = this.map.get(str);
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble((String) value);
            } catch (NumberFormatException unused) {
                return d;
            }
        }
        return d;
    }

    public boolean optBoolean(String str) {
        return optBoolean(str, false);
    }

    public boolean optBoolean(String str, boolean z) {
        Object value = this.map.get(str);
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        if (value instanceof String) {
            String text = ((String) value).trim();
            if ("true".equalsIgnoreCase(text)) {
                return true;
            }
            if ("false".equalsIgnoreCase(text)) {
                return false;
            }
        }
        return z;
    }

    public boolean getBoolean(String str) throws JSONException {
        Object value = get(str);
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        throw new JSONException("不是布尔值: " + str);
    }

    public JSONObject optJSONObject(String str) {
        Object value = this.map.get(str);
        return value instanceof JSONObject ? (JSONObject) value : null;
    }

    public JSONObject getJSONObject(String str) throws JSONException {
        Object value = get(str);
        if (!(value instanceof JSONObject)) {
            throw new JSONException("不是对象: " + str);
        }
        return (JSONObject) value;
    }

    public JSONArray optJSONArray(String str) {
        Object value = this.map.get(str);
        return value instanceof JSONArray ? (JSONArray) value : null;
    }

    public JSONArray getJSONArray(String str) throws JSONException {
        Object value = get(str);
        if (!(value instanceof JSONArray)) {
            throw new JSONException("不是数组: " + str);
        }
        return (JSONArray) value;
    }

    // ---- 序列化 ----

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
            return "{}";
        }
    }

    void write(StringBuilder sb, int indent, int depth) throws JSONException {
        if (this.map.isEmpty()) {
            sb.append("{}");
            return;
        }
        sb.append('{');
        boolean first = true;
        for (Map.Entry<String, Object> entry : this.map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            newline(sb, indent, depth + 1);
            quote(sb, entry.getKey());
            sb.append(':');
            if (indent > 0) {
                sb.append(' ');
            }
            value(sb, entry.getValue(), indent, depth + 1);
        }
        newline(sb, indent, depth);
        sb.append('}');
    }

    static void newline(StringBuilder sb, int indent, int depth) {
        if (indent <= 0) {
            return;
        }
        sb.append('\n');
        for (int i = 0; i < indent * depth; i++) {
            sb.append(' ');
        }
    }

    static void quote(StringBuilder sb, String str) {
        sb.append('"');
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", Integer.valueOf(c)));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    static void value(StringBuilder sb, Object obj, int indent, int depth) throws JSONException {
        if (obj == null || obj == NULL) {
            sb.append("null");
            return;
        }
        if (obj instanceof String) {
            quote(sb, (String) obj);
            return;
        }
        if (obj instanceof JSONObject) {
            ((JSONObject) obj).write(sb, indent, depth);
            return;
        }
        if (obj instanceof JSONArray) {
            ((JSONArray) obj).write(sb, indent, depth);
            return;
        }
        if (obj instanceof Boolean) {
            sb.append(((Boolean) obj).booleanValue() ? "true" : "false");
            return;
        }
        if (obj instanceof Number) {
            double d = ((Number) obj).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new JSONException("不支持的数字: " + obj);
            }
            sb.append(obj.toString());
            return;
        }
        quote(sb, String.valueOf(obj));
    }
}
