package android.content;

/** 测试桩：ComponentName 的包名/类名两个字段 */
public class ComponentName {
    private final String pkg;
    private final String cls;

    public ComponentName(String strPkg, String strClass) {
        this.pkg = strPkg;
        this.cls = strClass;
    }

    public String getPackageName() {
        return this.pkg;
    }

    public String getClassName() {
        return this.cls;
    }

    @Override
    public String toString() {
        return this.pkg + "/" + this.cls;
    }
}
