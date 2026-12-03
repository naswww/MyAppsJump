/*
 * 我的应用跳板（JumpApp）
 * 许可证：GNU General Public License v3.0（GPL-3.0），与 TVMouse 相同。
 * 详见项目根目录 LICENSE。
 */
package com.tv.home.jump;

import android.content.Context;
import android.util.Log;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 影视音乐后台清理器。
 *
 * 场景：tvmouse 长按切换键拉起跳板 -> 跳到“我的应用”页，但影视/音乐 App
 *       仍在后台播放；此时从“我的应用”再启动优酷会因旧实例残留而退出播放。
 *       故跳转前用本机 adb（127.0.0.1:5555，shell uid）force-stop 这些后台。
 *
 * 权限来源：内嵌 adbkey（电视已信任，实测 TRUSTED），无需 root、无需系统签名。
 *
 * 安全策略（白名单式，宁可漏清不可误杀）：
 *  - PROTECT 命中即跳过：聚好看(目标页宿主)、遥控鼠标(切换键源头)、
 *    跳板自身、自建桌面、系统服务、输入法、投屏。
 *  - MEDIA 精确包 或 SAFE_KEYWORD 命中才清理，且只处理 u0_a*（第三方 uid）。
 *
 * v1.6.0 关键修复：只 force-stop 不够——实测“播放中止但 App 还留在内存”，
 * 真正吃住播放的是页缓存(Cached 500MB+)与 CMA。按 1121 定稿的起播恢复步骤，
 * 清理后必须 `sync ; echo 3 > /proc/sys/vm/drop_caches`（shell uid 可写）。
 * 实测收益：MemAvailable +64MB、Cached -135MB、CmaFree +32MB（40→74MB）。
 * 即使没有影视进程可停，也执行 drop_caches（旧进程退出后页缓存仍在）。
 * v1.7.0：额外清鼠标 App 进程（am kill，保 native daemon）——消除 23:14
 * 实测的"鼠标 RELEASE/TAKEOVER 风暴 → 优酷 ANR"真凶。
 * 整体耗时上限 9s（含 drop_caches ~0.8s），adb 异常静默跳过，不阻塞跳转。
 */
final class MediaCleaner {

    private static final String TAG = "JumpClean";
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 5555;
    private static final String MARKER = "__TVC_DONE__";
    private static final long MAX_WAIT_MS = 9000L;

    /**
     * 遥控鼠标 App 进程——跳板由它的长按切换键拉起，正是"输入风暴"噪音源：
     * MainActivity 反复 resumed/finished 会触发 MouseService 的 RELEASE/TAKEOVER
     * 循环，向优酷注入堆积事件导致 ANR（23:14 实测 input 队列堆 30 个、卡 5.5s）。
     * 系统最近任务的"清理"按钮 kill 掉这个 App 进程后播放即恢复。
     *
     * 关键：用 `am kill`（=killBackgroundProcesses，reason=kill background）而非
     * force-stop。实测 am kill 只清 App 进程，保留 native daemon tvmouse（PPID=1，
     * shell uid，独立 setsid），且 stopped 保持 false 不影响开机自启。
     * 它仍在 PROTECT 集合里，是为了不被影视白名单误杀；这里单独显式清理。
     */
    private static final String MOUSE_APP = "com.tv.remotemouse.v2";

    /** 跳板自身包名：只在落地后的延后清理段回收，第一段绝不能杀自己 */
    private static final String SELF_PKG = "com.tv.home.jump";

    /** 绝不清：杀了会导致跳转失效、切换键失效、桌面丢失或系统异常 */
    private static final Set<String> PROTECT = new HashSet<String>(Arrays.asList(
            "com.jamdeo.tv.vod",          // 聚好看：“我的应用” AppPageActivity 宿主
            "com.tv.remotemouse.v2",      // 遥控鼠标：长按切换键的源头
            "com.tv.home.jump",           // 跳板自身
            "com.tv.tvhome",              // 自建桌面（默认 HOME）
            "com.dangbei.TVlauncher",     // 当贝桌面兜底
            "com.multiscreen.airplay",    // 投屏
            "com.liskovsoft.leankeyboard" // 遥控器输入法
    ));
    private static final String[] PROTECT_PREFIX = {
            "com.hisense.", "com.android.", "com.sohu.inputmethod."
    };

    /** 本机已装的影视 / 直播 / 音乐 / K歌类包 */
    private static final Set<String> MEDIA = new HashSet<String>(Arrays.asList(
            "com.youku.phone", "com.youku.iot",
            "com.qiyi.video.pad",
            "com.tencent.qqlive.audiobox", "com.tencent.tv.qie.qietv",
            "com.ju.miguvideoTV.cmcc", "cn.miguvideo.migutv", "cn.cmvideo.car.play",
            "com.newtv.cboxtv", "com.hyys.tv", "com.netease.filmlytv",
            "com.uzvideo.uz_video", "tv.emby.embyatv.tg", "com.example.hikerview",
            "com.supertws.dubokutv", "com.vlive.vst", "ru.iptvremote.android.iptv.pro",
            "com.xx.blbl", "com.xx.ku129", "com.player.ku9py",
            "com.xgtv.tvhd", "cc.yxtv.tvhd", "com.hdbox.hdhd.tv", "com.aesq.yh",
            "mtv.ys238.tvsd", "mtv.ys.tv246sd", "mtvys.mmb", "com.android.dzhtv",
            "com.live.tv", "cartvlive.tv", "com.hgtv.star", "com.hisen.android.tv",
            "com.oumi.utility.media.hub", "com.trim.tv", "z.fczbtv.free.dd",
            "fun.upup.musicfree", "com.lycoo.lancy.ktv", "top.qukan.dian"
    ));

