package com.lyl.nojump.core;

/* JADX INFO: loaded from: classes.dex */
public final class Decision {
    public static final int ALLOW = 0;
    public static final int ASK = 1;
    public static final int BLOCK = 2;
    public final int action;
    /** 目标 Activity 全类名，可能为 null（隐式 Intent 没有确定页面） */
    public final String act;
    public final String host;
    public final String reason;
    public final String targetPkg;

    public Decision(int i, String str, String str2, String str3) {
        this(i, str, str2, str3, null);
    }

    public Decision(int i, String str, String str2, String str3, String str4) {
        this.action = i;
        this.reason = str;
        this.targetPkg = str2;
        this.host = str3;
        this.act = str4;
    }

    public static Decision allow(String str, String str2, String str3) {
        return new Decision(0, str, str2, str3);
    }

    public static Decision allow(String str, String str2, String str3, String str4) {
        return new Decision(0, str, str2, str3, str4);
    }

    public static Decision ask(String str, String str2, String str3) {
        return new Decision(1, str, str2, str3);
    }

    public static Decision ask(String str, String str2, String str3, String str4) {
        return new Decision(1, str, str2, str3, str4);
    }

    public static Decision block(String str, String str2, String str3) {
        return new Decision(2, str, str2, str3);
    }

    public static Decision block(String str, String str2, String str3, String str4) {
        return new Decision(2, str, str2, str3, str4);
    }
}
