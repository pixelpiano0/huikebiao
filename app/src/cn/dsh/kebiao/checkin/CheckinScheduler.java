package cn.dsh.kebiao.checkin;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.Calendar;

import cn.dsh.kebiao.MainActivity;

/**
 * 平安打卡后台调度器：
 * - 每日窗口 21:00–22:30 内四班次（21:05 / 21:35 / 22:05 / 22:25）幂等唤醒
 * - 22:35 窗口结束后可选终局复核（只查不交）
 * - 精确闹钟权限受限时自动升档 setAlarmClock 穿透 Doze 省电限制
 * - 可选 15 分钟后台心跳（退后台挂载、回前台取消）
 */
public final class CheckinScheduler {

    public static final int WINDOW_START_MIN = 21 * 60;
    public static final int WINDOW_END_MIN = 22 * 60 + 30;
    public static final int[] SLOTS = {21 * 60 + 5, 21 * 60 + 35, 22 * 60 + 5, 22 * 60 + 25};
    public static final int RECHECK_MIN = 22 * 60 + 35;

    private static final int RC_BASE = 3000;
    private static final int RETRY_RC = 4999;
    private static final int RECHECK_RC = 5000;
    private static final int HEARTBEAT_RC = 5001;
    private static final int SHOW_CLOCK_RC = 5002;
    public static final long HEARTBEAT_INTERVAL_MS = 15 * 60 * 1000L;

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

    public static void scheduleAll(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        if (!CheckinStore.auto(c) || !CheckinStore.isLoggedIn(c)) {
            cancelAll(c);
            CheckinStore.setNextSlot(c, 0L);
            return;
        }
        long next = Long.MAX_VALUE;
        for (int s : SLOTS) {
            long t = nextOccurrence(s);
            setExact(c, am, t, slotPi(c, s));
            if (t < next) next = t;
        }
        if (CheckinStore.recheck(c)) {
            long t = nextOccurrence(RECHECK_MIN);
            setExact(c, am, t, recheckPi(c));
            if (t < next) next = t;
        } else {
            am.cancel(recheckPi(c));
        }
        CheckinStore.setNextSlot(c, next == Long.MAX_VALUE ? 0L : next);
    }

    public static void cancelAll(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        for (int s : SLOTS) {
            am.cancel(slotPi(c, s));
        }
        am.cancel(retryPi(c));
        am.cancel(recheckPi(c));
        am.cancel(heartbeatPi(c));
    }

    public static void retrySoon(Context c, int seconds) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        setExact(c, am, System.currentTimeMillis() + seconds * 1000L, retryPi(c));
    }

    /** 仅当开启自动打卡、已登录且用户在平安打卡页开启「15分钟心跳」时挂载 */
    public static void armHeartbeat(Context c) {
        if (!CheckinStore.auto(c) || !CheckinStore.isLoggedIn(c) || !CheckinStore.heartbeat(c)) {
            cancelHeartbeat(c);
            return;
        }
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + HEARTBEAT_INTERVAL_MS, heartbeatPi(c));
        } catch (Throwable ignored) {}
    }

    public static void cancelHeartbeat(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try { am.cancel(heartbeatPi(c)); } catch (Throwable ignored) {}
    }

    public static boolean inWindowNow() {
        Calendar n = Calendar.getInstance();
        int m = n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE);
        return m >= WINDOW_START_MIN && m <= WINDOW_END_MIN;
    }

    private static long nextOccurrence(int slotMin) {
        Calendar c = Calendar.getInstance();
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

    /** 最强兜底档位：系统级闹钟（免 Doze 低电耗推迟与多数 OEM 对齐唤醒冻结） */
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

