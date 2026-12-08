import com.lyl.nojump.data.PackMeta;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * PackMeta 的路径安全测试（v15 §10.2 / §10.3，对应 T92-T97、T126-T128、T137）。
 *
 * <p>全部跑<b>真实文件系统</b>（临时目录），不用内存适配器 ——
 * 内存适配器体现不了 createDirectory / NOFOLLOW / 符号链接的真实行为。
 */
public final class PackPathTest {

    private static int pass = 0;
    private static int fail = 0;
    private static int envUnsupported = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(String name, String expected, String actual) {
        check(name + "（期望 " + expected + "，实际 " + actual + "）",
                expected == null ? actual == null : expected.equals(actual));
    }

    public static void main(String[] args) throws Exception {
        testPackId();
        testEnsureBase();
        testPathUnder();
        testSymlink();

        System.out.println("PackPathTest: PASS " + pass + " / FAIL " + fail
                + " / ENV_UNSUPPORTED " + envUnsupported);
        if (fail != 0) {
            System.exit(1);
        }
    }

    // ---------------- §10.2 ----------------

    private static void testPackId() {
        check("合法：bodian-ads", PackMeta.validPackId("bodian-ads"));
        check("合法：单字符 a", PackMeta.validPackId("a"));
        check("合法：a1-b2", PackMeta.validPackId("a1-b2"));
        StringBuilder long63 = new StringBuilder();
        for (int i = 0; i < 63; i++) {
            long63.append('a');
        }
        check("合法：63 字符", PackMeta.validPackId(long63.toString()));
        long63.append('a');
        check("T92 64 字符拒绝", !PackMeta.validPackId(long63.toString()));

        check("T92 空串拒绝", !PackMeta.validPackId(""));
        check("T94 大写拒绝", !PackMeta.validPackId("Bodian"));
        check("拒绝前导连字符", !PackMeta.validPackId("-bodian"));
        check("拒绝尾随连字符", !PackMeta.validPackId("bodian-"));
        check("拒绝连续连字符", !PackMeta.validPackId("a--b"));
        check("拒绝斜杠", !PackMeta.validPackId("a/b"));
        check("拒绝反斜杠", !PackMeta.validPackId("a\\b"));
        check("拒绝冒号", !PackMeta.validPackId("a:b"));
        check("拒绝双点", !PackMeta.validPackId(".."));
        check("拒绝点", !PackMeta.validPackId("."));
        check("拒绝空格", !PackMeta.validPackId("a b"));
        check("拒绝保留字 txn", !PackMeta.validPackId("txn"));
        check("拒绝保留字 packs", !PackMeta.validPackId("packs"));
        check("拒绝控制字符", !PackMeta.validPackId("a\u0007b"));
        check("拒绝非 ASCII", !PackMeta.validPackId("广告"));
    }

    // ---------------- §10.3.0 ----------------

    private static void testEnsureBase() throws Exception {
        Path filesDir = Files.createTempDirectory("nojump-files");
        Path base = PackMeta.ensureBase(filesDir.toFile());
        check("T137 全新安装创建 base", Files.isDirectory(base));
        eq("base 名字是 packs", "packs", base.getFileName().toString());

        Path again = PackMeta.ensureBase(filesDir.toFile());
        eq("T137 幂等：两次返回同一路径", base.toString(), again.toString());

        // base 是普通文件 -> 拒绝，且不删用户文件
        Path files2 = Files.createTempDirectory("nojump-files2");
        Path baseFile = files2.resolve("packs");
        Files.write(baseFile, "x".getBytes(Charset.forName("UTF-8")));
        String code = codeOfBase(files2.toFile());
        eq("T137 base 是普通文件 -> ERR_PACK_BASE_INIT", PackMeta.ERR_PACK_BASE_INIT, code);
        check("拒绝后用户文件仍在", Files.isRegularFile(baseFile));

        // filesDir 不存在
        eq("filesDir 不存在 -> ERR_PACK_BASE_INIT", PackMeta.ERR_PACK_BASE_INIT,
                codeOfBase(new File(files2.toFile(), "missing")));

        // filesDir 是普通文件
        Path notDir = files2.resolve("notdir");
        Files.write(notDir, "x".getBytes(Charset.forName("UTF-8")));
        eq("filesDir 是文件 -> ERR_PACK_BASE_INIT", PackMeta.ERR_PACK_BASE_INIT,
                codeOfBase(notDir.toFile()));
    }

