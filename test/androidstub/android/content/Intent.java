package android.content;

/**
 * 测试桩：Intent 的最小可用实现。
 *
 * <p>只覆盖 Engine 判定链真正读到的那几个字段（package / component / action / data / flags /
 * extras）。不模拟 Intent 的解析、过滤、隐式匹配 —— 那些由 PkgCache 的测试钩子代劳。
 */
public class Intent {
    public static final String ACTION_MAIN = "android.intent.action.MAIN";
    public static final String ACTION_VIEW = "android.intent.action.VIEW";
    public static final String ACTION_CHOOSER = "android.intent.action.CHOOSER";
    public static final String ACTION_SEND = "android.intent.action.SEND";
    public static final String ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE";
    public static final String CATEGORY_HOME = "android.intent.category.HOME";

    private int flags;
    private String action;
    private String pkg;
    private android.net.Uri data;
    private String type;
    private ComponentName component;
    private final java.util.HashMap<String, Object> extras = new java.util.HashMap<String, Object>();

    public Intent() {
    }

    public Intent(Intent other) {
        if (other != null) {
            this.flags = other.flags;
            this.action = other.action;
            this.pkg = other.pkg;
            this.data = other.data;
            this.type = other.type;
            this.component = other.component;
            this.extras.putAll(other.extras);
        }
    }

    public Intent(String strAction) {
        this.action = strAction;
    }

    public int getFlags() {
        return this.flags;
    }

    public Intent setFlags(int i) {
        this.flags = i;
        return this;
    }

    public Intent addFlags(int i) {
        this.flags |= i;
        return this;
    }

    public String getAction() {
        return this.action;
    }

    public Intent setAction(String str) {
        this.action = str;
        return this;
    }

    public String getPackage() {
        return this.pkg;
    }

    public Intent setPackage(String str) {
        this.pkg = str;
        return this;
    }

    public ComponentName getComponent() {
        return this.component;
    }

    public Intent setComponent(ComponentName componentName) {
        this.component = componentName;
        return this;
    }

    public Intent setClassName(String strPkg, String strClass) {
        this.component = new ComponentName(strPkg, strClass);
        return this;
    }

    public Intent setData(android.net.Uri uri) {
        this.data = uri;
        return this;
    }

    public String getDataString() {
        return this.data == null ? null : this.data.toString();
    }

    public android.net.Uri getData() {
        return this.data;
    }

    public String getType() {
        return this.type;
    }

    public Intent setType(String str) {
        this.type = str;
        return this;
    }

    public ClipData getClipData() {
        return null;
    }

    public Intent putExtra(String str, int i) {
        this.extras.put(str, Integer.valueOf(i));
        return this;
    }

    public Intent putExtra(String str, boolean z) {
        this.extras.put(str, Boolean.valueOf(z));
        return this;
    }

    public Intent putExtra(String str, String str2) {
        this.extras.put(str, str2);
        return this;
    }

    public boolean hasExtra(String str) {
        return this.extras.containsKey(str);
    }

    public int getIntExtra(String str, int i) {
        Object value = this.extras.get(str);
        return value instanceof Integer ? ((Integer) value).intValue() : i;
    }

    public boolean getBooleanExtra(String str, boolean z) {
        Object value = this.extras.get(str);
        return value instanceof Boolean ? ((Boolean) value).booleanValue() : z;
    }

    public String getStringExtra(String str) {
        Object value = this.extras.get(str);
        return value instanceof String ? (String) value : null;
    }

    public java.util.Set<String> extraKeys() {
        return this.extras.keySet();
    }

    /** 判定链的 Chooser 缓存键要读 categories；桩里不支持设置，固定空集合 */
    public java.util.Set<String> getCategories() {
        return new java.util.HashSet<String>();
    }

    @Override
    public String toString() {
        return "Intent{action=" + this.action + ", pkg=" + this.pkg + ", flags=0x"
                + Integer.toHexString(this.flags) + "}";
    }
}
