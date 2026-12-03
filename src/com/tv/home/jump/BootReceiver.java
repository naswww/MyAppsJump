/*
 * 我的应用跳板（JumpApp）
 * 许可证：GNU General Public License v3.0（GPL-3.0），与 TVMouse 相同。
 * 详见项目根目录 LICENSE。
 */
package com.tv.home.jump;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

/**
 * 开机广播接收器：收到早期广播后立刻排两次延时跳转。
 *
 * v1.3.0：
 * - LOCKED_BOOT_COMPLETED（Direct Boot 早期广播），实测 uptime ~30s 到达，
 *   比被固件延迟 ~80s 的 BOOT_COMPLETED 早得多（30s 是系统启动固有时间）。
 * - 首次跳转延迟 8s -> 3s，尽快落到“我的应用”。
 * - 砍掉第三次（80s），只留一次兜底（25s）；兜底前检测前台，
 *   目标页已在前台或用户已打开别的应用就跳过，避免重复跳/打扰。
 * - device-protected SharedPreferences 去重，防止多个 action 各排一次。
 */
public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "JumpBoot";

    /** 两次跳转：3s 主跳；25s 兜底（RetryReceiver 会检测前台决定是否真跳） */
    private static final long[] DELAYS = new long[] { 3000L, 25000L };

    private static final String PREFS = "jump_boot_v4";
    private static final String KEY_BOOT_ID = "boot_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        long now = SystemClock.elapsedRealtime();
        Log.e(TAG, "onReceive action=" + action + " uptime=" + now);

        boolean isBoot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || "android.intent.action.LOCKED_BOOT_COMPLETED".equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action);
        if (!isBoot) {
            Log.e(TAG, "ignore action=" + action);
            return;
        }

        Context ctx = context.getApplicationContext();

        // 去重：同一次开机内只排一次。用 /proc/sys/kernel/random/boot_id 识别开机，
        // 每次开机唯一且单调递增，彻底避免 uptime 判据在相邻两次开机时间接近时误判。
        String bootId = readBootId();
        Context dctx = ctx.createDeviceProtectedStorageContext();
        SharedPreferences sp = dctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String last = sp.getString(KEY_BOOT_ID, "");
        if (bootId != null && bootId.equals(last)) {
            Log.e(TAG, "already scheduled for boot_id=" + bootId + ", skip " + action);
            return;
        }
        sp.edit().putString(KEY_BOOT_ID, bootId == null ? "" : bootId).apply();
        Log.e(TAG, "new boot_id=" + bootId + " (last=" + last + "), schedule " + action);

        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            Log.e(TAG, "AlarmManager null");
            return;
        }

        for (int i = 0; i < DELAYS.length; i++) {
            Intent t = new Intent(ctx, RetryReceiver.class);
            t.putExtra(RetryReceiver.EXTRA_ATTEMPT, i + 1);
            PendingIntent pi = PendingIntent.getBroadcast(
                    ctx, 100 + i, t, PendingIntent.FLAG_UPDATE_CURRENT);
            am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + DELAYS[i], pi);
            Log.e(TAG, "scheduled attempt " + (i + 1) + " at +" + DELAYS[i] + "ms");
        }
    }

    /** 读取本次开机的 boot_id（每次开机唯一）；失败返回 null */
    private static String readBootId() {
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.FileReader(
                    "/proc/sys/kernel/random/boot_id"));
            String s = r.readLine();
            return s == null ? null : s.trim();
        } catch (Throwable e) {
            Log.e(TAG, "readBootId failed: " + e);
            return null;
        } finally {
            if (r != null) try { r.close(); } catch (Throwable ignored) { }
        }
    }
}
