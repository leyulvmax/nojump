package com.lyl.nojump.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.lyl.nojump.core.Rules;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 在线规则中心：远端清单、包下载、上传。
 *
 * <p><b>仓库布局（GitHub 主仓库，Gitee 镜像）</b>
 * <pre>
 *   rules/index.json          清单：有哪些包、各自条数和更新时间
 *   rules/packs/&lt;id&gt;.json     包本体（format=nojump-pack，与导入用同一个严格格式）
 * </pre>
 *
 * <p><b>为什么拉取要问三个源</b>：实测目标机器上 raw.githubusercontent 会被解析到
 * 127.0.0.1、cdn.jsdelivr 的 TLS 会被 reset，只有 Gitee 可达；反过来在别的网络下
 * GitHub 又可能是唯一通的。所以三个源<b>并行</b>请求，谁先给出合法清单就用谁
 * （{@code UpdateChecker} 早就是这么做的，同一套理由）。
 *
 * <p><b>上传走 GitHub Contents API</b>（一个 PUT 一个文件，自带提交记录）。这条路
 * 需要两样东西：一个能写该仓库的 token，以及网络能连到 api.github.com。两样缺一样
 * 都会明确失败 —— 失败时页面会给「复制包 JSON」的退路，不会把用户规则困在本地。
 *
 * <p>本类只做「取/放字节 + 解析清单」，<b>不判断包好不好</b>：包一律交给
 * {@link PackSpec#parseStrict}，安装一律交给 {@link PackInstaller}。
 */
public final class RulesRemote {

    /** 主仓库。改仓库只改这一行（Gitee 镜像地址见 BASES）。 */
    private static final String REPO = "leyulvmax/nojump";
    private static final String BRANCH = "main";
    private static final String GITEE = "leyulvmax/appjump";

    /** 仓库里放规则包的目录 */
    public static final String DIR = "rules";
    public static final String INDEX = DIR + "/index.json";

    /**
     * 清单/包的下载前缀。顺序有两层含义：
     *
     * <ol>
     *   <li>串行下载（包本体）按这个顺序试，前面的失败才走后面；</li>
     *   <li>jsDelivr 放在最后，因为它是唯一一个会把 {@code @main} 缓存住的源 ——
     *       实测里面还是 {@code aeed525} 那一版 {@code index.json}（只有 1 个包），
     *       而 {@code ?t=} 查询串对它不作为缓存键，加了也照旧返回旧文件。
     *       所以它只能当兜底：在前两个都连不上时，给旧数据也比给空列表好。</li>
     * </ol>
     */
    static final String[] BASES = {
            "https://raw.githubusercontent.com/" + REPO + "/" + BRANCH + "/",
            "https://gitee.com/" + GITEE + "/raw/master/",
            "https://cdn.jsdelivr.net/gh/" + REPO + "@" + BRANCH + "/",
    };

    /** 会缓存分支内容的源，并行取清单时让它晚一点出发，免得旧清单抢先 */
    private static final String STALE_PRONE = "cdn.jsdelivr.net";
    private static final long STALE_DELAY_MS = 3000L;

    private static final String API = "https://api.github.com/repos/" + REPO + "/contents/";

    /** 清单就几 KB；包上限 512 KB（与 PackSpec 一致），留点余量 */
    private static final int MAX_INDEX_BYTES = 256 * 1024;
    private static final int MAX_PACK_BYTES = 600 * 1024;

    /** 三源并行时最多等这么久 */
    private static final long SOURCE_WAIT_MS = 8000L;

    /** 打上这个标签才会触发 Action（workflow 里按 label 过滤） */
    /** 仓库里的标签名：收录成功后由 Action 自己打上，App 不再传（普通用户传了会被丢弃） */
    public static final String LABEL = "rules-pack";

    /** owner/repo，建 Issue 的 REST 路径要用 */
    public static String repoSlug() {
        return REPO;
    }

    /** 自填源存在这儿：空 = 只用默认三源 */
    public static final String SP = "appjump_rules_center";
    public static final String K_BASE = "base_url";

    private RulesRemote() {
    }

    /**
     * 实际要问的源，按优先级。
     *
     * <p>自填源排第一：填了它就意味着"我就想从这儿拿"，自动回退到默认三源是兜底；
     * 没填就是默认三源并行（国内通常只有 Gitee 可达）。
     */
    public static String[] sources(Context ctx) {
        java.util.List<String> list = new java.util.ArrayList<String>();
        String custom = customBase(ctx);
        if (custom.length() > 0) {
            list.add(custom);
        }
        for (int i = 0; i < BASES.length; i++) {
            list.add(BASES[i]);
        }
        return list.toArray(new String[list.size()]);
    }

    /** 用户自填的源（规范化成以 / 结尾）；没填返回空串 */
    public static String customBase(Context ctx) {
        if (ctx == null) {
            return "";
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(SP, 0);
            String b = sp.getString(K_BASE, "");
            if (b == null) {
                return "";
            }
            b = b.trim();
            if (b.length() == 0) {
                return "";
            }
            // 只认 http(s)：输入法/手滑塞进来的任何别的东西（中文字符串、缺协议的域名）
            // 都当"没填"。否则一个坏值会让列表永远取不到，而界面上又看不出原因。
            String lower = b.toLowerCase(java.util.Locale.US);
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                return "";
            }
            if (!b.endsWith("/")) {
                b = b + "/";
            }
            return b;
        } catch (Throwable th) {
            return "";
        }
    }

    // ------------------------------------------------------------------
    // 模型
    // ------------------------------------------------------------------

    /** 清单里的一条。 */
    public static final class Entry {
        public String id = "";
        public String name = "";
        public String desc = "";
        /** 仓库内相对 {@link #DIR} 的路径，例如 packs/bodian-ads.json */
        public String file = "";
        public int version = 1;
        public int count = 0;
        public String updatedAt = "";
        /**
         * 这个包作用于哪些应用：规则里发起跳转的包名，去重保序。
         *
         * <p>为什么存在清单里而不是下载后现算：列表要在<b>不下载任何包</b>的前提下
         * 说清「这个包是管抖音的还是管酷狗的」，否则几十个包一列全是「N 条」，
         * 用户只能靠包名猜。旧清单没有这个字段，读出来就是空列表（显示「未标注」）。
         */
        public final List<String> apps = new ArrayList<String>();
        /**
         * 包里放行规则（{@code allow=true}）的条数。
         *
         * <p>来自清单的 {@code allowCount}。旧清单没有这个字段，读出来是 0 —— 那只表示
         * 「清单没标」，不代表包里一定没有放行；真正的判据永远是下载后
         * {@link PackSpec.Parsed#allowCount()}。这里只负责让列表在下载前就给人一个提示。
         */
        public int allowCount = 0;
        /**
         * 赞数 / 「我装了」的人数。来自 {@code rules/stats.json}（见 {@link PackStats}），
         * <b>不在清单里</b>：清单由入库流程重建，数字由定时汇总更新，两者分开才不会互相覆盖。
         * 取不到 stats 时是 0 —— 只表示「没数到」，不代表真的没人用。
         */
        public int likes = 0;
        public int installs = 0;
        /**
         * 这个包的统计卡（Issue 号）。0 = 还没有卡，此时不能投票。
         *
         * <p>投票＝给这张 Issue 加一条 reaction，所以必须知道卡号；卡号只可能来自
         * stats.json —— 包可以更新无数次，赞都攒在同一张卡上，不跟着提交 Issue 走。
         */
        public int issue = 0;

        public String subtitle() {
            StringBuilder sb = new StringBuilder();
            sb.append(count).append(" 条");
            if (allowCount > 0) {
                sb.append(" · 含 ").append(allowCount).append(" 条放行");
            }
            if (version > 1) {
                sb.append(" · 第 ").append(version).append(" 版");
            }
            if (updatedAt != null && updatedAt.length() >= 10) {
                sb.append(" · ").append(updatedAt.substring(5, 10).replace('-', '/'));
            }
            if (desc != null && desc.length() > 0) {
                sb.append(" · ").append(desc);
            }
            return sb.toString();
        }
    }

    /** 清单。 */
    public static final class Index {
        public final List<Entry> packs = new ArrayList<Entry>();
        /** 这份清单是从哪个源拿到的（给页面显示，排查用） */
        public String source = "";
        /** 拿到清单的那个源的完整前缀（拉 stats.json 用；空 = 不知道，跳过） */
        public String base = "";

        public Entry find(String id) {
            for (int i = 0; i < packs.size(); i++) {
                if (packs.get(i).id.equals(id)) {
                    return packs.get(i);
                }
            }
            return null;
        }
    }

    /** 远端出的错，带一句人话。 */
    public static class RemoteException extends Exception {
        public RemoteException(String message) {
            super(message);
        }
    }

    // ------------------------------------------------------------------
    // 拉取
    // ------------------------------------------------------------------

    /**
     * 榜单顺序：赞多的在前 → 赞一样看「人装了」→ 再一样看更新时间（新的在前）。
     *
     * <p>放在数据层而不是页面里，是为了能单测：顺序错了是最难靠肉眼发现的那种 bug
     * （两个包都 0 赞时怎么排都看着"正常"）。
     */
    public static final Comparator<Entry> RANKING = new Comparator<Entry>() {
        @Override
        public int compare(Entry a, Entry b) {
            if (a.likes != b.likes) {
                return b.likes > a.likes ? 1 : -1;
            }
            if (a.installs != b.installs) {
                return b.installs > a.installs ? 1 : -1;
            }
            return b.updatedAt.compareTo(a.updatedAt);
        }
    };

    /**
     * 按 {@link #RANKING} 排一份副本。
     *
     * <p>返回副本而不是原地排：清单是页面共享的，原地排会让"搜索框每敲一个字都重排一次"
     * 之外还悄悄改掉调用方手里的顺序。
     */
    public static List<Entry> ranked(List<Entry> packs) {
        List<Entry> copy = new ArrayList<Entry>(packs == null ? 0 : packs.size());
        if (packs == null) {
            return copy;
        }
        copy.addAll(packs);
        // 稳定排序：三个键都相同的包仍按 index.json 里的顺序，刷新时不会抖
        Collections.sort(copy, RANKING);
        return copy;
    }

    /**
     * 拉清单：三个源并行，谁先回一份能解析的就用谁。
     *
     * <p>并行而不是串行：raw.githubusercontent 被劫持到 127.0.0.1 时连一次要等到超时，
     * 串行会让最坏情况变成「三个源各等一次」。
     */
    public static Index fetchIndex(Context ctx) throws RemoteException {
        // 带一个时间戳查询串：清单只有 1 KB，但 CDN 会把 @main 缓存几分钟到几小时，
        // 用户刚上传完点刷新看不到自己的包最容易让人以为"没传上去"。
        // 加参数等于换一个缓存 key —— 代价是一次真正的回源，可以接受。
        String bust = "?t=" + (System.currentTimeMillis() / 1000L);
        final String[] bases = sources(ctx);
        final BlockingQueue<Object> q = new ArrayBlockingQueue<Object>(bases.length);
        final StringBuilder fails = new StringBuilder();
        for (int i = 0; i < bases.length; i++) {
            final String base = bases[i];
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        // 缓存分支的源晚出发：它一旦先回来，就是一份可能过期几天的清单
                        if (base.contains(STALE_PRONE)) {
                            Thread.sleep(STALE_DELAY_MS);
                        }
                        Index idx = parseIndex(get(base + INDEX + bust, MAX_INDEX_BYTES));
                        idx.source = hostOf(base);
                        idx.base = base;
                        q.offer(idx);
                    } catch (Throwable th) {
                        synchronized (fails) {
                            if (fails.length() > 0) {
                                fails.append("；");
                            }
                            fails.append(hostOf(base)).append(" ").append(brief(th));
                        }
                    }
                }
            }, "rules-index-" + i);
            t.setDaemon(true);
            t.start();
        }
        try {
            Object got = q.poll(SOURCE_WAIT_MS, TimeUnit.MILLISECONDS);
            if (got instanceof Index) {
                Index idx = (Index) got;
                // 顺手把赞/安装数贴上去：同一个源、同一个时间戳，取不到就算了。
                // 放在这里而不是各线程里，是为了不让「等清单」再多等一次超时。
                PackStats.attach(idx);
                return idx;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        throw new RemoteException("（" + fails + "）");
    }

    /**
     * 取一个包（按清单里的相对路径）。同样多源回退，但这里是<b>串行</b>：
     * 包有几百 KB，三个源同时下会白烧流量，而绝大多数情况下第一个就成。
     */
    public static String fetchPack(Context ctx, String relFile) throws RemoteException {
        String[] bases = sources(ctx);
        StringBuilder fails = new StringBuilder();
        // 清单里的 file 允许写绝对地址：换 CDN、换对象存储都不用改客户端。
        if (relFile.startsWith("http://") || relFile.startsWith("https://")) {
            try {
                return get(relFile, MAX_PACK_BYTES);
            } catch (Throwable th) {
                throw new RemoteException("包下载失败（" + brief(th) + "）");
            }
        }
        for (int i = 0; i < bases.length; i++) {
            String url = joinPath(bases[i], DIR + "/" + relFile);
            try {
                return get(url, MAX_PACK_BYTES);
            } catch (Throwable th) {
                if (fails.length() > 0) {
                    fails.append("；");
                }
                fails.append(hostOf(bases[i])).append(" ").append(brief(th));
            }
        }
        throw new RemoteException("包下载失败（" + fails + "）");
    }

    /** 把清单里的包下载 + 严格解析，返回可直接交给安装的 Parsed。 */
    public static PackSpec.Parsed download(Context ctx, Entry e) throws RemoteException {
        if (e == null || e.file == null || e.file.length() == 0) {
            throw new RemoteException("清单里这条没有 file 字段");
        }
        String text = fetchPack(ctx, e.file);
        try {
            return PackSpec.parseStrict(text);
        } catch (PackSpec.PackException pe) {
            throw new RemoteException("包被拒：" + pe.code + "（" + pe.getMessage() + "）");
        }
    }

    // ------------------------------------------------------------------
    // 上传
    // ------------------------------------------------------------------

    /**
     * 上传一个包，并把它登记进清单。两步的顺序是<b>先包后清单</b>：
     * 清单指向一个不存在的文件比「文件在但没登记」糟得多。
     *
     * <p><b>App 界面不再调这个方法</b>：它要求填一个有 contents:write 的 token，
     * 等于要求每个用户都是仓库协作者。界面上只留「提 Issue」那一条，这个方法保留给
     * 自建源的维护者（或脚本）复用 —— 判据、顺序都在这里，删了反而要重写一遍。
     *
     * @param token GitHub token（需要 contents:write）
     * @param meta  要登记的条目；{@code file} 由本方法填
     * @param packJson 包正文（必须已经过 {@link PackSpec#parseStrict}）
     * @return 提交后的简短说明
     */
    public static String upload(String token, Entry meta, String packJson) throws RemoteException {
        if (token == null || token.trim().length() == 0) {
            throw new RemoteException("没配 token（设置里填一个能写该仓库的 GitHub token）");
        }
        if (meta == null || meta.id == null || meta.id.length() == 0) {
            throw new RemoteException("包 id 为空");
        }
        String token2 = token.trim();

        // 1) 包本体：同名就覆盖（= 更新），GitHub 会自动带提交记录
        String packPath = DIR + "/packs/" + meta.id + ".json";
        meta.file = "packs/" + meta.id + ".json";
        String oldSha = shaOf(token2, packPath);
        put(token2, packPath, packJson, "规则包：" + safeName(meta) + " v" + meta.version, oldSha);

        // 2) 清单：读回来合并（保留别人刚加的包），再用读到的 sha 写回
        String idxPath = INDEX;
        String idxSha = shaOf(token2, idxPath);
        String idxText = null;
        try {
            idxText = getFile(token2, idxPath);
        } catch (Throwable ignored) {
            // 清单读不出来（但 sha 拿到了）：宁可停下来，也不要用空清单覆盖它
            if (idxSha != null) {
                throw new RemoteException("远端 index.json 读不到，为免覆盖已有清单，已中止");
            }
        }
        Index index = new Index();
        if (idxText != null && idxText.length() > 0) {
            try {
                index = parseIndex(idxText);
            } catch (Throwable th) {
                throw new RemoteException("远端 index.json 解析不了，先别覆盖它：" + brief(th));
            }
        }
        putOrReplace(index, meta);
        put(token2, idxPath, toJson(index), "索引：+" + safeName(meta), idxSha);

        return "已上传 " + meta.id + "（" + meta.count + " 条）";
    }

    /** 清单里替换同 id 的条目（保留位置），没有就加到最前。 */
    private static void putOrReplace(Index index, Entry entry) {
        for (int i = 0; i < index.packs.size(); i++) {
            if (index.packs.get(i).id.equals(entry.id)) {
                index.packs.set(i, entry);
                return;
            }
        }
        index.packs.add(0, entry);
    }

    // ------------------------------------------------------------------
    // 打包（把本机规则变成可上传的包）
    // ------------------------------------------------------------------

    /** 打包结果：能发的、被跳过的（带原因）、包作用于哪些应用。 */
    public static final class Built {
        public final List<Rules.Rule> accepted = new ArrayList<Rules.Rule>();
        public final List<String> skipped = new ArrayList<String>();
        /** 进包规则涉及的发起应用（去重保序），写进清单的 apps 字段 */
        public final List<String> apps = new ArrayList<String>();
        public String json = "";
    }

    /**
     * 把一批本机规则打成包。
     *
     * <p><b>用 {@link PackSpec} 自己筛，不另写一套判据</b>：一条规则能不能进包，
     * 唯一的裁判是严格解析器。这里对每条规则单独打一个只有一条的包再解析，
     * 通过了才留下 —— 于是"能上传"和"能装回来"永远是同一件事。
     *
     * <p>现实里最常见的被跳过原因是 {@code act = "*"}（整应用规则）：外部包
     * 不接受整应用条目（§3.4 ERR_ACT_WHOLE_APP），这属于既定边界，不在这里放宽。
     */
    public static Built buildPack(String name, String author, String updated, List<Rules.Rule> rules) {
        Built out = new Built();
        if (rules == null) {
            return out;
        }
        List<Rules.Rule> keep = new ArrayList<Rules.Rule>();
        for (int i = 0; i < rules.size(); i++) {
            Rules.Rule r = rules.get(i);
            String why = whyNot(r);
            if (why != null) {
                out.skipped.add(describe(r) + "：" + why);
                continue;
            }
            keep.add(r);
            if (keep.size() >= PackSpec.MAX_RULES) {
                out.skipped.add("超过 " + PackSpec.MAX_RULES + " 条上限，后面的没打包");
                break;
            }
        }
        out.accepted.addAll(keep);
        out.apps.addAll(appsOf(keep));
        if (!keep.isEmpty()) {
            out.json = packJson(name, author, updated, keep);
            // 整体再验一次：单条通过不代表整体通过（体积、字段总长是包级上限）
            try {
                PackSpec.Parsed p = PackSpec.parseStrict(out.json);
                if (p.accepted.size() != keep.size()) {
                    out.json = "";
                    out.skipped.add("整包校验后条数不一致，已放弃打包");
                }
            } catch (PackSpec.PackException pe) {
                out.json = "";
                out.skipped.add("整包被拒：" + pe.code + "（" + pe.getMessage() + "）");
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 上传前挑规则（按发起应用分组）
    // ------------------------------------------------------------------

    /** 清单里每个包最多记这么多个应用：它只是索引，列全部会把清单撑大 */
    public static final int MAX_APPS = 40;

    /**
     * 从一批规则里取「作用于哪些应用」。
     *
     * <p>取 {@code src}：一条规则说的是「从 src 跳到 dst」，用户问「这个包管哪个 App」
     * 问的就是 src。空值和 {@code *} 跳过 —— 那是「所有应用」，写进列表没有信息量。
     */
    public static List<String> appsOf(List<Rules.Rule> rules) {
        List<String> out = new ArrayList<String>();
        if (rules == null) {
            return out;
        }
        for (int i = 0; i < rules.size() && out.size() < MAX_APPS; i++) {
            Rules.Rule r = rules.get(i);
            if (r == null || r.src == null || r.src.length() == 0 || "*".equals(r.src)) {
                continue;
            }
            if (!out.contains(r.src)) {
                out.add(r.src);
            }
        }
        return out;
    }

    /**
     * 一个发起应用的规则桶。
     *
     * <p>为什么按 {@code src} 分而不是按包本身分：本机规则是一堆
     * {@code src → dst / act} 的条目，用户心里记的是"哪个 App 往外跳"，
     * 不是"这条属于哪个包"（本机自建的那批根本没有 group）。
     */
    public static final class SrcGroup {
        public final String pkg;
        /** 组内全部规则，保持本机顺序 */
        public final List<Rules.Rule> rules = new ArrayList<Rules.Rule>();
        /** 能进包的条数（其余是整应用/域名过滤/写法不合规，见 {@link #whyNot}） */
        public int usable;
        /** 目标应用个数，用来区分"就一个目标"和"到处跳" */
        public int targets;

        SrcGroup(String pkg) {
            this.pkg = pkg;
        }

        public int size() {
            return rules.size();
        }
    }

    /**
     * 按发起应用把规则分组，供上传时勾选。
     *
     * <p>顺序按首次出现排（不排序）：用户刚编完的那批通常就在末尾，
     * 打乱了反而找不到。空 {@code src} 归到 {@link #PKG_UNKNOWN}。
     */
    public static List<SrcGroup> groupBySrc(List<Rules.Rule> rules) {
        List<SrcGroup> out = new ArrayList<SrcGroup>();
        if (rules == null) {
            return out;
        }
        Map<String, SrcGroup> byPkg = new LinkedHashMap<String, SrcGroup>();
        for (int i = 0; i < rules.size(); i++) {
            Rules.Rule r = rules.get(i);
            if (r == null) {
                continue;
            }
            String key = (r.src == null || r.src.length() == 0) ? PKG_UNKNOWN : r.src;
            SrcGroup g = byPkg.get(key);
            if (g == null) {
                g = new SrcGroup(key);
                byPkg.put(key, g);
                out.add(g);
            }
            g.rules.add(r);
            if (r.dst != null && r.dst.length() > 0) {
                // targets 只是给人看的提示，重复计数没意义
                if (!hasTarget(g, r.dst)) {
                    g.targets++;
                }
            }
        }
        for (int i = 0; i < out.size(); i++) {
            SrcGroup g = out.get(i);
            for (int j = 0; j < g.rules.size(); j++) {
                if (whyNot(g.rules.get(j)) == null) {
                    g.usable++;
                }
            }
        }
        return out;
    }

    /** src 为空的规则归到这个桶（不改数据，只做展示） */
    public static final String PKG_UNKNOWN = "(未指定来源)";

    private static boolean hasTarget(SrcGroup g, String dst) {
        for (int j = 0; j < g.rules.size() - 1; j++) {
            String d = g.rules.get(j).dst;
            if (d != null && d.equals(dst)) {
                return true;
            }
        }
        return false;
    }

    /** 单条能不能进包；返回 null 表示能，否则返回人话原因。 */
    public static String whyNot(Rules.Rule r) {
        if (r == null) {
            return "空条目";
        }
        try {
            PackSpec.Parsed p = PackSpec.parseStrict(
                    packJson("probe", "probe", "2026-01-01", one(r)));
            if (p.accepted.size() == 1) {
                return null;
            }
            // 单条被拒不是异常，错误码在 rejected 里 —— 别笼统写成"没接受"，
            // 用户看到的必须是"为什么不能进包"，否则他只能一条条猜。
            return p.rejected.isEmpty() ? "解析器没接受" : reasonOf(p.rejected.get(0).code);
        } catch (PackSpec.PackException pe) {
            return reasonOf(pe.code);
        } catch (RuntimeException re) {
            return brief(re);
        }
    }

    /** 错误码 → 一句人话（只覆盖上传时真会遇到的几个）。 */
    static String reasonOf(String code) {
        if (PackSpec.ERR_ALLOW_MISSING.equals(code)) {
            return "allow 必须显式写 true 或 false（不能省略）";
        }
        if (PackSpec.ERR_ALLOW_TYPE.equals(code)) {
            return "allow 必须是 true 或 false，不能写成字符串/数字";
        }
        if (PackSpec.ERR_ACT_WHOLE_APP.equals(code)) {
            return "整应用规则（页面填 *）不能进包";
        }
        if (PackSpec.ERR_ACT_SIMPLE_NAME.equals(code)) {
            return "页面只写了类名，缺包名";
        }
        if (PackSpec.ERR_ACT_LEAD_WILDCARD.equals(code)) {
            return "页面通配符写在了开头";
        }
        if (PackSpec.ERR_HOST_NOT_WILDCARD.equals(code)) {
            return "按域名过滤的规则不能进包";
        }
        if (PackSpec.ERR_SRC_WILDCARD.equals(code) || PackSpec.ERR_DST_WILDCARD.equals(code)) {
            return "来源/目标必须是具体包名";
        }
        if (PackSpec.ERR_ACT_FORMAT.equals(code)) {
            return "页面写法不合规（通配只支持 com.x.* 这种整段）";
        }
        if (PackSpec.ERR_ACT_FORMAT.equals(code)) {
            return "页面写法不合规（通配只支持 com.x.* 这种整段）";
        }
        return code;
    }

    private static List<Rules.Rule> one(Rules.Rule r) {
        List<Rules.Rule> list = new ArrayList<Rules.Rule>(1);
        list.add(r);
        return list;
    }

    /** 生成包正文（逐字段照抄，host 不归一 —— 归一了就和本机不是同一条规则了）。 */
    static String packJson(String name, String author, String updated, List<Rules.Rule> rules) {
        try {
            JSONObject top = new JSONObject();
            top.put("format", PackSpec.FORMAT);
            top.put("schema", PackSpec.SCHEMA);
            top.put("version", PackSpec.SUPPORTED_VERSION);
            top.put("name", name == null ? "" : name);
            top.put("author", author == null ? "" : author);
            top.put("updated", updated == null ? "" : updated);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < rules.size(); i++) {
                Rules.Rule r = rules.get(i);
                JSONObject o = new JSONObject();
                o.put("src", r.src);
                o.put("dst", r.dst);
                o.put("host", r.host == null ? "*" : r.host);
                o.put("act", r.act == null ? "*" : r.act);
                o.put("allow", r.allow);
                arr.put(o);
            }
            top.put("rules", arr);
            return top.toString(2);
        } catch (Throwable th) {
            return "";
        }
    }

    private static String describe(Rules.Rule r) {
        return (r.src == null ? "?" : r.src) + " → " + (r.dst == null ? "?" : r.dst);
    }

    // ------------------------------------------------------------------
    // 清单解析 / 序列化
    // ------------------------------------------------------------------

    /** 解析清单。整体结构错就抛（不能拿半份清单误导用户），单条错就跳过。 */
    public static Index parseIndex(String text) throws RemoteException {
        Index index = new Index();
        JSONObject top;
        try {
            top = new JSONObject(text);
        } catch (Throwable th) {
            throw new RemoteException("清单不是 JSON");
        }
        JSONArray arr = top.optJSONArray("packs");
        if (arr == null) {
            throw new RemoteException("清单里没有 packs 数组");
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            Entry e = new Entry();
            e.id = o.optString("id", "");
            e.name = o.optString("name", "");
            e.desc = o.optString("desc", "");
            e.file = o.optString("file", "");
            e.version = o.optInt("version", 1);
            e.count = o.optInt("count", 0);
            e.allowCount = o.optInt("allowCount", 0);
            e.updatedAt = o.optString("updatedAt", "");
            JSONArray apps = o.optJSONArray("apps");
            if (apps != null) {
                for (int k = 0; k < apps.length() && e.apps.size() < MAX_APPS; k++) {
                    String pkg = apps.optString(k, "");
                    if (pkg.length() > 0 && !e.apps.contains(pkg)) {
                        e.apps.add(pkg);        // 旧清单没有 apps：读成空列表，不报错
                    }
                }
            }
            if (e.id.length() == 0 || e.file.length() == 0) {
                continue;                       // 缺 id/file 的条目没法用，跳过而不是整体失败
            }
            if (index.find(e.id) != null) {
                continue;                       // 同 id 重复：先出现的赢
            }
            index.packs.add(e);
        }
        return index;
    }

    /** 序列化清单（上传时写回、测试里做往返校验）。 */
    public static String toJson(Index index) {
        try {
            JSONObject top = new JSONObject();
            top.put("schema", 1);
            top.put("updatedAt", today());
            JSONArray arr = new JSONArray();
            for (int i = 0; i < index.packs.size(); i++) {
                Entry e = index.packs.get(i);
                JSONObject o = new JSONObject();
                o.put("id", e.id);
                o.put("name", e.name);
                o.put("desc", e.desc == null ? "" : e.desc);
                o.put("file", e.file);
                o.put("version", e.version);
                o.put("count", e.count);
                if (e.allowCount > 0) {
                    o.put("allowCount", e.allowCount);
                }
                o.put("updatedAt", e.updatedAt);
                if (e.apps != null && !e.apps.isEmpty()) {
                    JSONArray apps = new JSONArray();
                    for (int k = 0; k < e.apps.size() && k < MAX_APPS; k++) {
                        apps.put(e.apps.get(k));
                    }
                    o.put("apps", apps);
                }
                arr.put(o);
            }
            top.put("packs", arr);
            return top.toString(2);
        } catch (Throwable th) {
            return "{\"schema\":1,\"packs\":[]}";
        }
    }

    /**
     * 清单条目的检索串：包名、id、说明、作用于的应用包名，统一小写。
     *
     * <p>搜索是<b>本地过滤</b>：清单只有几十条，输入框每敲一个字就回源一次，
     * 既慢又会把 CDN 打到限流。
     */
    public static String searchKey(Entry e) {
        if (e == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(e.name == null ? "" : e.name).append('\n')
                .append(e.id == null ? "" : e.id).append('\n')
                .append(e.desc == null ? "" : e.desc);
        for (int i = 0; i < e.apps.size(); i++) {
            sb.append('\n').append(e.apps.get(i));
        }
        return sb.toString().toLowerCase(java.util.Locale.US);
    }

    /** 这条清单是否匹配搜索词（空词 = 全匹配）。 */
    public static boolean matches(Entry e, String query) {
        String q = query == null ? "" : query.trim();
        if (q.length() == 0) {
            return true;
        }
        return containsIgnoreCase(searchKey(e), q);
    }

    /** 大小写不敏感包含：给 UI 把「翻译后的应用名」也加进匹配范围用。 */
    public static boolean containsIgnoreCase(String haystack, String needle) {
        if (haystack == null || needle == null) {
            return false;
        }
        String n = needle.trim();
        if (n.length() == 0) {
            return true;
        }
        return haystack.toLowerCase(java.util.Locale.US)
                .contains(n.toLowerCase(java.util.Locale.US));
    }

    /** 今天是哪天（yyyy-MM-dd）。包里的 updated 字段只认这个格式。 */
    public static String today() {        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
        return f.format(new java.util.Date());
    }

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------

    private static String get(String url, int maxBytes) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(10000);
        c.setInstanceFollowRedirects(true);
        c.setRequestMethod("GET");
        c.setRequestProperty("User-Agent", "NoJump-RulesCenter");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IllegalStateException("HTTP " + code);
            }
            return read(c.getInputStream(), maxBytes);
        } finally {
            c.disconnect();
        }
    }

    private static String getFile(String token, String path) throws Exception {
        HttpURLConnection c = open(token, "GET", path, null);
        try {
            int code = c.getResponseCode();
            if (code == 404) {
                return null;
            }
            if (code != 200) {
                throw new IllegalStateException("HTTP " + code + " " + errBody(c));
            }
            String body = read(c.getInputStream(), MAX_INDEX_BYTES);
            JSONObject o = new JSONObject(body);
            return decode(o.optString("content", ""));
        } finally {
            c.disconnect();
        }
    }

    private static String shaOf(String token, String path) {
        try {
            HttpURLConnection c = open(token, "GET", path, null);
            try {
                if (c.getResponseCode() != 200) {
                    return null;
                }
                JSONObject o = new JSONObject(read(c.getInputStream(), MAX_INDEX_BYTES));
                return o.optString("sha", null);
            } finally {
                c.disconnect();
            }
        } catch (Throwable th) {
            return null;
        }
    }

    private static void put(String token, String path, String text, String message,
                            String sha) throws RemoteException {
        try {
            JSONObject body = new JSONObject();
            body.put("message", message == null ? "更新规则" : message);
            body.put("content", encode(text));
            body.put("branch", BRANCH);
            if (sha != null && sha.length() > 0) {
                body.put("sha", sha);
            }
            HttpURLConnection c = open(token, "PUT", path, body.toString());
            try {
                int code = c.getResponseCode();
                if (code != 200 && code != 201) {
                    throw new RemoteException("写入失败 HTTP " + code + " " + errBody(c));
                }
            } finally {
                c.disconnect();
            }
        } catch (RemoteException re) {
            throw re;
        } catch (Throwable th) {
            throw new RemoteException("上传失败：" + brief(th));
        }
    }

    /** 每个路径单独拼 —— 斜杠和中文都得自己管好，别指望 URL 构造器。 */
    static String apiPath(String path) {
        StringBuilder sb = new StringBuilder(API);
        String[] seg = path.split("/");
        for (int i = 0; i < seg.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            try {
                sb.append(URLEncoder.encode(seg[i], "UTF-8").replace("+", "%20"));
            } catch (Throwable th) {
                sb.append(seg[i]);
            }
        }
        return sb.toString();
    }

    private static HttpURLConnection open(String token, String method, String path, String body)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(apiPath(path)).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", "NoJump-RulesCenter");
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(bytes.length);
            OutputStream out = c.getOutputStream();
            try {
                out.write(bytes);
                out.flush();
            } finally {
                out.close();
            }
        }
        return c;
    }

    private static String read(InputStream in, int maxBytes) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > maxBytes) {
                    throw new IllegalStateException("响应过大");
                }
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static String errBody(HttpURLConnection c) {
        try {
            InputStream in = c.getErrorStream();
            return in == null ? "" : read(in, 4096).replace('\n', ' ');
        } catch (Throwable th) {
            return "";
        }
    }

    /** base64（GitHub Contents API 要求） */
    static String encode(String text) throws Exception {
        return android.util.Base64.encodeToString(text.getBytes("UTF-8"),
                android.util.Base64.NO_WRAP);
    }

    static String decode(String b64) throws Exception {
        String clean = b64.replaceAll("\\s", "");
        byte[] bytes = android.util.Base64.decode(clean, android.util.Base64.DEFAULT);
        return new String(bytes, "UTF-8");
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    public static String joinPath(String base, String rel) {
        if (base.endsWith("/")) {
            return base + rel;
        }
        return base + "/" + rel;
    }

    /**
     * 包 id：名称转 slug；含非 ASCII 时补短哈希，保证是合法的仓库路径。
     *
     * <p>放这里而不是 UI 里，是因为它是「仓库里那个文件名」的规则，属于数据层。
     */
    public static String slug(String name) {
        if (name == null) {
            return "pack";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 32; i++) {
            char c = name.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9') {
                sb.append(Character.toLowerCase(c));
            } else if (c == '-' || c == '_') {
                sb.append(c);
            } else if (c == ' ' && sb.length() > 0 && sb.charAt(sb.length() - 1) != '-') {
                sb.append('-');
            }
        }
        String base = sb.toString();
        boolean ascii = true;
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) > 127) {
                ascii = false;
                break;
            }
        }
        if (base.length() == 0 || !ascii) {
            base = (base.length() == 0 ? "pack" : base) + "-" + Integer.toHexString(name.hashCode());
        }
        return base;
    }

    static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Throwable th) {
            return url;
        }
    }

    private static String safeName(Entry e) {
        return e.name == null || e.name.length() == 0 ? e.id : e.name;
    }

    private static String brief(Throwable th) {
        String m = th.getMessage();
        return th.getClass().getSimpleName() + (m == null ? "" : ":" + m);
    }
}