    /** 兜底关键词：覆盖以后新装的同类 App；均不会命中 PROTECT 中的包 */
    private static final String[] SAFE_KEYWORD = {
            "youku", "qiyi", "qqlive", "migu", "video", "music", "film",
            "iptv", "emby", "ktv", "musicfree", "filmly"
    };

    private MediaCleaner() { }

    /**
     * 同步执行，最多等 MAX_WAIT_MS。返回实际停掉的包数；异常/超时返回 -1。
     * 调用方（JumpActivity）据此决定日志，但无论结果都继续跳转。
     */
    static int clean(final Context ctx) {
        final int[] out = new int[] { -1 };
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                out[0] = doClean(ctx);
            }
        }, "jump-clean");
        t.setDaemon(true);
        t.start();
        try {
            t.join(MAX_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out[0];
    }

    /**
     * v1.8.0 延后清理（落地后 ~2.5s，跑在 RetryReceiver）：
     * 杀鼠标 App 控制面进程 + 回收跳板自身，保 native daemon。
     *
     * 与第一段 clean() 的区别：
     * - 此时「我的应用」已在前台，鼠标 App 已变后台，am kill 命中率接近系统清理；
     * - 跳板自身已 finish，杀自己不会中断跳转；
     * - 只做 am kill，不 force-stop（后者会置 stopped=true，破坏开机自启），
     *   也不再 drop_caches（第一段已做）。
     *
     * 同步等最多 5s，确保 adb 命令发完再让调用方退出进程。
     */
    static void killMouseAndSelf(final Context ctx) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                AdbClient client = null;
                try {
                    client = new AdbClient(HOST, PORT, 1500);
                    client.handshake(new AdbKey(ctx), 2000);
                    shell(client, "am kill " + MOUSE_APP, 4000);
                    Log.e(TAG, "delayed clean: mouse App am-kill issued");
                    shell(client, "am kill " + SELF_PKG, 4000);
                    Log.e(TAG, "delayed clean: self am-kill issued");
                } catch (Throwable e) {
                    Log.e(TAG, "delayed clean failed: " + e);
                } finally {
                    if (client != null) client.close();
                }
            }
        }, "jump-clean2");
        t.setDaemon(true);
        t.start();
        try {
            t.join(5000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * v1.9.0 落地后广谱清理：在「我的应用」仍前台时才执行。
     * 杀掉所有 u0_a* 三方后台（含优酷等影视），再加鼠标 App + 自身，
     * 最后 drop_caches。只 am kill，不 force-stop，不改 stopped，不碰系统/桌面/输入法。
     */
    static void broadClean(final Context ctx) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                AdbClient client = null;
                try {
                    client = new AdbClient(HOST, PORT, 1500);
                    client.handshake(new AdbKey(ctx), 2000);

                    String ps = shell(client, "ps -A", 5000);
                    Set<String> targets = new LinkedHashSet<String>();
                    for (String ln : ps.split("\\n")) {
                        String[] p = ln.trim().split("\\s+");
                        if (p.length < 2 || !p[0].startsWith("u0_a")) continue;
                        String name = p[p.length - 1];
                        int colon = name.indexOf(':');
                        if (colon > 0) name = name.substring(0, colon);
                        if (!name.matches("^[A-Za-z0-9_.]+$")) continue;
                        if (isProtected(name)) continue;
                        targets.add(name);
                    }
                    // 这两个在 PROTECT 里，显式补上
                    targets.add(MOUSE_APP);
                    targets.add(SELF_PKG);

                    StringBuilder cmd = new StringBuilder();
                    int i = 0;
                    for (String pkg : targets) {
                        if (i++ > 0) cmd.append(" ; ");
                        cmd.append("am kill ").append(pkg);
                    }
                    shell(client, cmd.toString(), 12000);
                    shell(client, "sync ; echo 3 > /proc/sys/vm/drop_caches", 6000);
                    Log.e(TAG, "broad clean: u0_a targets=" + targets.size()
                            + " -> " + targets);
                } catch (Throwable e) {
                    Log.e(TAG, "broad clean failed: " + e);
                } finally {
                    if (client != null) client.close();
                }
            }
        }, "jump-clean3");
        t.setDaemon(true);
        t.start();
        try {
            t.join(9000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int doClean(Context ctx) {
        AdbClient client = null;
        try {
            client = new AdbClient(HOST, PORT, 1500);
            client.handshake(new AdbKey(ctx), 2000);
            Log.e(TAG, "adb handshake OK");

            String ps = shell(client, "ps -A", 4000);
            Set<String> targets = new LinkedHashSet<String>();
            for (String ln : ps.split("\\n")) {
                String[] p = ln.trim().split("\\s+");
                if (p.length < 2) continue;
                // 只处理第三方 uid（u0_a*），系统/root/shell 一律不碰
                if (!p[0].startsWith("u0_a")) continue;
                String name = p[p.length - 1];
                int colon = name.indexOf(':');
                if (colon > 0) name = name.substring(0, colon);
                if (!name.matches("^[A-Za-z0-9_.]+$")) continue;
                if (isProtected(name)) continue;
                if (isMedia(name)) targets.add(name);
            }

            // v1.10.0 B：无影视目标时跳过 force-stop / meminfo / drop_caches / 复验。
            // 首页长按跳「我的应用」通常没有影视后台，这几步原要 0.8~1.2s，纯属等待。
            long[] before = null;
            if (targets.isEmpty()) {
                Log.e(TAG, "no media targets: skip force-stop/drop_caches, only am kill mouse");
            } else {
                // 清理前内存三项
                before = mem(client);
                Log.e(TAG, "before: avail=" + before[0] + " cached=" + before[1]
                        + " cma=" + before[2] + " swap=" + before[3]
                        + ", media targets=" + targets.size());

                // 1) force-stop 影视后台（有则杀）；补一刀对付子进程重启惯性
                StringBuilder cmd = new StringBuilder();
                int i = 0;
                for (String pkg : targets) {
                    if (i++ > 0) cmd.append(" ; ");
                    cmd.append("am force-stop ").append(pkg);
                }
                shell(client, cmd.toString(), 5000);
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                // 补刀：再 force-stop 一次，清 :channel/:gpu 等重启惯性
                shell(client, cmd.toString(), 5000);
            }

            // 2) 清鼠标 App 进程（保 native daemon）——消除输入风暴噪音源。
            // 无条件执行：am kill 幂等（App 未运行时无声跳过）。
            shell(client, "am kill " + MOUSE_APP, 4000);
            Log.e(TAG, "mouse App am-kill issued (daemon preserved)");

            if (targets.isEmpty()) return 0;

            // 3) 仅在有影视目标时清页缓存：sync 先落盘，再 drop_caches
            shell(client, "sync ; echo 3 > /proc/sys/vm/drop_caches", 6000);

            // 4) 复验内存三项与进程
            long[] after = mem(client);
            String ps2 = shell(client, "ps -A", 4000);
            int gone = 0;
            for (String pkg : targets) if (!ps2.contains(pkg)) gone++;
            Log.e(TAG, "after : avail=" + after[0] + " cached=" + after[1]
                    + " cma=" + after[2] + " swap=" + after[3]);
            Log.e(TAG, "force-stop " + targets.size() + " -> gone " + gone
                    + ": " + targets + " | gain avail=" + (after[0] - before[0]) / 1024
                    + "MB cma=" + (after[2] - before[2]) / 1024 + "MB");
            return gone;
        } catch (Throwable e) {
            Log.e(TAG, "clean failed: " + e);
            return -1;
        } finally {
            if (client != null) client.close();
        }
    }

    /** 读取 [MemAvailable, Cached, CmaFree, SwapFree]，单位 kB */
    private static long[] mem(AdbClient c) {
        long[] r = new long[4];
        try {
            String out = shell(c, "cat /proc/meminfo", 4000);
            for (String ln : out.split("\\n")) {
                if (ln.startsWith("MemAvailable:")) r[0] = num(ln);
                else if (ln.startsWith("Cached:")) r[1] = num(ln);
                else if (ln.startsWith("CmaFree:")) r[2] = num(ln);
                else if (ln.startsWith("SwapFree:")) r[3] = num(ln);
            }
        } catch (Throwable ignored) { }
        return r;
    }

    private static long num(String line) {
        try {
            String[] p = line.trim().split("\\s+");
            return Long.parseLong(p[1]);
        } catch (Throwable e) { return 0L; }
    }

    private static String shell(AdbClient c, String cmd, int timeout) throws Exception {
        // 去掉首尾空白与末尾分号：AdbClient.shell 会自行追加 " ; echo MARKER"，
        // 若这里也留分号会形成 " ; ; echo" 触发 shell 语法错误（实测踩坑）。
        String clean = cmd.trim();
        while (clean.endsWith(";")) clean = clean.substring(0, clean.length() - 1).trim();
        return c.shell(clean + " ; echo " + MARKER, timeout);
    }

    private static boolean isProtected(String p) {
        if (PROTECT.contains(p)) return true;
        for (String s : PROTECT_PREFIX) if (p.startsWith(s)) return true;
        return false;
    }

    private static boolean isMedia(String p) {
        if (MEDIA.contains(p)) return true;
        String s = p.toLowerCase();
        for (String k : SAFE_KEYWORD) if (s.contains(k)) return true;
        return false;
    }
}
