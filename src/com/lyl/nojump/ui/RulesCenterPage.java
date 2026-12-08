package com.lyl.nojump.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.PackInstaller;
import com.lyl.nojump.data.PackIoAndroid;
import com.lyl.nojump.data.PackSpec;
import com.lyl.nojump.data.RulesRepo;

/**
 * 规则中心（阶段 1 自检页）。
 *
 * <p><b>这一版只做“看”，不做“装”</b>：从剪贴板读一段规则包 JSON，跑严格解析，
 * 再算出“如果安装会新增 / 重复 / 冲突 / 被拒各几条”，把每条的错误码列出来。
 * 它不写任何文件、不改镜像、不建队列 —— 所以随便点、随便试，不会动到现有规则。
 *
 * <p>为什么不直接做安装：commit / uninstall / drain 还没写（见 PackInstaller 的文件头）。
 * 在没有事务与回滚的情况下让用户点“安装”，就是把用户规则置于无法恢复的状态。
 *
 * <p><b>必须是 SubPage，不能自己往 root 里塞裸 View</b>：这个包的清单是二进制重打包的，
 * 二级页都是同一棵 View 树里的子层。自己 removeAllViews 再 addView 会有两个后果 ——
 * ① 主界面被抹掉，退不回去；② 宿主 onBackPressed 认的是 SubPage（closeTop），
 * 认不出裸 View，于是直接 super.onBackPressed() 结束 Activity，看起来就是“退回桌面”。
 * 当时的 2.0.1 两个毛病（点返回 / 侧滑都掉到桌面）都是这一条造成的。
 */
public final class RulesCenterPage {

    /**
     * 本页固定用这一个 packId。
     *
     * <p>规则包格式里没有 id 字段（§14.1），让用户手填一个 id 只会填错。固定成同一个，
     * 于是"同一个入口再装一次"= 走更新路径（§5.4），不会每次都多出一个包。
     */
    private static final String PACK_ID = "local-self-test";
    private static final String PACK_NAME = "规则中心自测包";

    private RulesCenterPage() {
    }

