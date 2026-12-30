package cn.dsh.kebiao.checkin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import java.util.Locale;

import cn.dsh.kebiao.MainActivity;

/**
 * 平安打卡与统一认证保活广播接收器：
 * - 响应五班次错峰闹钟、25 秒短距重试链、22:35 终局复核
 * - 响应 75 分钟统一会话保活，遇断网/网关超时自动切换为 10 分钟短距补试（上限 3 次，恢复联网立即回归 75 分钟）
 * - 采用 goAsync() + 有界 PARTIAL_WAKE_LOCK（最长 28s 自动释放），杜绝息屏网络 I/O 中途休眠断流
 */
public class CheckinReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN = "cn.dsh.kebiao.CHECKIN_RUN";

    private static final String NEED_LOGIN_MSG =
            "平安打卡未完成：学校登录已过期，请打开绘课表在「设置」顶端重新登录";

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

        if (heartbeat) {
            CheckinScheduler.cancelHeartbeat(appCtx);
            return;
        }

        if (keepalive) {
            if (!CheckinStore.keepalive(appCtx)) {
                CheckinScheduler.cancelKeepAlive(appCtx);
                return;
            }
            runKeepAliveAsync(appCtx);
            return;
        }

        CheckinScheduler.scheduleAll(appCtx);
        if (sysEvent) {
            CheckinStore.addLog(appCtx, "系统广播到达（" + shortAction(action) + "，已重挂定时任务）");
            if (CheckinStore.keepalive(appCtx)) {
                CheckinAuth.touchAndProactiveRenewAsync(appCtx);
            }
            if (!CheckinScheduler.inWindowNow()) {
                return;
            }
        }

        String label = recheck ? "22:35 结果确认"
                : (retry ? "自动重试"
                : (it.hasExtra("slot") ? "定时打卡 " + fmtSlot(it.getIntExtra("slot", 0)) : "自动唤醒"));
        CheckinStore.addLog(appCtx, label + " 触发");

        if (!CheckinStore.isLoggedIn(appCtx)) {
            CheckinStore.addLog(appCtx, label + "：尚未登录，跳过");
            return;
        }
        if (recheck) {
            if (!CheckinStore.recheck(appCtx)) {
                CheckinStore.addLog(appCtx, label + "：22:35 结果通知开关已关闭，跳过");
                return;
            }
        } else {
            if (!CheckinStore.auto(appCtx)) {
                CheckinStore.addLog(appCtx, label + "：每晚自动打卡开关已关闭，跳过");
                return;
            }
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
        final PowerManager.WakeLock wl = acquireWakeLock(appCtx, 22_000L);
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                CheckinAuth.TouchResult tr = CheckinAuth.TouchResult.NET_FAIL;
                try {
                    tr = CheckinAuth.touchAndProactiveRenewSync(appCtx);
                    if (CheckinStore.auto(appCtx)
                            && CheckinStore.isLoggedIn(appCtx)
                            && CheckinScheduler.inWindowNow()
                            && !CheckinStore.isLastOkToday(appCtx)
                            && System.currentTimeMillis() - CheckinStore.lastAttempt(appCtx) >= 120_000L) {
                        doCheckin(appCtx);
                    }
                } finally {
                    try {
                        if (tr == CheckinAuth.TouchResult.OK || tr == CheckinAuth.TouchResult.SKIPPED_RECENT) {
                            if (CheckinStore.keepAliveRetryCount(appCtx) > 0 && tr == CheckinAuth.TouchResult.OK) {
                                CheckinStore.addLog(appCtx, "断网补试成功：统一认证会话已恢复 75 分钟保活周期");
                            }
                            CheckinStore.setKeepAliveRetryCount(appCtx, 0);
                            CheckinScheduler.armKeepAliveIn(appCtx, CheckinScheduler.KEEPALIVE_INTERVAL_MS);
                        } else if (tr == CheckinAuth.TouchResult.SESSION_DEAD) {
                            CheckinStore.setKeepAliveRetryCount(appCtx, 0);
                            CheckinScheduler.cancelKeepAlive(appCtx);
                        } else {
                            int r = CheckinStore.incKeepAliveRetryCount(appCtx);
                            if (r <= CheckinScheduler.MAX_KEEPALIVE_RETRIES) {
                                CheckinStore.addLog(appCtx, "会话保活遇断网/超时，已预约 10 分钟后第 "
                                        + r + "/" + CheckinScheduler.MAX_KEEPALIVE_RETRIES + " 次补试");
                                CheckinScheduler.armKeepAliveIn(appCtx, CheckinScheduler.KEEPALIVE_RETRY_INTERVAL_MS);
                            } else {
                                CheckinStore.setKeepAliveRetryCount(appCtx, 0);
                                CheckinScheduler.armKeepAliveIn(appCtx, CheckinScheduler.KEEPALIVE_INTERVAL_MS);
                            }
                        }
                    } catch (Throwable ignored) {}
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
            CheckinStore.addLog(ctx, "自动打卡：登录凭证已到期（401），等待重新登录");
            CheckinNotify.done(ctx, NEED_LOGIN_MSG);
            MainActivity.notifyCheckinUpdatedFromBg();
            return;
        } catch (Exception e) {
            CheckinCore.ErrInfo ei = CheckinCore.humanizeException(e);
            res = new CheckinCore.Res(false, ei.shortMsg, ei.code, ei.detailMsg);
        }

        boolean wasAlreadyOkToday = CheckinStore.isLastOkToday(ctx);
        boolean notable = !res.ok || res.attempts > 0 || !wasAlreadyOkToday;
        if (notable) {
            CheckinStore.setLast(ctx, res.ok, res.msg, null, res.dist, res.errCode, res.errMsg);
            CheckinStore.addRecord(ctx, res.ok, res.msg, res.errCode, res.errMsg);
            CheckinNotify.done(ctx, res.msg);
        }
        CheckinStore.addLog(ctx, "自动打卡：" + res.msg);
        MainActivity.notifyCheckinUpdatedFromBg();

        if (!res.ok && CheckinScheduler.inWindowNow()) {
            int n = CheckinStore.incRetry(ctx);
            if (n <= 3) {
                CheckinStore.addLog(ctx, "自动打卡暂未完成，25 秒后将进行第 " + n + "/3 次自动重试");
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
                msg = "今晚平安打卡已确认完成（打卡时间 " + qr.signTime + "）";
            } else if (qr.errCode != null && !qr.errCode.isEmpty()) {
                errCode = qr.errCode;
                errMsg = qr.errMsg;
                msg = "22:35 核对打卡结果时网络未连上，可打开绘课表点「刷新状态」确认今晚是否打上";
            } else {
                errCode = "UNSIGNED";
                errMsg = "今晚 22:30 打卡截止后，学校系统中仍未查到你的打卡记录";
                msg = "提醒：今晚 22:30 截止前未查到你的打卡记录，请留意明日按时打卡或联系辅导员说明";
            }
        } catch (CheckinAuth.NeedLogin e) {
            errCode = "401";
            errMsg = e.getMessage() != null ? e.getMessage() : NEED_LOGIN_MSG;
            msg = "学校登录状态已过期，无法核对今晚打卡结果，请打开绘课表重新登录";
        } catch (Exception e) {
            CheckinCore.ErrInfo ei = CheckinCore.humanizeException(e);
            errCode = ei.code;
            errMsg = ei.detailMsg;
            msg = "22:35 核对打卡结果时网络异常，可打开绘课表手动刷新确认";
        }
        CheckinStore.setLast(ctx, ok, msg, null, -1, errCode, errMsg);
        CheckinStore.addRecord(ctx, ok, msg, errCode, errMsg);
        CheckinStore.addLog(ctx, msg);
        CheckinNotify.done(ctx, msg);
        MainActivity.notifyCheckinUpdatedFromBg();
    }
}
