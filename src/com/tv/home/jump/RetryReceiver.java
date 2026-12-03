/*
 * 我的应用跳板（JumpApp）
 * 许可证：GNU General Public License v3.0（GPL-3.0），与 TVMouse 相同。
 * 详见项目根目录 LICENSE。
 */
package com.tv.home.jump;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;

/**
 * 定时重试接收器：由 AlarmManager 触发，拉起聚好看“我的应用”页。
 *
 * v1.3.0 变更：
 * - attempt=1（3s，抢时间）：直接跳，不检测。
 * - attempt=2（25s，兜底）：检测前台进程。若还在聚好看内（首跳成功）或
 *   用户已打开别的应用（正在操作），都跳过，不重复跳、不打扰。
 *   只有被打回桌面/其他启动器时才执行兜底跳。
 * - 跳完主动退出进程回收内存。
 */
public class RetryReceiver extends BroadcastReceiver {

    private static final String TAG = "JumpBoot";
    public static final String EXTRA_ATTEMPT = "attempt";

    /** v1.8.0：落地后的二段清理，只清鼠标 App + 自身，不跳转 */
    public static final int ATTEMPT_CLEAN = 3;

    /** v1.10.0：落地后 300ms 的第一段清理（原 JumpActivity 同步清理） */
    public static final int ATTEMPT_CLEAN_FIRST = 4;

    /** 聚好看主进程：目标页和首页都在这个进程里 */
    private static final String VOD_PROC = "com.jamdeo.tv.vod";

    @Override
    public void onReceive(Context context, Intent intent) {
        int attempt = intent == null ? 0 : intent.getIntExtra(EXTRA_ATTEMPT, 0);
        Log.e(TAG, "retry fire, attempt=" + attempt);

        if (attempt == ATTEMPT_CLEAN_FIRST) {
            // v1.10.0 A：页面已落地，此时才做第一段清理。
            // clean() 内部等 adb，必须在工作线程跑；本 receiver 不立即退出进程，
            // 等 3.5s 的 broadClean 处理完再回收。
            final Context ctx = context.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    Log.e(TAG, "first clean (post-landing) start");
                    MediaCleaner.clean(ctx);
                    Log.e(TAG, "first clean (post-landing) done");
                }
            }, "jump-first-clean").start();
            return;
        }

        if (attempt == ATTEMPT_CLEAN) {
            // v1.10.0：落地后 3.5s 触发。仅当仍停在「我的应用」/桌面时才广谱清
            // 所有三方后台；若用户已打开优酷或其他 App，只清鼠标 App + 自身，
            // 避免把用户刚打开的应用杀掉。
            Context ctx = context.getApplicationContext();
            String fg = foregroundProcess(ctx);
            Log.e(TAG, "delayed clean foreground=" + fg);
            if (fg == null || VOD_PROC.equals(fg) || isHomeProcess(fg)) {
                MediaCleaner.broadClean(ctx);
            } else {
                MediaCleaner.killMouseAndSelf(ctx);
            }
            exitSoon();
            return;
        }

        if (attempt >= 2) {
            String fg = foregroundProcess(context);
            Log.e(TAG, "foreground=" + fg + ", attempt=" + attempt);
            if (fg == null) {
                // 检测不到前台：首跳大概率已成功（进程刚退出也可能导致读不到），
                // 保守跳过，避免误跳打扰用户
                Log.e(TAG, "skip: foreground unknown, attempt=" + attempt);
                exitSoon();
                return;
            }
            if (VOD_PROC.equals(fg)) {
                // 还在聚好看内 = 首跳已生效（目标页就在这个进程），别重复跳
                Log.e(TAG, "skip: still in 聚好看, attempt=" + attempt);
                exitSoon();
                return;
            }
            if (!isHomeProcess(fg)) {
                // 用户已打开别的应用 = 正在操作，不打扰
                Log.e(TAG, "skip: user in other app, attempt=" + attempt);
                exitSoon();
                return;
            }
            // 明确停在桌面/启动器：首跳被打回，执行兜底
            Log.e(TAG, "fallback jump: foreground=" + fg + ", attempt=" + attempt);
        }

        Intent t = new Intent();
        t.setClassName(JumpActivity.TARGET_PKG, JumpActivity.TARGET_CLS);
        t.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(t);
            Log.e(TAG, "retry startActivity ok, attempt=" + attempt);
        } catch (Exception e) {
            Log.e(TAG, "retry startActivity failed: " + e);
        }
        exitSoon();
    }

    /** 前台进程名：多种手段，取第一个能识别的结果 */
    private String foregroundProcess(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return null;

        // 手段1：getRunningTasks（部分 ROM 对第三方仍可用，能精确到 Activity）
        try {
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks != null && !tasks.isEmpty()
                    && tasks.get(0).topActivity != null) {
                String pkg = tasks.get(0).topActivity.getPackageName();
                Log.e(TAG, "fg via runningTasks=" + pkg);
                if (pkg != null && !pkg.isEmpty()) return pkg;
            }
        } catch (Throwable e) {
            Log.e(TAG, "runningTasks failed: " + e);
        }

        // 手段2：getRunningAppProcesses，放宽 importance <= FOREGROUND(100)
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null) {
                ActivityManager.RunningAppProcessInfo best = null;
                for (ActivityManager.RunningAppProcessInfo p : procs) {
                    if (p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                            && (best == null || p.importance < best.importance)) {
                        best = p;
                    }
                }
                if (best != null) {
                    Log.e(TAG, "fg via processes=" + best.processName + " imp=" + best.importance);
                    return best.processName;
                }
                // 诊断：打印前几个进程的 importance
                int n = 0;
                for (ActivityManager.RunningAppProcessInfo p : procs) {
                    if (n++ < 6) Log.e(TAG, "proc: " + p.processName + " imp=" + p.importance);
                }
            }
        } catch (Throwable e) {
            Log.e(TAG, "foregroundProcess failed: " + e);
        }
        return null;
    }

    /** 常见桌面/启动器进程：被打回这些进程才需要兜底跳 */
    private boolean isHomeProcess(String proc) {
        if (proc == null) return true;
        String p = proc.toLowerCase();
        return p.contains("launcher") || p.contains("home")
                || p.equals("com.android.systemui");
    }

    /** 让 onReceive 先返回、intent 派发完，再退出本进程 */
    private void exitSoon() {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                Log.e(TAG, "exit process to release memory");
                System.exit(0);
            }
        }, 500L);
    }
}