    /**
     * 打开页面。
     *
     * @param act     宿主 Activity
     * @param root    MainActivity 的内容容器
     * @param iTop    顶部留白（状态栏 / 标题栏）
     * @param iBottom 底部留白（导航栏）
     */
    public static void open(final Activity act, final FrameLayout root,
                            final int iTop, final int iBottom) {
        if (act == null || root == null) {
            return;
        }

        final SubPage page = SubPage.open(act, root, iTop, iBottom, "规则中心",
                "读一段规则包 JSON，看哪些条目会被接受。只读预览，不写文件。");

        int iSide = UiKit.dp(act, 18.0f);

        final ScrollView scroll = new ScrollView(act);
        scroll.setFillViewport(true);
        final LinearLayout box = UiKit.column(act);
        box.setPadding(iSide, UiKit.dp(act, 10.0f), iSide, UiKit.dp(act, 18.0f));
        scroll.addView(box, new FrameLayout.LayoutParams(-1, -2));
        page.body().addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1.0f));

        final LinearLayout card = UiKit.column(act);
        card.setBackground(UiKit.card(act, 18.0f));
        card.setPadding(UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f),
                UiKit.dp(act, 16.0f), UiKit.dp(act, 14.0f));
        final TextView body = UiKit.text(act, hint(), 13.0f, UiKit.INK2, false);
        body.setTextIsSelectable(true);
        card.addView(body, new LinearLayout.LayoutParams(-1, -2));
        box.addView(card, new LinearLayout.LayoutParams(-1, -2));

        // 底部动作区：和页面一起滑入，不悬浮
        LinearLayout foot = UiKit.column(act);
        foot.setPadding(iSide, UiKit.dp(act, 8.0f), iSide, UiKit.dp(act, 14.0f));

        TextView fromClip = UiKit.button(act, "读剪贴板里的包", true);
        fromClip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String text = readClipboard(act);
                if (text == null || text.trim().isEmpty()) {
                    Toast.makeText(act, "剪贴板是空的", Toast.LENGTH_SHORT).show();
                    return;
                }
                body.setText(analyze(act, text));
                scroll.scrollTo(0, 0);
            }
        });
        foot.addView(fromClip, new LinearLayout.LayoutParams(-1, -2));

        final TextView install = UiKit.button(act, "安装到本机规则", false);
        LinearLayout.LayoutParams lpInstall = new LinearLayout.LayoutParams(-1, -2);
        lpInstall.topMargin = UiKit.dp(act, 10.0f);
        install.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                installHere(act, body, scroll, install);
            }
        });
        foot.addView(install, lpInstall);

        TextView uninstall = UiKit.dangerButton(act, "卸载本页装的包");
        LinearLayout.LayoutParams lpUn = new LinearLayout.LayoutParams(-1, -2);
        lpUn.topMargin = UiKit.dp(act, 10.0f);
        uninstall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                uninstallHere(act, body, scroll, uninstall);
            }
        });
        foot.addView(uninstall, lpUn);
        page.body().addView(foot, new LinearLayout.LayoutParams(-1, -2));
    }

    /**
     * 安装：解析 -> 后台跑事务 -> 回主线程显示结果。
     *
     * <p>为什么必须开线程：drain 是同步阻塞的，一次要发 N 条 Intent 加一次 SYNC，
     * 在 UI 线程跑会直接 ANR（§6.5.7 明确"不得在主线程调"）。
     */
    private static void installHere(final Activity act, final TextView body,
                                    final ScrollView scroll, final TextView button) {
        String text = readClipboard(act);
        if (text == null || text.trim().isEmpty()) {
            Toast.makeText(act, "剪贴板是空的", Toast.LENGTH_SHORT).show();
            return;
        }
        final PackSpec.Parsed parsed;
        try {
            parsed = PackSpec.parseStrict(text);
        } catch (PackSpec.PackException e) {
            body.setText("整包被拒：" + e.code + "\n\n" + e.getMessage()
                    + "\n\n（整包级错误一条都不接受，所以没有安装。）");
            scroll.scrollTo(0, 0);
            return;
        } catch (RuntimeException e) {
            body.setText("解析失败：" + e.getClass().getSimpleName() + "\n" + e.getMessage());
            return;
        }
        if (parsed.accepted.isEmpty()) {
            Toast.makeText(act, "没有可安装的条目", Toast.LENGTH_SHORT).show();
            return;
        }

        button.setEnabled(false);
        body.setText("正在写入本机规则并逐条派发（" + parsed.accepted.size()
                + " 条）…\n\n这一步会真的改 rules.json，别退出。");
        scroll.scrollTo(0, 0);

        new Thread(new Runnable() {
            @Override
            public void run() {
                final PackInstaller.Result r = PackInstaller.install(
                        new PackIoAndroid(act), parsed, PACK_ID, PACK_NAME, 1,
                        PackInstaller.nowStamp());
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        button.setEnabled(true);
                        body.setText(renderResult(act, r));
                        scroll.scrollTo(0, 0);
                    }
                });
            }
        }, "pack-install").start();
    }

    /**
     * 卸载本页装的那个包（packId 固定，见文件头）。同样必须开线程。
     *
     * <p>它会真的删规则 —— 但只删"仍满足 C1∧C2∧C3∧C4"的那些。用户改过 allow、改过分组、
     * 或手动重建过的规则一律不动（§5.9 的 D1-D4）。
     */
    private static void uninstallHere(final Activity act, final TextView body,
                                      final ScrollView scroll, final TextView button) {
        button.setEnabled(false);
        body.setText("正在卸载（只删仍然归属于该包的规则）…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final PackInstaller.Result r = PackInstaller.uninstall(
                        new PackIoAndroid(act), PACK_ID, PackInstaller.nowStamp());
                act.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        button.setEnabled(true);
                        body.setText(renderResult(act, r));
                        scroll.scrollTo(0, 0);
                    }
                });
            }
        }, "pack-uninstall").start();
    }

    /** 结果文案（§15.2 的展示口径：调用层就是调用层，别写成系统侧生效）。 */
    private static String renderResult(Activity act, PackInstaller.Result r) {
        StringBuilder sb = new StringBuilder();
        sb.append("结果：").append(r.code).append('\n');
        if (r.seq > 0) {
            sb.append("事务 seq：").append(r.seq).append('\n');
        }
        sb.append("本次新增 ").append(r.added).append(" 条，删除 ")
                .append(r.removed).append(" 条\n");
        if (r.note != null && r.note.length() > 0) {
            sb.append("说明：").append(r.note).append('\n');
        }

        if (PackInstaller.R_DISPATCH_ATTEMPTED.equals(r.code)) {
            sb.append("\n本机规则已写入，DEL/ADD 与批尾 SYNC 都已按 seq 顺序调用过。\n")
                    .append("注意：这只表示\"调用交出去了\"。system_server 是否接收、\n")
                    .append("是否写盘、是否对拦截生效，本应用看不到（没有回执）。\n")
                    .append("要确认生效，请用「诊断记录」看下一次跳转的决策。");
        } else if (PackInstaller.R_QUEUED.equals(r.code)
                || PackInstaller.R_APPLIED_AWAITING_BATCH.equals(r.code)
                || PackInstaller.R_DISPATCH_PARTIAL.equals(r.code)
                || PackInstaller.R_DISPATCH_STATE_PENDING.equals(r.code)) {
            sb.append("\n指令还在队列里（QUEUED），下次启动或再操作一次会自动重放。\n")
                    .append("DEL/ADD 是幂等的，重放不会重复生效。");
        } else if (PackInstaller.R_NO_CHANGE.equals(r.code)) {
            sb.append("\n这个包的内容已经全在镜像里，什么都没改。");
        } else if (PackInstaller.R_LOCAL_ONLY.equals(r.code)) {
            sb.append("\n只改了本机记录，没有需要派发的系统指令。");
        } else if (PackInstaller.R_PACK_BUSY.equals(r.code)) {
            sb.append("\n上一个操作还没收尾（txn 还在），等它结束再试。");
        } else if (PackInstaller.R_ROLLED_BACK.equals(r.code)) {
            sb.append("\n已经回到操作前的状态，规则没有变化。");
        } else if (PackInstaller.R_ROLLBACK_FAILED.equals(r.code)) {
            sb.append("\n回滚失败，规则可能处于中间状态 —— 不要继续操作，先导出备份。");
        }
        try {
            Rules now = RulesRepo.load(act);
            sb.append("\n\n当前镜像共 ").append(now.rules.size()).append(" 条规则。");
        } catch (RuntimeException ignored) {
        }
        return sb.toString();
    }

    private static String readClipboard(Activity act) {
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                return null;
            }
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                return null;
            }
            CharSequence cs = clip.getItemAt(0).coerceToText(act);
            return cs == null ? null : cs.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 只解析 + 预览，不写盘。
     *
     * <p>文本里的任何失败都在这里被翻译成一句人话 + 错误码，页面不抛异常。
     */
    private static String analyze(Activity act, String text) {
        StringBuilder sb = new StringBuilder();
        PackSpec.Parsed parsed;
        try {
            parsed = PackSpec.parseStrict(text);
        } catch (PackSpec.PackException e) {
            return "整包被拒：" + e.code + "\n\n" + e.getMessage()
                    + "\n\n（整包级错误：结构、版本、条数、体积。这类错误一条都不接受。）";
        } catch (RuntimeException e) {
            return "解析时出现意外错误：" + e.getClass().getSimpleName()
                    + "\n" + e.getMessage();
        }

        sb.append("解析通过：version=").append(parsed.version)
                .append("，接受 ").append(parsed.accepted.size())
                .append(" 条，拒绝 ").append(parsed.rejected.size())
                .append(" 条，写入形态含通配 ").append(parsed.wildcardCount).append(" 条\n");

        if (!parsed.rejected.isEmpty()) {
            sb.append("\n— 被拒条目 —\n");
            for (int i = 0; i < parsed.rejected.size(); i++) {
                PackSpec.Rejected r = parsed.rejected.get(i);
                sb.append("#").append(r.index).append("  ").append(r.code);
                if (r.act != null) {
                    sb.append("  act=").append(r.act);
                }
                sb.append("\n");
            }
        }
        if (!parsed.warnings.isEmpty()) {
            sb.append("\n— 提示 —\n");
            for (int i = 0; i < parsed.warnings.size(); i++) {
                sb.append(parsed.warnings.get(i)).append("\n");
            }
        }

        Rules mirror = RulesRepo.load(act);
        PackInstaller.InstallPreview p = PackInstaller.preview(mirror, parsed);
        sb.append("\n— 如果安装（预览，未写盘）—\n");
        sb.append("会新增 ").append(p.willInstall.size()).append(" 条\n");
        sb.append("已存在（重复） ").append(p.dup.size()).append(" 条\n");
        sb.append("冲突（同 key 但放行/拦截相反） ").append(p.conflict.size()).append(" 条\n");
        if (p.invalidSkipped > 0) {
            sb.append("镜像里发现 ").append(p.invalidSkipped).append(" 条无效规则，已跳过\n");
        }

        if (!p.conflict.isEmpty()) {
            sb.append("\n冲突明细（保留本机那条，不会被覆盖）：\n");
            for (int i = 0; i < p.conflict.size(); i++) {
                Rules.Rule r = p.conflict.get(i);
                sb.append("  ").append(r.src).append(" → ").append(r.dst)
                        .append("  ").append(r.act).append("\n");
            }
        }

        sb.append("\n当前镜像共 ").append(mirror.rules.size()).append(" 条规则。\n");
        sb.append("\n（本页只读：没有写任何文件，也没有建队列。）");
        return sb.toString();
    }

    private static String hint() {
        return "用法：\n"
                + "1. 在任意地方复制一段规则包 JSON（format=nojump-pack，schema=1，version=8）；\n"
                + "2. 点下面的「读剪贴板里的包」；\n"
                + "3. 这里会显示：整包是否通过、每条被拒的错误码、以及“如果安装会新增/重复/冲突几条”。\n\n"
                + "这一版只做只读预览，不会改动你现有的任何规则。\n"
                + "安装/卸载/回滚需要事务与回滚机制，还没接进来。";
    }
}
