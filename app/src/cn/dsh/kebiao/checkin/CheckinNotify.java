package cn.dsh.kebiao.checkin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import cn.dsh.kebiao.MainActivity;

/** 平安打卡专用通知通道（点击通知直达 App 内「平安打卡」底栏页） */
public final class CheckinNotify {

    private static final String CH_RESULT = "checkin_result";
    private static final String CH_STATE = "checkin_state";
    private static final int ID_RESULT = 7001;
    private static final int ID_CLOSED = 7002;
    private static final int REQ_OPEN_CHECKIN = 7010;

    private CheckinNotify() {}

    public static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (nm.getNotificationChannel(CH_RESULT) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CH_RESULT, "平安打卡结果", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("每晚自动打卡结果、登录失效提醒与 22:35 终局复核通知");
                nm.createNotificationChannel(ch);
            }
            if (nm.getNotificationChannel(CH_STATE) == null) {
                NotificationChannel st = new NotificationChannel(
                        CH_STATE, "平安打卡后台状态", NotificationManager.IMPORTANCE_DEFAULT);
                st.setDescription("退出界面或划掉后台卡片时的防清理提醒");
                nm.createNotificationChannel(st);
            }
        }
    }

    private static PendingIntent openCheckinTabPi(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.putExtra("openTab", "checkin");
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, REQ_OPEN_CHECKIN, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static int smallIcon(Context c) {
        int id = c.getResources().getIdentifier("ic_launcher", "drawable", c.getPackageName());
        return id != 0 ? id : android.R.drawable.checkbox_on_background;
    }

    public static void done(Context c, String msg) {
        try {
            ensureChannels(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(c, CH_RESULT)
                    : new Notification.Builder(c);
            b.setSmallIcon(smallIcon(c))
                    .setContentTitle("绘课表 · 平安打卡")
                    .setContentText(msg)
                    .setStyle(new Notification.BigTextStyle().bigText(msg))
                    .setContentIntent(openCheckinTabPi(c))
                    .setAutoCancel(true);
            nm.notify(ID_RESULT, b.build());
        } catch (Throwable ignored) {}
    }

    public static void closed(Context c) {
        try {
            if (!CheckinStore.auto(c) || !CheckinStore.isLoggedIn(c) || !CheckinStore.exitWarn(c)) {
                return;
            }
            ensureChannels(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String msg = CheckinStore.fmt(System.currentTimeMillis(), "HH:mm")
                    + " 已退出绘课表界面。若手机未开启自启动权限，划掉卡片可能导致夜间打卡闹钟被系统拦截，建议重新打开并锁定任务卡片。";
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(c, CH_STATE)
                    : new Notification.Builder(c);
            b.setSmallIcon(smallIcon(c))
                    .setContentTitle("平安打卡后台提醒")
                    .setContentText(msg)
                    .setStyle(new Notification.BigTextStyle().bigText(msg))
                    .setContentIntent(openCheckinTabPi(c))
                    .setAutoCancel(true);
            nm.notify(ID_CLOSED, b.build());
        } catch (Throwable ignored) {}
    }
}

