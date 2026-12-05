package cn.dsh.kebiao.checkin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.Locale;

/**
 * 平安打卡广播接收器：
 * - 响应四班次闹钟、25 秒短距重试链、22:35 终局复核、可选 15 分钟后台心跳及开机/覆盖安装自恢复
 * - 采用 goAsync() + 独立工作线程避免主线程网络阻塞或 10s 超时回收
 */
public class CheckinReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN = "cn.dsh.kebiao.CHECKIN_RUN";

    private static final String NEED_LOGIN_MSG =
            "平安打卡登录已失效，请打开「绘课表 → 平安打卡」重新完成统一认证";

    @Override
    public void onReceive(final Context ctx, Intent it) {
        if (it == null) return;
        final String action = String.valueOf(it.getAction());
        final boolean sysEvent = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action);
        final boolean recheck = it.getBooleanExtra("recheck", false);
        final boolean heartbeat = it.getBooleanExtra("heartbeat", false);
        final boolean retry = it.getBooleanExtra("retry", false);

        if (heartbeat) {
            if (!CheckinStore.heartbeat(ctx)) {
                CheckinScheduler.cancelHeartbeat(ctx);
                return;
            }
            CheckinStore.addLog(ctx, "心跳（后台存活记账）");
            CheckinScheduler.armHeartbeat(ctx);
            if (CheckinStore.auto(ctx) && CheckinStore.isLoggedIn(ctx) && CheckinScheduler.inWindowNow()) {
                if (System.currentTimeMillis() - CheckinStore.lastAttempt(ctx) >= 90000L) {
                    runAsync(ctx, false);
                } else {
                    CheckinStore.addLog(ctx, "心跳：距上次尝试不足 90 秒，跳过顺带打卡");
                }
            }
            return;
        }

        CheckinScheduler.scheduleAll(ctx);
        if (sysEvent) {
            CheckinStore.addLog(ctx, "系统广播到达（" + shortAction(action) + "，已重挂闹钟）");
            if (CheckinStore.heartbeat(ctx)) {
                CheckinScheduler.armHeartbeat(ctx);
            }
            if (!CheckinScheduler.inWindowNow()) {
                return;
            }
        }

        String label = recheck ? "22:35 复核班次"
                : (retry ? "短距重试班次"
                : (it.hasExtra("slot") ? "定时班次 " + fmtSlot(it.getIntExtra("slot", 0)) : "自动唤醒"));
        CheckinStore.addLog(ctx, label + " 触发");

        if (!CheckinStore.auto(ctx)) {
            CheckinStore.addLog(ctx, label + "：自动打卡开关已关闭，跳过");
            return;
        }
        if (!CheckinStore.isLoggedIn(ctx)) {
            CheckinStore.addLog(ctx, label + "：尚未登录，跳过");
            return;
        }
        if (recheck && !CheckinStore.recheck(ctx)) {
            return;
        }
        runAsync(ctx, recheck);
    }

    private static String shortAction(String a) {
        int idx = a.lastIndexOf('.');
        return idx >= 0 ? a.substring(idx + 1) : a;
    }

    private static String fmtSlot(int m) {
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private void runAsync(final Context ctx, final boolean recheck) {
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (recheck) {
                        doRecheck(ctx);
                    } else {
                        doCheckin(ctx);
                    }
                } finally {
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
            String token = CheckinAuth.getValidToken(ctx);
            res = CheckinCore.runOnce(token, false, null);
        } catch (CheckinAuth.NeedLogin e) {
            CheckinStore.setLast(ctx, false, NEED_LOGIN_MSG, null, -1, "401", NEED_LOGIN_MSG);
            CheckinStore.addRecord(ctx, false, NEED_LOGIN_MSG, "401", NEED_LOGIN_MSG);
            CheckinStore.addLog(ctx, "自动打卡：登录态失效");
            CheckinNotify.done(ctx, NEED_LOGIN_MSG);
            return;
        } catch (Exception e) {
            String em = e.getMessage() != null ? e.getMessage() : e.toString();
            res = new CheckinCore.Res(false, "自动打卡异常：" + em, "NET_ERR", em);
        }

        // 若今日早已打过卡（attempts == 0 且 ok == true），保持静默不发通知不扰民
        boolean notable = !res.ok || res.attempts > 0;
        if (notable) {
            CheckinStore.setLast(ctx, res.ok, res.msg, res.roomName, res.dist, res.errCode, res.errMsg);
            CheckinStore.addRecord(ctx, res.ok, res.msg, res.errCode, res.errMsg);
            CheckinNotify.done(ctx, res.msg);
        }
        CheckinStore.addLog(ctx, "自动打卡：" + res.msg);

        if (!res.ok && CheckinScheduler.inWindowNow()) {
            int n = CheckinStore.incRetry(ctx);
            if (n <= 3) {
                CheckinStore.addLog(ctx, "自动打卡失败，已预约 25 秒后第 " + n + "/3 次短距重试");
                CheckinScheduler.retrySoon(ctx, 25);
            }
        }
    }

    private void doRecheck(Context ctx) {
        String msg;
        boolean ok = false;
        try {
            String token = CheckinAuth.getValidToken(ctx);
            String t = CheckinCore.alreadySigned(token, CheckinCore.today());
            if (t != null) {
                ok = true;
                msg = "【22:35 复核通过】今日已完成打卡（" + t + "）";
            } else {
                msg = "【22:35 复核警告】今日未查询到打卡记录（窗口已关闭）";
            }
        } catch (CheckinAuth.NeedLogin e) {
            msg = "【22:35 复核】" + NEED_LOGIN_MSG;
        } catch (Exception e) {
            msg = "【22:35 复核异常】查询失败：" + e.getMessage();
        }
        CheckinStore.setLast(ctx, ok, msg, null, -1);
        CheckinStore.addRecord(ctx, ok, msg);
        CheckinStore.addLog(ctx, msg);
        CheckinNotify.done(ctx, msg);
    }
}

