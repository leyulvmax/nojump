package com.lyl.nojump.ui;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.lyl.nojump.core.DiagExport;
import com.lyl.nojump.core.DiagReader;
import com.lyl.nojump.core.Health;
import com.lyl.nojump.core.HookStatus;
import com.lyl.nojump.data.RulesRepo;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 诊断记录页（二级界面）。
 *
 * 这个包的清单是二进制重打包的，新增组件要动 AXML，所以二级页都是同一棵 View 树里的子层；
 * 视觉上和跳页一致，返回键由宿主统一收。
 *
 * 这里只负责「看」：写入在 system_server，界面读不到数据就是空列表，不弹错误 ——
 * 用户装完模块还没重启时本来就是空的。
 */
public final class DiagPage {

    /** 一次最多读这么多条，够看一轮复现，又不会把页面撑爆 */
    private static final int MAX_ROWS = 800;

    private static final String[] FILTER_NAMES = {"全部", "未解析", "已放行", "已阻止", "已询问", "被过滤", "异常"};
    private static final String[] FILTER_KEYS = {"all", "unresolved", "allow", "block", "ask", "filtered", "error"};

    private DiagPage() {
    }

    public static void open(final Activity act, final FrameLayout root, final int iTop, final int iBottom) {
        final SubPage page = SubPage.open(act, root, iTop, iBottom, "诊断记录",
                "跳转 Hook 的捕获、解析、过滤和决策过程。");

        LinearLayout box = UiKit.column(act);
        int iSide = UiKit.dp(act, 18.0f);
        box.setPadding(iSide, UiKit.dp(act, 8.0f), iSide, UiKit.dp(act, 24.0f));

        // 运行状态卡：先给一句结论，细节压到下一行。
        // 诊断页是排障入口，但不该让人一上来就读 "core=1 result=0"。
        LinearLayout healthCard = UiKit.column(act);
        healthCard.setBackground(UiKit.card(act, 18.0f));
        healthCard.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f), UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f));
        LinearLayout healthHead = UiKit.row(act);
        healthHead.addView(UiKit.text(act, "运行状态", 13.0f, UiKit.INK2, false),
                new LinearLayout.LayoutParams(0, -2, 1.0f));
        final TextView stateView = UiKit.text(act, "", 13.0f, UiKit.INK2, true);
        healthHead.addView(stateView);
        healthCard.addView(healthHead);
        final TextView detailView = UiKit.text(act, "", 11.5f, UiKit.INK2, false);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(-1, -2);
        detailLp.topMargin = UiKit.dp(act, 6.0f);
        healthCard.addView(detailView, detailLp);
        final TextView faultView = UiKit.text(act, "", 11.5f, UiKit.DANGER, false);
        LinearLayout.LayoutParams faultLp = new LinearLayout.LayoutParams(-1, -2);
        faultLp.topMargin = UiKit.dp(act, 4.0f);
        healthCard.addView(faultView, faultLp);
        // 兼容性缺项：没有缺项时整行隐藏，正常人看不到这一行
        final TextView compatView = UiKit.text(act, "", 11.5f, UiKit.INK2, false);
        LinearLayout.LayoutParams compatLp = new LinearLayout.LayoutParams(-1, -2);
        compatLp.topMargin = UiKit.dp(act, 4.0f);
        healthCard.addView(compatView, compatLp);
        box.addView(healthCard);

        // 状态行：条数 / 丢弃 / 最近
        final TextView statusView = UiKit.text(act, "", 12.5f, UiKit.INK2, false);
        LinearLayout status = UiKit.column(act);
        status.setBackground(UiKit.card(act, 18.0f));
        status.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f), UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f));
        status.addView(statusView);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-1, -2);
        statusLp.topMargin = UiKit.dp(act, 10.0f);
        box.addView(status, statusLp);

        // 这句必须常驻：没有记录不等于没有跳转，是这套诊断最容易误读的地方
        LinearLayout warn = UiKit.column(act);
        warn.setBackground(UiKit.tonal(act, 18.0f, UiKit.ACCENT_SOFT));
        warn.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 12.0f), UiKit.dp(act, 16.0f), UiKit.dp(act, 12.0f));
        LinearLayout.LayoutParams warnLp = new LinearLayout.LayoutParams(-1, -2);
        warnLp.topMargin = UiKit.dp(act, 10.0f);
        warn.addView(UiKit.text(act,
                "没有记录 ≠ 没有跳转。可能请求没经过 ActivityStarter / Service Hook，"
                        + "或者写盘失败。微信小程序若只是进程内换页、没有新的 Activity 启动，这里看不到。",
                11.5f, UiKit.INK2, false));
        box.addView(warn, warnLp);

        // 筛选：7 个标签一行放不下，套横向滚动，别把「异常」裁掉
        LinearLayout bar = UiKit.row(act);
        bar.setPadding(0, UiKit.dp(act, 12.0f), 0, UiKit.dp(act, 4.0f));
        HorizontalScrollView chipsScroll = new HorizontalScrollView(act);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setClipToPadding(false);
        chipsScroll.addView(bar);
        box.addView(chipsScroll);

        final LinearLayout listBox = UiKit.column(act);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, -2);
        listLp.topMargin = UiKit.dp(act, 4.0f);
        box.addView(listBox, listLp);

        ScrollView scrollView = new ScrollView(act);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);
        scrollView.addView(box, new ScrollView.LayoutParams(-1, -2));
        page.body().addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1.0f));

        final String[] cur = new String[]{"all"};
        final List<View> chips = new ArrayList<View>();
        for (int i = 0; i < FILTER_NAMES.length; i++) {
            final String key = FILTER_KEYS[i];
            TextView chip = UiKit.text(act, FILTER_NAMES[i], 12.0f, UiKit.INK2, false);
            chip.setPadding(UiKit.dp(act, 10.0f), UiKit.dp(act, 6.0f),
                    UiKit.dp(act, 10.0f), UiKit.dp(act, 6.0f));
            chip.setBackground(UiKit.stroke(act, 14.0f, UiKit.CARD, UiKit.LINE));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    cur[0] = key;
                    paintChips(chips, cur[0]);
                    fill(act, listBox, DiagReader.tail(act, MAX_ROWS), cur[0]);
                }
            });
            chips.add(chip);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = UiKit.dp(act, 6.0f);
            bar.addView(chip, lp);
        }
        paintChips(chips, "all");

        final Runnable reload = new Runnable() {
            @Override
            public void run() {
                List<DiagReader.Item> all = DiagReader.tail(act, MAX_ROWS);
                paintHealth(act, stateView, detailView, faultView, compatView);
                paintStatus(act, statusView, all);
                fill(act, listBox, all, cur[0]);
            }
        };
        reload.run();

        page.action("清空", UiKit.INK3, false, new Runnable() {
            @Override
            public void run() {
                RulesRepo.clearDiag(act);
                toast(act, "已清空");
                // 清空走的是下发到 system_server 的 op 通道，等它落盘再回读
                new Handler(Looper.getMainLooper()).postDelayed(reload, 500L);
            }
        });
        page.action("导出", UiKit.ACCENT, true, new Runnable() {
            @Override
            public void run() {
                DiagExport.share(act);
            }
        });
    }

    /**
     * 运行状态：先说「能不能用」，再说「哪一项缺」。
     *
     * 三句话必须能分开读出来，所以分三个控件：
     * 状态词（正常 / 部分可用 / 不可用 / 未上报）、细节行、最近异常行。
     * 「未上报」不能显示成「正常」—— 装完没重启、心跳被系统设置库挡掉，
     * 都会是「没有信息」，这两种情况下模块是否在拦完全未知。
     */
    private static void paintHealth(Activity act, TextView stateView, TextView detailView, TextView faultView,
                                    TextView compatView) {
        long ts = HookStatus.ts(act);
        int st = HookStatus.state(act);
        String detail = HookStatus.detail(act);
        String fault = HookStatus.fault(act);
        boolean alive = ts > 0 && System.currentTimeMillis() - ts < 3600000L;
        if (!alive) {
            stateView.setText("未上报");
            stateView.setTextColor(UiKit.INK3);
            detailView.setText(ts > 0
                    ? "心跳已过期（最近一次 " + time(ts) + "）：可能刚重启还没注入，或模块被停用、被熔断。"
                    : "还没有收到系统侧的状态。装完模块要重启一次才生效。");
        } else {
            stateView.setText(Health.name(st));
            stateView.setTextColor(st == Health.OK ? UiKit.OK
                    : st == Health.PARTIAL ? UiKit.ACCENT
                    : st == Health.DEAD ? UiKit.DANGER : UiKit.INK3);
            detailView.setText(detail == null || detail.isEmpty()
                    ? "系统侧没有报细节（旧版本模块只写心跳）。" : detail);
        }
        if (fault == null || fault.isEmpty()) {
            faultView.setVisibility(View.GONE);
        } else {
            faultView.setVisibility(View.VISIBLE);
            faultView.setText("最近异常：" + fault);
        }
        // 兼容性缺项：只在真的缺了什么时出现。
        // 全绿时整行隐藏 —— 用户不需要知道我们有几项探测是过的。
        String missing = alive ? missingLines(HookStatus.compat(act)) : "";
        if (missing.isEmpty()) {
            compatView.setVisibility(View.GONE);
        } else {
            compatView.setVisibility(View.VISIBLE);
            compatView.setText(missing);
        }
    }

    /**
     * 从兼容性报告里只挑「✗」那几行，压成一句话。
     *
     * <p>这是自家格式，直接按行解析：报告的多行全文在导出里，界面上只给缺什么、
     * 缺了会怎样。「- 」开头的 ROM 项本来就标成不适用，不算缺项。
     */
    static String missingLines(String report) {
        if (report == null || report.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(96);
        for (String line : report.split("\n")) {
            String t = line.trim();
            if (!t.startsWith("✗")) {
                continue;
            }
            String body = t.substring(1).trim();
            if (sb.length() > 0) {
                sb.append("；");
            }
            sb.append(body);
            if (sb.length() > 150) {
                sb.append("…");
                break;
            }
        }
        return sb.length() == 0 ? "" : "兼容性缺项：" + sb;
    }

    private static String time(long ts) {
        try {
            return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(ts));
        } catch (Throwable unused) {
            return String.valueOf(ts);
        }
    }

    private static void paintStatus(Activity act, TextView view, List<DiagReader.Item> all) {
        long[] meta = DiagReader.meta(act);
        long lastTs = meta[2] > 0 ? meta[2] : (all.isEmpty() ? 0 : all.get(all.size() - 1).t);
        view.setText("事件 " + (meta[0] > 0 ? meta[0] : all.size()) + " 条"
                + (meta[1] > 0 ? " · 队列丢弃 " + meta[1] : "")
                + (lastTs > 0 ? " · 最近 " + new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(lastTs)) : " · 暂无记录"));
    }

    private static void toast(Context ctx, String s) {
        try {
            Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show();
        } catch (Throwable unused) {
        }
    }

    private static void paintChips(List<View> chips, String active) {
        for (int i = 0; i < chips.size(); i++) {
            View v = chips.get(i);
            boolean on = FILTER_KEYS[i].equals(active);
            if (v instanceof TextView) {
                ((TextView) v).setTextColor(on ? UiKit.ACCENT_INK : UiKit.INK2);
                v.setBackground(on
                        ? UiKit.stroke(v.getContext(), 14.0f, UiKit.ACCENT_SOFT, UiKit.ACCENT)
                        : UiKit.stroke(v.getContext(), 14.0f, UiKit.CARD, UiKit.LINE));
            }
        }
    }

    private static boolean match(DiagReader.Item it, String key) {
        if ("all".equals(key)) {
            return true;
        }
        if ("unresolved".equals(key)) {
            return "request_unresolved".equals(it.ev) || (!it.resolved && "decision_filtered".equals(it.ev) && "unresolved".equals(it.filter));
        }
        if ("allow".equals(key)) {
            return "decision_allow".equals(it.ev) || "replay_submitted".equals(it.ev);
        }
        if ("block".equals(key)) {
            return "decision_block".equals(it.ev);
        }
        if ("ask".equals(key)) {
            return "decision_ask".equals(it.ev);
        }
        if ("filtered".equals(key)) {
            return "decision_filtered".equals(it.ev);
        }
        return "hook_error".equals(it.ev) || "replay_failed".equals(it.ev);
    }

    private static void fill(Activity act, LinearLayout listBox, List<DiagReader.Item> all, String key) {
        listBox.removeAllViews();
        int shown = 0;
        // 倒序：最近的在上
        for (int i = all.size() - 1; i >= 0 && shown < 300; i--) {
            DiagReader.Item it = all.get(i);
            if (!match(it, key)) {
                continue;
            }
            listBox.addView(row(act, it));
            shown++;
        }
        if (shown == 0) {
            listBox.addView(UiKit.text(act, "这个筛选下没有记录。", 12.5f, UiKit.INK3, false));
        }
    }

    private static View row(final Activity act, final DiagReader.Item it) {
        LinearLayout card = UiKit.column(act);
        card.setBackground(UiKit.card(act, 16.0f));
        card.setPadding(UiKit.dp(act, 14.0f), UiKit.dp(act, 12.0f), UiKit.dp(act, 14.0f), UiKit.dp(act, 12.0f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = UiKit.dp(act, 8.0f);
        card.setLayoutParams(lp);

        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(it.t));
        String[] parts = routeOf(it);
        String right = labelOf(it.ev);
        int color = colorOf(it.ev);

        // 第一行：时间 + 事件类型
        LinearLayout head = UiKit.row(act);
        head.addView(UiKit.text(act, time, 11.5f, UiKit.INK3, false),
                new LinearLayout.LayoutParams(0, -2, 1.0f));
        TextView badge = UiKit.text(act, right, 11.0f, color, true);
        badge.setBackground(UiKit.tonal(act, 10.0f, UiKit.alpha(color, 0.12f)));
        badge.setPadding(UiKit.dp(act, 7.0f), UiKit.dp(act, 2.0f), UiKit.dp(act, 7.0f), UiKit.dp(act, 2.0f));
        head.addView(badge);
        card.addView(head);

        // 第二行：来源 → 目标
        card.addView(UiKit.text(act, parts[0], 13.5f, UiKit.INK, true));
        // 第三行：原因（有组件名就带上，排障时它比包名有用）
        String reasonLine = it.reason == null || it.reason.isEmpty()
                ? (it.err == null || it.err.isEmpty() ? "" : it.err)
                : it.reason + (it.filter != null && !it.filter.isEmpty() && !it.filter.equals(it.reason) ? " · " + it.filter : "");
        if (reasonLine.length() > 0) {
            card.addView(UiKit.text(act, reasonLine, 11.5f, UiKit.INK2, false));
        }
        if (it.ch != null && "svc".equals(it.ch)) {
            card.addView(UiKit.text(act, "Service 通道 · " + it.comp, 11.0f, UiKit.INK3, false));
        } else if (it.comp != null && !it.comp.isEmpty()) {
            card.addView(UiKit.text(act, it.comp, 11.0f, UiKit.INK3, false));
        }

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                detail(act, it);
            }
        });
        return card;
    }

    private static String[] routeOf(DiagReader.Item it) {
        String from = it.caller == null || it.caller.isEmpty() ? "未解析来源" : it.caller;
        String to;
        if (it.target != null && !it.target.isEmpty()) {
            to = it.target;
        } else if (it.creator != null && !it.creator.isEmpty()) {
            to = "PendingIntent(" + it.creator + ")";
        } else {
            to = "未解析目标";
        }
        return new String[]{from + "  →  " + to};
    }

    private static String labelOf(String ev) {
        if (ev == null) {
            return "?";
        }
        if ("hook_enter".equals(ev)) return "进入";
        if ("request_parsed".equals(ev)) return "解析";
        if ("request_unresolved".equals(ev)) return "未解析";
        if ("decision_start".equals(ev)) return "判定";
        if ("decision_allow".equals(ev)) return "放行";
        if ("decision_block".equals(ev)) return "阻止";
        if ("decision_ask".equals(ev)) return "询问";
        if ("decision_filtered".equals(ev)) return "过滤";
        if ("share_detected".equals(ev)) return "分享";
        if ("delegated_detected".equals(ev)) return "代发";
        if ("replay_start".equals(ev)) return "重放";
        if ("replay_submitted".equals(ev)) return "已提交";
        if ("replay_failed".equals(ev)) return "重放失败";
        if ("hook_error".equals(ev)) return "异常";
        if ("svc_start".equals(ev)) return "Service";
        if ("svc_bind".equals(ev)) return "绑定";
        return ev;
    }

    private static int colorOf(String ev) {
        if ("decision_block".equals(ev) || "hook_error".equals(ev) || "replay_failed".equals(ev)) {
            return UiKit.DANGER;
        }
        if ("decision_ask".equals(ev) || "replay_start".equals(ev)) {
            return UiKit.ACCENT;
        }
        if ("decision_allow".equals(ev) || "replay_submitted".equals(ev)) {
            return UiKit.OK;
        }
        if ("svc_start".equals(ev) || "svc_bind".equals(ev)) {
            return UiKit.INK2;
        }
        return UiKit.INK3;
    }

    /** 详情：字段全展开，做成盖在诊断页上的第三层，返回就退回列表 */
    private static void detail(final Activity act, final DiagReader.Item it) {
        if (!(act instanceof MainActivity)) {
            return;
        }
        MainActivity main = (MainActivity) act;
        SubPage page = SubPage.open(act, main.rootView(), main.insetTop(), main.insetBottom(),
                labelOf(it.ev), it.route());

        LinearLayout box = UiKit.column(act);
        int iSide = UiKit.dp(act, 22.0f);
        box.setPadding(iSide, UiKit.dp(act, 8.0f), iSide, UiKit.dp(act, 24.0f));
        box.addView(kv(act, "时间", new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date(it.t))));
        box.addView(kv(act, "事件", it.ev));
        box.addView(kv(act, "通道", "svc".equals(it.ch) ? "Service（ActiveServices）" : "Activity（ActivityStarter）"));
        box.addView(kv(act, "来源", it.caller + (it.uid > 0 ? "  uid=" + it.uid : "")));
        box.addView(kv(act, "目标", it.target));
        box.addView(kv(act, "创建者", it.creator));
        box.addView(kv(act, "组件", it.comp));
        box.addView(kv(act, "页面", it.act));
        box.addView(kv(act, "Action", it.action));
        box.addView(kv(act, "Package", it.pkg));
        box.addView(kv(act, "URI", joinUri(it)));
        box.addView(kv(act, "MIME", it.mime));
        box.addView(kv(act, "flags", "0x" + Integer.toHexString(it.flags)));
        box.addView(kv(act, "显式/隐式", it.explicit ? "显式" : "隐式"));
        box.addView(kv(act, "解析", it.resolved ? "成功" : "未解析"));
        box.addView(kv(act, "决策", it.decision));
        box.addView(kv(act, "原因", it.reason));
        box.addView(kv(act, "过滤", it.filter));
        box.addView(kv(act, "token", it.token));
        box.addView(kv(act, "错误", it.err));
        box.addView(UiKit.spacer(act, 8.0f));
        box.addView(UiKit.text(act,
                "说明：这条记录只证明「代码执行到了这个阶段」，不证明目标界面已经显示。"
                        + "重放类事件只代表请求已交还系统。",
                11.0f, UiKit.INK3, false));

        ScrollView scrollView = new ScrollView(act);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);
        scrollView.addView(box, new ScrollView.LayoutParams(-1, -2));
        page.body().addView(scrollView, new LinearLayout.LayoutParams(-1, 0, 1.0f));
    }

    private static String joinUri(DiagReader.Item it) {
        if (it.scheme == null || it.scheme.isEmpty()) {
            return "";
        }
        return it.scheme + "://" + (it.host == null ? "" : it.host) + "（path/query 不记录）";
    }

    private static View kv(Context ctx, String k, String v) {
        LinearLayout row = UiKit.row(ctx);
        row.setPadding(0, UiKit.dp(ctx, 5.0f), 0, UiKit.dp(ctx, 5.0f));
        TextView key = UiKit.text(ctx, k, 11.5f, UiKit.INK3, false);
        key.setLayoutParams(new LinearLayout.LayoutParams(UiKit.dp(ctx, 78.0f), -2));
        row.addView(key);
        row.addView(UiKit.text(ctx, v == null || v.isEmpty() ? "—" : v, 12.0f, UiKit.INK, false),
                new LinearLayout.LayoutParams(0, -2, 1.0f));
        return row;
    }
}
