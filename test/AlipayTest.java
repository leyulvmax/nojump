package com.lyl.nojump.core;

/**
 * 支付宝「收银台」判据测试（不需要设备）。
 *
 * 编译与运行（在 jgfork 目录下）：
 *   javac -cp "build/classes;C:/Users/ikun/Android/Sdk/platforms/android-36/android.jar" -d build/test test/AlipayTest.java
 *   java  -cp "build/classes;build/test;C:/Users/ikun/Android/Sdk/platforms/android-36/android.jar" com.lyl.nojump.core.AlipayTest
 */
public final class AlipayTest {
    private static int pass;

    private static void check(boolean z, String str) {
        if (!z) {
            throw new AssertionError("FAIL: " + str);
        }
        pass++;
    }

    public static void main(String[] args) {
        // 扫一扫 / 付款码：这是唯一还免确认的入口
        check(Engine.isAlipayCashierUri("alipays://platformapi/startapp?saId=10000007&qrcode=x"), "scan saId");
        check(Engine.isAlipayCashierUri("alipayqr://platformapi/startapp?saId=10000007"), "alipayqr scheme");

        // appId=20000067 曾经当收银台放行，但广告（波点音乐实测）就用它，必须照常询问
        check(!Engine.isAlipayCashierUri("alipays://platformapi/startapp?appId=20000067"), "ad uses cashier appId");
        check(!Engine.isAlipayCashierUri("alipays://platformapi/startapp?appId=20000067&url=x"), "ad uses cashier appId + url");

        // 广告 / 生活号 / 小程序：不是收银台，应该照常询问
        check(!Engine.isAlipayCashierUri("alipays://platformapi/startapp?appId=20000001"), "ad appId");
        check(!Engine.isAlipayCashierUri("alipays://platformapi/startapp?appId=200011235&chInfo=ad"), "ad chInfo");
        check(!Engine.isAlipayCashierUri("alipays://platformapi/startapp?appId=66666677"), "life account");
        check(!Engine.isAlipayCashierUri("alipays://platformapi/startapp"), "bare startapp");
        check(!Engine.isAlipayCashierUri("alipays://platformapi/startapp?saId=100000070"), "longer saId is not scan");
        check(!Engine.isAlipayCashierUri(null), "null");
        check(!Engine.isAlipayCashierUri(""), "empty");

        System.out.println("ALL PASS (" + pass + " checks)");
    }
}
