package org.json;

/**
 * 测试桩：与 Android org.json 同名的异常类型。
 *
 * 原桩只有 String 构造，源码里 `new JSONException(msg, th)` 这种包装用法编不过。
 * 只用于 test/，不参与 APK 构建。
 */
public class JSONException extends Exception {
    public JSONException(String str) {
        super(str);
    }

    public JSONException(String str, Throwable th) {
        super(str, th);
    }

    public JSONException(Throwable th) {
        super(th);
    }
}
