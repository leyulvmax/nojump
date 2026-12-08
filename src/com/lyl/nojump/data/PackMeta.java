package com.lyl.nojump.data;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 规则包的元数据与本地路径安全（对应 v15 §10.2 / §10.3 / §10.4）。
 *
 * <p>这个类只有两类职责，不要往里塞别的：
 * <ol>
 *   <li><b>路径</b>：{@link #ensureBase(File)} + {@link #pathUnder(File, String)}。
 *       所有对 {@code filesDir/packs/...} 的访问都必须经过这两个方法，
 *       禁止调用方自己 {@code new File(filesDir, "packs/" + packId)}。</li>
 *   <li><b>元数据</b>：{@link #parse(JSONObject)} 与 {@link #validPackId(String)}。</li>
 * </ol>
 *
 * <p>为什么路径要这么啰嗦：{@code Path.normalize()} 只处理字符串里的 "." 与 ".."，
 * <b>不解析符号链接</b>。所以"拼路径 + normalize + startsWith"只能挡 {@code a/b} 这类
 * 词法逃逸，挡不住有人在 {@code base/} 下预置一个名为 packId、实际指向外部目录的软链。
 * 本类改为"真实路径 + 逐项 NOFOLLOW 断言 + 用 NOFOLLOW 打开"，
 * 并把剩余风险（校验与 open 之间的窗口）写在 §10.3.4，不假装它不存在。
 */
public final class PackMeta {

    private PackMeta() {
    }

    // ---- 错误码（§13） ----
    public static final String ERR_PACK_ID_FORMAT = "ERR_PACK_ID_FORMAT";
    public static final String ERR_PACK_ID_SYMLINK = "ERR_PACK_ID_SYMLINK";
    public static final String ERR_PACK_BASE_INIT = "ERR_PACK_BASE_INIT";
    public static final String ERR_META_NAME = "ERR_META_NAME";
    public static final String ERR_META_URL = "ERR_META_URL";
    public static final String ERR_META_VERSION = "ERR_META_VERSION";
    public static final String ERR_META_SHA = "ERR_META_SHA";
    public static final String ERR_META_UPDATED = "ERR_META_UPDATED";
    public static final String ERR_URL_SCHEME = "ERR_URL_SCHEME";
    public static final String ERR_URL_USERINFO = "ERR_URL_USERINFO";
    public static final String ERR_URL_HOST = "ERR_URL_HOST";
    public static final String ERR_URL_HOST_LABEL = "ERR_URL_HOST_LABEL";
    public static final String ERR_URL_IP = "ERR_URL_IP";
    public static final String ERR_URL_PORT = "ERR_URL_PORT";

    /** base 目录名（相对 filesDir）。 */
    public static final String BASE_DIR = "packs";

    private static final String PACK_ID_PATTERN =
            "^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$";

    /** §10.2 的保留字：不得作为 packId，否则会和目录结构里的固定名字撞上。 */
    private static final Set<String> RESERVED = new HashSet<String>(Arrays.asList(
            ".", "..", "txn", "sysq", "index", "packs", "tmp", "snap"));

    // ------------------------------------------------------------------
    // packId
    // ------------------------------------------------------------------

    /**
     * packId 是否合法（§10.2）。
     *
     * <p>不做 trim、不做大小写归一、不做 URL 解码后再校验 ——
     * 解码后再校验等于给"编码过的路径逃逸"开后门。
     */
    public static boolean validPackId(String packId) {
        if (packId == null || packId.isEmpty()) {
            return false;
        }
        if (packId.length() > 63) {
            return false;
        }
        if (RESERVED.contains(packId)) {
            return false;
        }
        if (packId.contains("--")) {
            return false;   // 可选收紧，按拒绝处理（§10.2）
        }
        return packId.matches(PACK_ID_PATTERN);
    }

    // ------------------------------------------------------------------
    // 基础目录（§10.3.0）
    // ------------------------------------------------------------------

    /**
     * 初始化并返回 {@code filesDir/packs} 的真实路径。<b>幂等</b>，可重复调用。
     *
     * <p>调用位置：commit / uninstall / restore 在事务 ① 之前；pathUnder 内部再调一次
     * （防止进程内长期持有旧 baseReal）。preview 不写盘，可以不调。
     *
     * <p>失败时的副作用约束：除了"创建 base 目录"这一次 createDirectory，
     * 本方法不做任何写操作。不写 txn / packs / rules，不建快照，不建 sysq。
     */
    public static Path ensureBase(File filesDir) {
        // 1) filesDir 必须是真目录；不对它做 toRealPath 穿越（它本身是链接说明环境已不可信）
        if (filesDir == null || !Files.isDirectory(filesDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new PackMetaException(ERR_PACK_BASE_INIT, "files_dir_invalid");
        }

        File baseFile = new File(filesDir, BASE_DIR);
        Path base = baseFile.toPath();

        boolean created = false;
        if (!Files.exists(base, LinkOption.NOFOLLOW_LINKS)) {
            try {
                // 2a) 单层原子创建；不用 mkdirs（它对已存在的链接会静默成功）
                Files.createDirectory(base);
                created = true;
            } catch (FileAlreadyExistsException e) {
                // 2b) 并发创建或被替换：回到 3) 重新校验，不直接认为成功
            } catch (IOException e) {
                throw new PackMetaException(ERR_PACK_BASE_INIT, "create_failed");
            }
        }

        // 3) 已存在（含刚创建）时重新校验，不允许"刚建的就一定对"
        try {
            if (Files.isSymbolicLink(base)) {
                cleanupEmpty(base, created);
                throw new PackMetaException(ERR_PACK_BASE_INIT, "symlink");
            }
            if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
                cleanupEmpty(base, created);
                throw new PackMetaException(ERR_PACK_BASE_INIT, "not_directory");
            }
            BasicFileAttributes attrs =
                    Files.readAttributes(base, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory()) {
                cleanupEmpty(base, created);
                throw new PackMetaException(ERR_PACK_BASE_INIT, "not_directory");
            }
        } catch (IOException e) {
            cleanupEmpty(base, created);
            throw new PackMetaException(ERR_PACK_BASE_INIT, "attr_failed");
        }

        // 4) 取真实路径
        try {
            return base.toRealPath();
        } catch (IOException e) {
            cleanupEmpty(base, created);
            throw new PackMetaException(ERR_PACK_BASE_INIT, "realpath_failed");
        }
    }

    /** 只清理由本次调用创建的空目录，不清别的。 */
    private static void cleanupEmpty(Path base, boolean created) {
        if (!created) {
            return;
        }
        try {
            Files.delete(base);   // 空目录才能删掉；有内容会抛，正好不动别人的东西
        } catch (IOException ignored) {
            // 清不掉不是新错误：主错误码已经准备好了，这里不覆盖它
        }
    }

    // ------------------------------------------------------------------
    // 路径（§10.3.1-§10.3.3）
    // ------------------------------------------------------------------

    /**
     * 返回 {@code filesDir/packs/<packId>} 的真实路径，并完成全部路径安全检查。
     *
     * <p>本方法<b>不创建</b> packId 目录；需要创建时调用 {@link #ensureDir(File, String)}。
     * 每次调用都先 ensureBase（幂等），避免长期持有旧 baseReal。
     */
    public static Path pathUnder(File filesDir, String packId) {
        Path baseReal = ensureBase(filesDir);

        // 1) 词法：先过 §10.2 正则，再谈路径
        if (!validPackId(packId)) {
            throw new PackMetaException(ERR_PACK_ID_FORMAT, "packId=" + packId);
        }

        Path target = baseReal.resolve(packId);

        // 2) 父目录必须**正好**是 baseReal：多一层、少一层都拒绝
        Path parent = target.getParent();
        if (parent == null || !parent.equals(baseReal)) {
            throw new PackMetaException(ERR_PACK_ID_FORMAT, "escape:" + packId);
        }

        try {
            // 3) 目标本身是符号链接 -> 拒绝（不跟随）
            if (Files.isSymbolicLink(target)) {
                throw new PackMetaException(ERR_PACK_ID_SYMLINK, "symlink:" + packId);
            }
            // 4) 已存在时必须是真目录（双证：isDirectory + readAttributes，防属性视图不一致）
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw new PackMetaException(ERR_PACK_ID_SYMLINK, "not_directory:" + packId);
                }
                BasicFileAttributes attrs = Files.readAttributes(
                        target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attrs.isDirectory()) {
                    throw new PackMetaException(ERR_PACK_ID_SYMLINK, "not_directory:" + packId);
                }
            }
        } catch (IOException e) {
            // 5) 读不到属性按拒绝处理，不"乐观放行"
            throw new PackMetaException(ERR_PACK_ID_SYMLINK, "attr_failed:" + packId);
        }
        return target;
    }

    /**
     * 创建 packId 目录（若不存在），并在创建后重新校验（§10.3.3 的 TOCTOU 处理）。
     */
    public static Path ensureDir(File filesDir, String packId) {
        Path target = pathUnder(filesDir, packId);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return target;
        }
        try {
            Files.createDirectory(target);
        } catch (FileAlreadyExistsException e) {
            // 被并发创建或被替换：回头再走一遍 pathUnder 的全部断言
            return pathUnder(filesDir, packId);
        } catch (IOException e) {
            throw new PackMetaException(ERR_PACK_ID_SYMLINK, "create_failed:" + packId);
        }
        return pathUnder(filesDir, packId);
    }

    // ------------------------------------------------------------------
    // 元数据（§10.4）
    // ------------------------------------------------------------------

    /** 一条规则包元数据（阶段 1 只用 packId/name/packVersion；url/sha256 留给阶段 2 的索引）。 */
    public static final class Meta {
        public final String packId;
        public final String name;
        public final String url;
        public final int packVersion;
        public final String sha256;
        public final String updatedAt;
        public final String appVerHint;

        Meta(String packId, String name, String url, int packVersion,
             String sha256, String updatedAt, String appVerHint) {
            this.packId = packId;
            this.name = name;
            this.url = url;
            this.packVersion = packVersion;
            this.sha256 = sha256;
            this.updatedAt = updatedAt;
            this.appVerHint = appVerHint;
        }
    }

    /**
     * 逐字段校验元数据（§10.4）。任一字段不合规即整条拒绝。
     *
     * <p>阶段 1 的本地包没有 url/sha256（那是索引下载才有的），所以这两个字段
     * 允许缺失；一旦出现就按 §10.4 校验。
     */
    public static Meta parse(JSONObject o) {
        if (o == null) {
            throw new PackMetaException(ERR_META_NAME, "meta == null");
        }

        String packId = str(o, "packId");
        if (!validPackId(packId)) {
            throw new PackMetaException(ERR_PACK_ID_FORMAT, "packId=" + packId);
        }

        String name = str(o, "name");
        if (!validName(name)) {
            throw new PackMetaException(ERR_META_NAME, "name");
        }

        int packVersion = intField(o, "packVersion");
        if (packVersion < 1 || packVersion > 1000000) {
            throw new PackMetaException(ERR_META_VERSION, "packVersion=" + packVersion);
        }

        String url = str(o, "url");
        if (url != null) {
            String code = checkUrl(url, false);
            if (code != null) {
                throw new PackMetaException(code, "url");
            }
        }

        String sha256 = str(o, "sha256");
        if (sha256 != null && !sha256.matches("^[0-9a-f]{64}$")) {
            throw new PackMetaException(ERR_META_SHA, "sha256");
        }

        String updatedAt = str(o, "updatedAt");
        if (updatedAt != null && !validDate(updatedAt)) {
            throw new PackMetaException(ERR_META_UPDATED, "updatedAt=" + updatedAt);
        }

        String appVerHint = str(o, "appVerHint");
        if (appVerHint != null && utf8Len(appVerHint) > 32) {
            throw new PackMetaException(ERR_META_NAME, "appVerHint 超过 32 字节");
        }

        return new Meta(packId, name, url, packVersion, sha256, updatedAt, appVerHint);
    }

    /**
     * name：1-64 UTF-8 字节、无控制字符、去首尾空白后非空。
     */
    public static boolean validName(String name) {
        if (name == null) {
            return false;
        }
        if (name.trim().isEmpty()) {
            return false;
        }
        int len = utf8Len(name);
        if (len < 1 || len > 64) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        return true;
    }

    /** 日期必须能被解析成真实日期（2026-02-30 不是）。 */
    public static boolean validDate(String s) {
        if (s == null || !s.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            return false;
        }
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd");
            f.setLenient(false);
            f.parse(s);
            return true;
        } catch (java.text.ParseException e) {
            return false;
        }
    }

    /**
     * URL 校验（§10.4.1 的确定性分解 + 语法级校验）。
     *
     * <p><b>阶段 1 的已知限制（必须在报告里写明，不要当成已实现）</b>：
     * 方括号 IPv6 分支（§10.4.1.2 A）尚未实现，遇到即以 {@link #ERR_URL_IP} 拒绝 ——
     * 方向是 fail-closed（宁可拒一个合法 IPv6，也不放过一个伪造 host）。
     * 阶段 1 本来就没有任何网络入口，这里只为"元数据里带 url 时不要盲目相信"。
     *
     * @param redirectContext true 表示这是重定向跳的目标：非 https 报
     *                        {@link #ERR_URL_REDIRECT_SCHEME} 而不是 {@link #ERR_URL_SCHEME}
     */
    public static String checkUrl(String raw, boolean redirectContext) {
        if (raw == null || raw.isEmpty()) {
            return ERR_META_URL;
        }
        if (utf8Len(raw) > 512) {
            return ERR_META_URL;
        }
        java.net.URI uri;
        try {
            uri = new java.net.URI(raw);
        } catch (java.net.URISyntaxException e) {
            return ERR_URL_SCHEME;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            return redirectContext ? "ERR_URL_REDIRECT_SCHEME" : ERR_URL_SCHEME;
        }
        String authority = uri.getRawAuthority();
        if (authority == null || authority.isEmpty()) {
            return ERR_URL_HOST;
        }
        // userinfo：无论是否空串都拒（"@host" 也是 userinfo 形式）
        if (authority.lastIndexOf('@') >= 0) {
            return ERR_URL_USERINFO;
        }
        String hostport = authority;
        String host;
        String port = null;
        if (hostport.charAt(0) == '[') {
            // IPv6 分支未实现：fail-closed（见方法注释）
            return ERR_URL_IP;
        }
        int k = hostport.lastIndexOf(':');
        if (k >= 0) {
            host = hostport.substring(0, k);
            port = hostport.substring(k + 1);
        } else {
            host = hostport;
        }
        if (port != null) {
            if (port.isEmpty() || !port.matches("^[0-9]+$")) {
                return ERR_URL_PORT;
            }
            if (port.length() > 1 && port.charAt(0) == '0') {
                return ERR_URL_PORT;   // 前导零
            }
            if (!"443".equals(port)) {
                return ERR_URL_PORT;
            }
        }
        String code = checkHost(host);
        if (code != null) {
            return code;
        }
        // path / query / fragment 不得含控制字符或反斜杠
        String rest = raw;
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '\\') {
                return ERR_URL_HOST;
            }
        }
        return null;
    }

    /** DNS 分支：字符集 + label 级规则（§10.4.1.2 B 的可实现子集）。 */
    private static String checkHost(String host) {
        if (host == null || host.isEmpty()) {
            return ERR_URL_HOST;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '-';
            if (!ok) {
                return ERR_URL_HOST;
            }
        }
        if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
            return ERR_URL_HOST_LABEL;
        }
        String[] labels = host.split("\\.");
        if (labels.length < 2) {
            return ERR_URL_HOST_LABEL;   // 单标签域名
        }
        for (int i = 0; i < labels.length; i++) {
            String label = labels[i];
            if (label.isEmpty() || label.length() > 63) {
                return ERR_URL_HOST_LABEL;
            }
            if (label.charAt(0) == '-' || label.charAt(label.length() - 1) == '-') {
                return ERR_URL_HOST_LABEL;
            }
        }
        if (host.length() > 253) {
            return ERR_URL_HOST_LABEL;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private static String str(JSONObject o, String key) {
        if (!o.has(key)) {
            return null;
        }
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        return v instanceof String ? (String) v : String.valueOf(v);
    }

    private static int intField(JSONObject o, String key) {
        Object v = o.opt(key);
        if (!(v instanceof Number) || v instanceof Double || v instanceof Float) {
            throw new PackMetaException(ERR_META_VERSION, key + " 不是整数");
        }
        return ((Number) v).intValue();
    }

    private static int utf8Len(String s) {
        return s.getBytes(java.nio.charset.Charset.forName("UTF-8")).length;
    }

    /**
     * 元数据/路径失败。带 §13 的错误码；{@code note} 是给日志与排查用的短标记。
     *
     * <p>放在 PackMeta 内部：§12.1 只允许 7 个生产类，不为异常类型动文件清单。
     */
    public static final class PackMetaException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        public final String code;
        public final String note;

        PackMetaException(String code, String note) {
            super(code + (note == null ? "" : "（" + note + "）"));
            this.code = code;
            this.note = note;
        }
    }
}