    private static String codeOfBase(File filesDir) {
        try {
            PackMeta.ensureBase(filesDir);
            return null;
        } catch (PackMeta.PackMetaException e) {
            return e.code;
        }
    }

    // ---------------- §10.3.2 / §10.3.3 ----------------

    private static void testPathUnder() throws Exception {
        Path filesDir = Files.createTempDirectory("nojump-path");
        Path base = PackMeta.ensureBase(filesDir.toFile());
        Path target = PackMeta.ensureDir(filesDir.toFile(), "bodian-ads");
        eq("ensureDir 路径在 base 下", base.resolve("bodian-ads").toString(), target.toString());
        check("ensureDir 真建了目录", Files.isDirectory(target));
        Path again = PackMeta.pathUnder(filesDir.toFile(), "bodian-ads");
        eq("pathUnder 与 ensureDir 一致", target.toString(), again.toString());

        // 词法逃逸：任何带分隔符或 .. 的 id 都过不了 §10.2 正则
        String[] bad = {"../x", "a/b", "a\\b", "a:b", "..", "."};
        for (int i = 0; i < bad.length; i++) {
            eq("T92 词法逃逸拒绝：" + bad[i], PackMeta.ERR_PACK_ID_FORMAT,
                    codeOfPath(filesDir.toFile(), bad[i]));
        }
        check("逃逸后 base 下没有新增目录",
                countDirs(base) == 1);   // 只有 bodian-ads

        // 目标位置被普通文件占住 -> 不是目录，拒绝
        Files.write(filesDir.resolve("packs").resolve("occupied"),
                "x".getBytes(Charset.forName("UTF-8")));
        eq("目标被普通文件占住 -> ERR_PACK_ID_SYMLINK", PackMeta.ERR_PACK_ID_SYMLINK,
                codeOfPath(filesDir.toFile(), "occupied"));
    }

    private static String codeOfPath(File filesDir, String packId) {
        try {
            PackMeta.pathUnder(filesDir, packId);
            return null;
        } catch (PackMeta.PackMetaException e) {
            return e.code;
        }
    }

    private static int countDirs(Path dir) throws IOException {
        int n = 0;
        java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(dir);
        try {
            for (Path p : ds) {
                if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    n++;
                }
            }
        } finally {
            ds.close();
        }
        return n;
    }

    // ---------------- 符号链接（环境不支持时记 ENV_UNSUPPORTED，不算 PASS） ----------------

    private static void testSymlink() throws Exception {
        Path filesDir = Files.createTempDirectory("nojump-link");
        Path base = PackMeta.ensureBase(filesDir.toFile());
        Path outside = Files.createTempDirectory("nojump-outside");

        try {
            Files.createSymbolicLink(base.resolve("evil"), outside);
        } catch (Exception e) {
            envUnsupported++;
            System.out.println("ENV_UNSUPPORTED 无法创建符号链接：" + e.getClass().getSimpleName()
                    + "（T126/T128(c) 的软链子格不计 PASS）");
            return;
        }
        eq("T126 目标是指向外部目录的软链 -> ERR_PACK_ID_SYMLINK",
                PackMeta.ERR_PACK_ID_SYMLINK, codeOfPath(filesDir.toFile(), "evil"));

        // base 本身被换成软链
        Path files2 = Files.createTempDirectory("nojump-link2");
        Path fakeBase = files2.resolve("packs");
        Files.createSymbolicLink(fakeBase, outside);
        eq("T128(c) base 是软链 -> ERR_PACK_BASE_INIT",
                PackMeta.ERR_PACK_BASE_INIT, codeOfBase(files2.toFile()));
        check("软链 base 未被跟随创建内容", countDirs(outside) == 0);
    }
}
