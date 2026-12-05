package com.lyl.nojump.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TokenRegistry 的一次性消费语义测试。
 *
 * 不依赖设备、不依赖 Android 运行时：TokenRegistry 只用到 Intent 的类型（构造 Entry 时传 null），
 * 因此可以直接在 JVM 上跑，android.jar 只作为 classpath 里的类型来源。
 *
 * 编译与运行（在 jgfork 目录下）：
 *   javac -cp "build/classes;$ANDROID_SDK/platforms/android-36/android.jar" -d build/test test/TokenRegistryTest.java
 *   java  -cp "build/classes;build/test;$ANDROID_SDK/platforms/android-36/android.jar" com.lyl.nojump.core.TokenRegistryTest
 */
public final class TokenRegistryTest {

    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("TokenRegistry 一次性消费测试");
        singleConsume();
        concurrentConsume();
        expiredToken();
        discardAndMissing();
        capacity();
        System.out.println("结果: " + pass + " passed, " + fail + " failed");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static String put(String caller, String target) {
        return TokenRegistry.put(null, null, caller, target, "h", false, 1000, 1, 1000, 1);
    }

    /** 单线程：第一次成功，第二次必须失败 */
    private static void singleConsume() {
        String token = put("com.a", "com.b");
        TokenRegistry.Entry first = TokenRegistry.consume(token);
        TokenRegistry.Entry second = TokenRegistry.consume(token);
        check("首次消费成功", first != null && "com.b".equals(first.targetPkg));
        check("二次消费失败", second == null);
        check("条目已从表中移除", TokenRegistry.get(token) == null);
    }

    /** 多线程：同一个 token 最多一个线程拿到 */
    private static void concurrentConsume() throws Exception {
        for (int round = 0; round < 200; round++) {
            final String token = put("com.a", "com.b");
            final int n = 8;
            final CountDownLatch start = new CountDownLatch(1);
            final CountDownLatch done = new CountDownLatch(n);
            final AtomicInteger won = new AtomicInteger();
            for (int i = 0; i < n; i++) {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            start.await();
                            if (TokenRegistry.consume(token) != null) {
                                won.incrementAndGet();
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            done.countDown();
                        }
                    }
                });
                t.setDaemon(true);
                t.start();
            }
            start.countDown();
            done.await();
            if (won.get() != 1) {
                check("并发消费第 " + round + " 轮恰好一次（实际 " + won.get() + "）", false);
                return;
            }
        }
        check("并发消费 200 轮 x 8 线程，每轮恰好一次", true);
    }

    /** 过期条目：get / consume 都拿不到，且会被清理掉 */
    private static void expiredToken() throws Exception {
        // 直接构造一条 6 分钟前（TTL=5 分钟）的条目塞进表里
        Constructor<TokenRegistry.Entry> c = TokenRegistry.Entry.class.getDeclaredConstructor(
                Object.class, android.content.Intent.class, String.class, String.class,
                String.class, boolean.class, long.class, int.class, int.class, int.class, int.class);
        c.setAccessible(true);
        TokenRegistry.Entry old = c.newInstance(null, null, "com.old", "com.old.target", "h", false,
                System.currentTimeMillis() - 360000L, 1000, 1, 1000, 1);
        map().put("expired00000000", old);
        check("过期 token 消费失败", TokenRegistry.consume("expired00000000") == null);
        check("过期 token 已清理", map().get("expired00000000") == null);
    }

    /** 不存在 / 空 / 格式错的 token 不能抛异常；discard 之后也消费不到 */
    private static void discardAndMissing() {
        check("null token 返回 null", TokenRegistry.consume(null) == null);
        check("空串 token 返回 null", TokenRegistry.consume("") == null);
        check("乱码 token 返回 null", TokenRegistry.consume("zzzz-not-a-token") == null);
        String token = put("com.a", "com.b");
        check("discard 返回 true", TokenRegistry.discard(token));
        check("discard 后消费失败", TokenRegistry.consume(token) == null);
        check("重复 discard 返回 false", !TokenRegistry.discard(token));
    }

    /** 容量上限：不会无限增长，且不会把刚写进去的那条淘汰掉 */
    private static void capacity() {
        map().clear();
        String last = null;
        for (int i = 0; i < 40; i++) {
            last = put("com.a" + i, "com.b" + i);
        }
        check("容量不超过 16（实际 " + map().size() + "）", map().size() <= 16);
        check("最新一条仍在表中", TokenRegistry.consume(last) != null);
    }

    @SuppressWarnings("unchecked")
    private static LinkedHashMap<String, TokenRegistry.Entry> map() {
        try {
            Field f = TokenRegistry.class.getDeclaredField("MAP");
            f.setAccessible(true);
            return (LinkedHashMap<String, TokenRegistry.Entry>) f.get(null);
        } catch (Throwable th) {
            throw new RuntimeException(th);
        }
    }

    private TokenRegistryTest() {
    }
}
