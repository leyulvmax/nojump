package com.lyl.nojump.core;

/* JADX INFO: loaded from: classes.dex */
public final class HostKey {
    private HostKey() {
    }

    public static String display(String str) {
        String strOf = of(str);
        return strOf == null ? "" : strOf;
    }

    public static String of(String str) {
        int iIndexOf;
        if (str == null || (iIndexOf = str.indexOf("://")) <= 0) {
            return null;
        }
        String strSubstring = str.substring(0, iIndexOf);
        String strSubstring2 = str.substring(iIndexOf + 3);
        int length = strSubstring2.length();
        int iIndexOf2 = strSubstring2.indexOf(63);
        if (iIndexOf2 >= 0 && iIndexOf2 < length) {
            length = iIndexOf2;
        }
        int iIndexOf3 = strSubstring2.indexOf(35);
        if (iIndexOf3 >= 0 && iIndexOf3 < length) {
            length = iIndexOf3;
        }
        if (length < strSubstring2.length()) {
            strSubstring2 = strSubstring2.substring(0, length);
        }
        if (strSubstring2.isEmpty()) {
            return null;
        }
        if (!"http".equalsIgnoreCase(strSubstring) && !"https".equalsIgnoreCase(strSubstring)) {
            StringBuilder sbAppend = new StringBuilder(strSubstring.toLowerCase()).append("://");
            String[] strArrSplit = strSubstring2.split("/");
            int iMin = Math.min(strArrSplit.length, 3);
            for (int i = 0; i < iMin; i++) {
                if (i > 0) {
                    sbAppend.append('/');
                }
                sbAppend.append(strArrSplit[i]);
            }
            return sbAppend.toString();
        }
        int iIndexOf4 = strSubstring2.indexOf(47);
        if (iIndexOf4 >= 0) {
            strSubstring2 = strSubstring2.substring(0, iIndexOf4);
        }
        int iIndexOf5 = strSubstring2.indexOf(64);
        if (iIndexOf5 >= 0) {
            strSubstring2 = strSubstring2.substring(iIndexOf5 + 1);
        }
        int iIndexOf6 = strSubstring2.indexOf(58);
        if (iIndexOf6 >= 0) {
            strSubstring2 = strSubstring2.substring(0, iIndexOf6);
        }
        if (strSubstring2.isEmpty()) {
            return null;
        }
        return strSubstring2;
    }
}
