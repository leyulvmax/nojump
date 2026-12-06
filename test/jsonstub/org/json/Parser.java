package org.json;

/**
 * 测试桩用的 JSON 解析器（包内可见，不参与 APK 构建）。
 *
 * 只支持 JSON 标准里实际用到的部分：对象、数组、字符串、整数/浮点、true/false/null。
 * 与 Android org.json 的差别：不校验重复键、不保留原文格式，够本项目的规则文件与
 * 诊断记录往返使用。
 */
final class Parser {
    private final String src;
    private int pos;

    Parser(String str) {
        this.src = str == null ? "" : str;
        this.pos = 0;
    }

    /** 解析整段文本，尾部只允许空白 */
    Object parseDocument() throws JSONException {
        Object value = parseValue();
        skipWs();
        if (pos < src.length()) {
            throw err("多余的内容");
        }
        return value;
    }

    private Object parseValue() throws JSONException {
        skipWs();
        if (pos >= src.length()) {
            throw err("意外结束");
        }
        char c = src.charAt(pos);
        if (c == '{') {
            return parseObject();
        }
        if (c == '[') {
            return parseArray();
        }
        if (c == '"' || c == '\'') {
            return parseString(c);
        }
        if (c == 't') {
            expect("true");
            return Boolean.TRUE;
        }
        if (c == 'f') {
            expect("false");
            return Boolean.FALSE;
        }
        if (c == 'n') {
            expect("null");
            return JSONObject.NULL;
        }
        return parseNumber();
    }

    private java.util.Map<String, Object> parseObject() throws JSONException {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<String, Object>();
        pos++; // {
        skipWs();
        if (pos < src.length() && src.charAt(pos) == '}') {
            pos++;
            return map;
        }
        while (true) {
            skipWs();
            if (pos >= src.length() || (src.charAt(pos) != '"' && src.charAt(pos) != '\'')) {
                throw err("键必须是字符串");
            }
            String key = parseString(src.charAt(pos));
            skipWs();
            if (pos >= src.length() || src.charAt(pos) != ':') {
                throw err("缺少冒号");
            }
            pos++;
            Object value = parseValue();
            map.put(key, value);
            skipWs();
            if (pos >= src.length()) {
                throw err("对象没有闭合");
            }
            char c = src.charAt(pos);
            if (c == ',') {
                pos++;
                continue;
            }
            if (c == '}') {
                pos++;
                return map;
            }
            throw err("对象里出现意外字符");
        }
    }

    private java.util.List<Object> parseArray() throws JSONException {
        java.util.List<Object> list = new java.util.ArrayList<Object>();
        pos++; // [
        skipWs();
        if (pos < src.length() && src.charAt(pos) == ']') {
            pos++;
            return list;
        }
        while (true) {
            list.add(parseValue());
            skipWs();
            if (pos >= src.length()) {
                throw err("数组没有闭合");
            }
            char c = src.charAt(pos);
            if (c == ',') {
                pos++;
                continue;
            }
            if (c == ']') {
                pos++;
                return list;
            }
            throw err("数组里出现意外字符");
        }
    }

    private String parseString(char quote) throws JSONException {
        pos++; // 开引号
        StringBuilder sb = new StringBuilder();
        while (pos < src.length()) {
            char c = src.charAt(pos++);
            if (c == quote) {
                return sb.toString();
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            if (pos >= src.length()) {
                break;
            }
            char e = src.charAt(pos++);
            switch (e) {
                case '"':
                case '\'':
                case '\\':
                case '/':
                    sb.append(e);
                    break;
                case 'b':
                    sb.append('\b');
                    break;
                case 'f':
                    sb.append('\f');
                    break;
                case 'n':
                    sb.append('\n');
                    break;
                case 'r':
                    sb.append('\r');
                    break;
                case 't':
                    sb.append('\t');
                    break;
                case 'u':
                    if (pos + 4 > src.length()) {
                        throw err("\\u 转义不完整");
                    }
                    sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                    pos += 4;
                    break;
                default:
                    throw err("未知转义");
            }
        }
        throw err("字符串没有闭合");
    }

    private Object parseNumber() throws JSONException {
        int start = pos;
        if (pos < src.length() && (src.charAt(pos) == '-' || src.charAt(pos) == '+')) {
            pos++;
        }
        boolean dot = false;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c >= '0' && c <= '9') {
                pos++;
            } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                dot = dot || c == '.' || c == 'e' || c == 'E';
                pos++;
            } else {
                break;
            }
        }
        String num = src.substring(start, pos);
        if (num.isEmpty() || "-".equals(num) || "+".equals(num)) {
            throw err("不是合法数字");
        }
        try {
            if (dot) {
                return Double.valueOf(num);
            }
            return Long.valueOf(num);
        } catch (NumberFormatException e) {
            throw err("数字格式错误: " + num);
        }
    }

    private void expect(String word) throws JSONException {
        if (!src.startsWith(word, pos)) {
            throw err("期望 " + word);
        }
        pos += word.length();
    }

    private void skipWs() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                pos++;
            } else {
                break;
            }
        }
    }

    private JSONException err(String msg) {
        return new JSONException(msg + "（位置 " + pos + "）");
    }
}
