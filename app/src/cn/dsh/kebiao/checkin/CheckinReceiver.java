package cn.dsh.kebiao.checkin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import java.util.Locale;

import cn.dsh.kebiao.MainActivity;

/**
 * 平安打卡广播接收器：
 * - 响应五班次错峰闹钟、25 秒短距重试链、22:35 终局复核、75 分钟低频 CAS 会话保活、可选 15 分钟心跳及开机自恢复
 * - 采用 goAsync() + 有界 PARTIAL_WAKE_LOCK（最长 28s 自动释放），彻底杜绝息屏网络 I/O 与 3 秒落库核验中途 CPU 二次休眠断流
 */
public class CheckinReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN = "cn.dsh.kebiao.CHECKIN_RUN";

    private static final String NEED_LOGIN_MSG =
            "平安打卡登录凭证已到期，请打开「绘课表 → 平安打卡」点击重新认证（认证后自动开启跨周续签）";

    @Override
    public void onReceive(final Context ctx, Intent it) {
        if (it == null || ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        final String action = String.valueOf(it.getAction());
        final boolean sysEvent = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action);
        final boolean recheck = it.getBooleanExtra("recheck", false);
        final boolean heartbeat = it.getBooleanExtra("heartbeat", false);
        final boolean keepalive = it.getBooleanExtra("keepalive", false);
        final boolean retry = it.getBooleanExtra("retry", false);

        if (keepalive) {
            CheckinScheduler.armKeepAlive(appCtx);
            runKeepAliveAsync(appCtx);
            return;
        }

        if (heartbeat) {
            if (!CheckinStore.heartbeat(appCtx)) {
                CheckinScheduler.cancelHeartbeat(appCtx);
                return;
            }
            CheckinStore.addLog(appCtx, "心跳（后台存活记账）");
            CheckinScheduler.armHeartbeat(appCtx);
            CheckinAuth.touchAndProactiveRenewAsync(appCtx);
            if (CheckinStore.auto(appCtx) && CheckinStore.isLoggedIn(appCtx) && CheckinScheduler.inWindowNow()) {
                if (System.currentTimeMillis() - CheckinStore.lastAttempt(appCtx) >= 90000L) {
                    runAsync(appCtx, false);
                } else {
                    CheckinStore.addLog(appCtx, "心跳：距上次尝试不足 90 秒，跳过顺带打卡");
                }
            }
            return;
        }

        CheckinScheduler.scheduleAll(appCtx);
        if (sysEvent) {
            CheckinStore.addLog(appCtx, "系统广播到达（" + shortAction(action) + "，已重挂闹钟）");
            if (CheckinStore.heartbeat(appCtx)) {
                CheckinScheduler.armHeartbeat(appCtx);
            }
            CheckinAuth.touchAndProactiveRenewAsync(appCtx);
            if (!CheckinScheduler.inWindowNow()) {
                return;
            }
        }

        String label = recheck ? "22:35 复核班次"
                : (retry ? "短距重试班次"
                : (it.hasExtra("slot") ? "定时班次 " + fmtSlot(it.getIntExtra("slot", 0)) : "自动唤醒"));
        CheckinStore.addLog(appCtx, label + " 触发");

        if (!CheckinStore.auto(appCtx)) {
            CheckinStore.addLog(appCtx, label + "：自动打卡开关已关闭，跳过");
            return;
        }
        if (!CheckinStore.isLoggedIn(appCtx)) {
            CheckinStore.addLog(appCtx, label + "：尚未登录，跳过");
            return;
        }
        if (recheck && !CheckinStore.recheck(appCtx)) {
            return;
        }
        runAsync(appCtx, recheck);
    }

    private static String shortAction(String a) {
        int idx = a.lastIndexOf('.');
        return idx >= 0 ? a.substring(idx + 1) : a;
    }

    private static String fmtSlot(int m) {
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private static PowerManager.WakeLock acquireWakeLock(Context ctx, long timeoutMs) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "huikebiao:checkin");
                wl.setReferenceCounted(false);
                wl.acquire(timeoutMs);
                return wl;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void releaseWakeLock(PowerManager.WakeLock wl) {
        if (wl != null) {
            try {
                if (wl.isHeld()) wl.release();
            } catch (Throwable ignored) {}
        }
    }

    private void runKeepAliveAsync(final Context appCtx) {
        final PowerManager.WakeLock wl = acquireWakeLock(appCtx, 20_000L);
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CheckinAuth.touchAndProactiveRenewSync(appCtx);
                    // 若恰好处于夜间打卡窗口且今日尚未确认成功，顺手补一次兜底打卡
                    if (CheckinStore.auto(appCtx)
                            && CheckinStore.isLoggedIn(appCtx)
                            && CheckinScheduler.inWindowNow()
                            && !CheckinStore.isLastOkToday(appCtx)
                            && System.currentTimeMillis() - CheckinStore.lastAttempt(appCtx) >= 120_000L) {
                        doCheckin(appCtx);
                    }
                } finally {
                    releaseWakeLock(wl);
                    try { pr.finish(); } catch (Throwable ignored) {}
                }
            }
        }).start();
    }

    private void runAsync(final Context appCtx, final boolean recheck) {
        final PowerManager.WakeLock wl = acquireWakeLock(appCtx, 28_000L);
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (recheck) {
                        doRecheck(appCtx);
                    } else {
                        doCheckin(appCtx);
                    }
                } finally {
                    releaseWakeLock(wl);
                    try { pr.finish(); } catch (Throwable ignored) {}
                }
            }
        }).start();
    }

    private void doCheckin(Context ctx) {
        CheckinStore.setLastAttempt(ctx, System.currentTimeMillis());
        CheckinStore.addLog(ctx, "自动打卡：开始执行…");
        CheckinCore.Res res;
        try {
            res = CheckinCore.runWithAutoRefresh(ctx, false, true, null);
        } catch (CheckinAuth.NeedLogin e) {
            String cleanReason = e.getMessage() != null && !e.getMessage().isEmpty()
                    ? e.getMessage() : NEED_LOGIN_MSG;
            CheckinStore.setLast(ctx, false, NEED_LOGIN_MSG, null, -1, "401", cleanReason);
            CheckinStore.addRecord(ctx, false, NEED_LOGIN_MSG, "401", cleanReason);
            CheckinStore.addLog(ctx, "自动打卡：登录凭证已到期（401），等待重新认证");
            CheckinNotify.done(ctx, NEED_LOGIN_MSG);
            MainActivity.notifyCheckinUpdatedFromBg();
            return;
        } catch (Exception e) {
            String em = CheckinAuth.scrubJwt(e.getMessage() != null ? e.getMessage() : e.toString());
            res = new CheckinCore.Res(false, "自动打卡异常：" + em, "NET_ERR", em);
        }

        // 若此前状态并非「今日已成功」，即使本次是查重发现已打过卡，也要刷新绿色状态覆盖早先的临时报错
        boolean wasAlreadyOkToday = CheckinStore.isLastOkToday(ctx);
        boolean notable = !res.ok || res.attempts > 0 || !wasAlreadyOkToday;
        if (notable) {
            CheckinStore.setLast(ctx, res.ok, res.msg, res.roomName, res.dist, res.errCode, res.errMsg);
            CheckinStore.addRecord(ctx, res.ok, res.msg, res.errCode, res.errMsg);
            CheckinNotify.done(ctx, res.msg);
        }
        CheckinStore.addLog(ctx, "自动打卡：" + res.msg);
        MainActivity.notifyCheckinUpdatedFromBg();

        if (!res.ok && CheckinScheduler.inWindowNow()) {
            int n = CheckinStore.incRetry(ctx);
            if (n <= 3) {
                CheckinStore.addLog(ctx, "自动打卡未完成，已预约 25 秒后第 " + n + "/3 次短距重试");
                CheckinScheduler.retrySoon(ctx, 25);
            }
        }
    }

    private void doRecheck(Context ctx) {
        String msg;
        boolean ok = false;
        String errCode = "";
        String errMsg = "";
        try {
            CheckinCore.Res qr = CheckinCore.queryStatusWithAutoRefresh(ctx, true);
            if (qr.ok && !qr.signTime.isEmpty()) {
                ok = true;
                msg = "【22:35 复核通过】今日已完成打卡（" + qr.signTime + "）";
            } else if ("NET_ERR".equals(qr.errCode)) {
                errCode = "NET_ERR";
                errMsg = qr.errMsg;
                msg = "【22:35 复核异常】" + qr.msg;
            } else {
                errCode = "UNSIGNED";
                errMsg = "22:35 窗口关闭后仍未查询到今日打卡落库记录";
                msg = "【22:35 复核警告】今日未查询到打卡记录（窗口已关闭）";
            }
        } catch (CheckinAuth.NeedLogin e) {
            errCode = "401";
            errMsg = e.getMessage() != null ? e.getMessage() : NEED_LOGIN_MSG;
            msg = "【22:35 复核】" + NEED_LOGIN_MSG;
        } catch (Exception e) {
            errCode = "NET_ERR";
            errMsg = CheckinAuth.scrubJwt(e.getMessage());
            msg = "【22:35 复核异常】查询失败：" + errMsg;
        }
        CheckinStore.setLast(ctx, ok, msg, null, -1, errCode, errMsg);
        CheckinStore.addRecord(ctx, ok, msg, errCode, errMsg);
        CheckinStore.addLog(ctx, msg);
        CheckinNotify.done(ctx, msg);
        MainActivity.notifyCheckinUpdatedFromBg();
    }
}
