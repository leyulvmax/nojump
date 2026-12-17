package android.net;

/**
 * 测试桩：解析出 scheme / host 的极简 Uri。
 *
 * <p>真实 Uri 的解析规则复杂得多，但 Engine 判定链只读 scheme 和 host，
 * 而且 host 那条路径最终走的是 {@code Intent.getDataString()}（见 HostKey），
 * 所以这里保留原始字符串、按需切出 scheme/host 就够了。
 */
public class Uri {
    private final String raw;

    private Uri(String str) {
        this.raw = str;
    }

    public static Uri parse(String str) {
        return str == null ? null : new Uri(str);
    }

    public String getScheme() {
        int i = this.raw.indexOf("://");
        return i > 0 ? this.raw.substring(0, i).toLowerCase(java.util.Locale.US) : null;
    }

    public String getHost() {
        int i = this.raw.indexOf("://");
        if (i <= 0) {
            return null;
        }
        String rest = this.raw.substring(i + 3);
        int end = rest.length();
        for (int k = 0; k < rest.length(); k++) {
            char c = rest.charAt(k);
            if (c == '/' || c == '?' || c == '#') {
                end = k;
                break;
            }
        }
        String authority = rest.substring(0, end);
        int at = authority.indexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        int colon = authority.indexOf(':');
        if (colon >= 0) {
            authority = authority.substring(0, colon);
        }
        return authority.isEmpty() ? null : authority;
    }

    public String getSchemeSpecificPart() {
        int i = this.raw.indexOf("://");
        return i > 0 ? this.raw.substring(i + 3) : null;
    }

    /** 路径部分（含开头的 /，不含 ?query / #fragment）；没有路径返回空串。 */
    public String getPath() {
        int i = this.raw.indexOf("://");
        if (i <= 0) {
            return null;
        }
        String rest = this.raw.substring(i + 3);
        int slash = rest.indexOf('/');
        if (slash < 0) {
            return "";
        }
        int end = rest.length();
        for (int k = slash; k < rest.length(); k++) {
            char c = rest.charAt(k);
            if (c == '?' || c == '#') {
                end = k;
                break;
            }
        }
        return rest.substring(slash, end);
    }

    @Override
    public String toString() {
        return this.raw;
    }
}
