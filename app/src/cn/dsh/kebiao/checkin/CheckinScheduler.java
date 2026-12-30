package cn.dsh.kebiao.checkin;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.Calendar;
import java.util.TimeZone;

import cn.dsh.kebiao.MainActivity;

/**
 * 平安打卡与统一认证后台调度器：
 * - 每日窗口 21:00–22:30 内五班次（21:05 / 21:25 / 21:45 / 22:05 / 22:25）幂等错峰唤醒
 * - 22:35 窗口结束后可选终局复核（只查不交）
 * - 75 分钟低功耗统一认证会话保活 + 断网 10 分钟短距补试（最多连续补试 3 次），跨 7 天免密滚新票
 * - 可选 15 分钟后台诊断心跳（退后台挂载、回前台取消）
 */
public final class CheckinScheduler {

    public static final int WINDOW_START_MIN = 21 * 60;
    public static final int WINDOW_END_MIN = 22 * 60 + 30;
    public static final int[] SLOTS = {
            21 * 60 + 5,
            21 * 60 + 25,
            21 * 60 + 45,
            22 * 60 + 5,
            22 * 60 + 25
    };
    private static final int LEGACY_SLOT_2135 = 21 * 60 + 35;
    public static final int RECHECK_MIN = 22 * 60 + 35;

    private static final int RC_BASE = 3000;
    private static final int RETRY_RC = 4999;
    private static final int RECHECK_RC = 5000;
    private static final int HEARTBEAT_RC = 5001;
    private static final int SHOW_CLOCK_RC = 5002;
    private static final int KEEPALIVE_RC = 5003;

    public static final long HEARTBEAT_INTERVAL_MS = 15L * 60 * 1000L;
    public static final long KEEPALIVE_INTERVAL_MS = 75L * 60 * 1000L;
    public static final long KEEPALIVE_RETRY_INTERVAL_MS = 10L * 60 * 1000L;
    public static final int MAX_KEEPALIVE_RETRIES = 3;

    private static final TimeZone TZ_CN = TimeZone.getTimeZone("Asia/Shanghai");

    private CheckinScheduler() {}

    private static PendingIntent slotPi(Context c, int slot) {
        Intent i = new Intent(c, CheckinReceiver.class);
        i.setAction(CheckinReceiver.ACTION_RUN);
        i.putExtra("slot", slot);
        return PendingIntent.getBroadcast(c, RC_BASE + slot, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent retryPi(Context c) {
        Intent i = new Intent(c, CheckinReceiver.class);
        i.setAction(CheckinReceiver.ACTION_RUN);
        i.putExtra("retry", true);
        return PendingIntent.getBroadcast(c, RETRY_RC, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent recheckPi(Context c) {
        Intent i = new Intent(c, CheckinReceiver.class);
        i.setAction(CheckinReceiver.ACTION_RUN);
        i.putExtra("recheck", true);
        return PendingIntent.getBroadcast(c, RECHECK_RC, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent heartbeatPi(Context c) {
        Intent i = new Intent(c, CheckinReceiver.class);
        i.setAction(CheckinReceiver.ACTION_RUN);
        i.putExtra("heartbeat", true);
        return PendingIntent.getBroadcast(c, HEARTBEAT_RC, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent keepAlivePi(Context c) {
        Intent i = new Intent(c, CheckinReceiver.class);
        i.setAction(CheckinReceiver.ACTION_RUN);
        i.putExtra("keepalive", true);
        return PendingIntent.getBroadcast(c, KEEPALIVE_RC, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static void scheduleAll(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        am.cancel(slotPi(c, LEGACY_SLOT_2135));
        am.cancel(heartbeatPi(c));
        if (!CheckinStore.isLoggedIn(c)) {
            cancelAll(c);
            CheckinStore.setNextSlot(c, 0L);
            return;
        }

        if (CheckinStore.auto(c)) {
            long next = Long.MAX_VALUE;
            for (int s : SLOTS) {
                long baseTs = nextOccurrence(s);
                long jitterMs = (long) (Math.random() * 35_000.0);
                setExact(c, am, baseTs + jitterMs, slotPi(c, s));
                if (baseTs < next) next = baseTs;
            }
            CheckinStore.setNextSlot(c, next == Long.MAX_VALUE ? 0L : next);
        } else {
            for (int s : SLOTS) {
                am.cancel(slotPi(c, s));
            }
            am.cancel(retryPi(c));
            CheckinStore.setNextSlot(c, 0L);
        }

        if (CheckinStore.recheck(c)) {
            long t = nextOccurrence(RECHECK_MIN);
            setExact(c, am, t, recheckPi(c));
        } else {
            am.cancel(recheckPi(c));
        }

        if (CheckinStore.keepalive(c)) {
            armKeepAlive(c);
        } else {
            cancelKeepAlive(c);
        }
    }

    public static void cancelAll(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        for (int s : SLOTS) {
            am.cancel(slotPi(c, s));
        }
        am.cancel(slotPi(c, LEGACY_SLOT_2135));
        am.cancel(retryPi(c));
        am.cancel(recheckPi(c));
        am.cancel(heartbeatPi(c));
        am.cancel(keepAlivePi(c));
    }

    public static void retrySoon(Context c, int seconds) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        setExact(c, am, System.currentTimeMillis() + seconds * 1000L, retryPi(c));
    }

    /** 挂载默认 75 分钟周期的统一认证会话保活 */
    public static void armKeepAlive(Context c) {
        armKeepAliveIn(c, KEEPALIVE_INTERVAL_MS);
    }

    /** 按指定延迟挂载下一次会话保活（正常 75 分钟；遇断网失败时传 10 分钟短距补试） */
    public static void armKeepAliveIn(Context c, long delayMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        if (!CheckinStore.keepalive(c) || !CheckinStore.isLoggedIn(c) || !CheckinStore.hasKeepAliveSession(c)) {
            try { am.cancel(keepAlivePi(c)); } catch (Throwable ignored) {}
            return;
        }
        long wait = Math.max(60_000L, delayMs);
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + wait, keepAlivePi(c));
        } catch (Throwable ignored) {}
    }

    public static void cancelKeepAlive(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try { am.cancel(keepAlivePi(c)); } catch (Throwable ignored) {}
    }

    public static void cancelHeartbeat(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try { am.cancel(heartbeatPi(c)); } catch (Throwable ignored) {}
    }

    public static boolean inWindowNow() {
        Calendar n = Calendar.getInstance(TZ_CN);
        int m = n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE);
        return m >= WINDOW_START_MIN && m <= WINDOW_END_MIN;
    }

    private static long nextOccurrence(int slotMin) {
        Calendar c = Calendar.getInstance(TZ_CN);
        c.set(Calendar.HOUR_OF_DAY, slotMin / 60);
        c.set(Calendar.MINUTE, slotMin % 60);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) {
            c.add(Calendar.DAY_OF_YEAR, 1);
        }
        return c.getTimeInMillis();
    }

    private static void setExact(Context c, AlarmManager am, long at, PendingIntent pi) {
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                setAlarmClock(c, am, at, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (SecurityException e) {
            setAlarmClock(c, am, at, pi);
        } catch (Throwable t) {
            setAlarmClock(c, am, at, pi);
        }
    }

    private static void setAlarmClock(Context c, AlarmManager am, long at, PendingIntent pi) {
        try {
            Intent show = new Intent(c, MainActivity.class);
            show.putExtra("openTab", "checkin");
            PendingIntent showPi = PendingIntent.getActivity(c, SHOW_CLOCK_RC, show,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, showPi), pi);
        } catch (Throwable e) {
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (Throwable ignored) {}
        }
    }
}
