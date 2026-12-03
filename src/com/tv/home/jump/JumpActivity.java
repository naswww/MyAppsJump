/*
 * 我的应用跳板（JumpApp）
 * 许可证：GNU General Public License v3.0（GPL-3.0），与 TVMouse 相同。
 * 详见项目根目录 LICENSE。
 */
package com.tv.home.jump;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;

/**
 * 无界面跳板：启动后立即拉起聚好看“我的应用”页并结束自身。
 * 不驻留、不跑服务、不占内存。
 *
 * v1.5.0：跳转前先清理影视/音乐后台（App 内本地 adb force-stop），
 * 解决“切到我的应用后后台仍在播、再开优酷被旧实例顶掉”的问题。
 *
 * v1.10.0：Theme.NoDisplay 强制 finish() 在 onResume 前完成；清理不能再同步做，
 * 改由 AlarmManager 在页面落地后执行，避免 1.5~3.2s 同步清理拖慢跳转。
 * 清理异常一律静默，绝不影响跳转。
 */
public class JumpActivity extends Activity {

    public static final String TARGET_PKG = "com.jamdeo.tv.vod";
    public static final String TARGET_CLS = "com.ju.main.apppage.AppPageActivity";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // v1.10.0 A：先跳转，页面落地后再清理。
        // 旧版先同步 MediaCleaner.clean() 再 jump()，同步清理 1.5~3.2s 全部算在等待里。
        // NoDisplay 要求 onCreate 内 finish，故清理改由 AlarmManager 落地后触发。
        jump();

        // 落地后 300ms：第一段清理（影视 force-stop / 鼠标 am kill / 有目标才 drop_caches）
        scheduleFirstClean();

        // 落地后 3.5s：广谱清理 + 回收自身（原 2.5s，放宽给第一段清理留余量）
        scheduleDelayedClean();
        finish();
    }

    /** v1.10.0：落地后 300ms 触发第一段清理（页面已显示，不再阻塞跳转） */
    private void scheduleFirstClean() {
        try {
            Context ctx = getApplicationContext();
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(ctx, RetryReceiver.class);
            i.putExtra(RetryReceiver.EXTRA_ATTEMPT, RetryReceiver.ATTEMPT_CLEAN_FIRST);
            PendingIntent pi = PendingIntent.getBroadcast(
                    ctx, 201, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 300L, pi);
        } catch (Throwable ignored) {
            // 延后清失败不影响跳转主链路
        }
    }

    private void scheduleDelayedClean() {
        try {
            Context ctx = getApplicationContext();
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(ctx, RetryReceiver.class);
            i.putExtra(RetryReceiver.EXTRA_ATTEMPT, RetryReceiver.ATTEMPT_CLEAN);
            PendingIntent pi = PendingIntent.getBroadcast(
                    ctx, 200, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 3500L, pi);
        } catch (Throwable ignored) {
            // 延后清失败不影响跳转主链路
        }
    }

    private void jump() {
        Intent t = new Intent();
        t.setClassName(TARGET_PKG, TARGET_CLS);
        t.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(t);
        } catch (Exception e) {
            // 目标不存在/被禁时静默失败，不弹窗、不崩
        }
    }
}
