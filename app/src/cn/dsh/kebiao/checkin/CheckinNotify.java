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
    private static final String LEGACY_CH_STATE = "checkin_state";
    private static final int ID_RESULT = 7001;
    private static final int REQ_OPEN_CHECKIN = 7010;

    private CheckinNotify() {}

    public static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            try { nm.deleteNotificationChannel(LEGACY_CH_STATE); } catch (Throwable ignored) {}
            NotificationChannel ch = nm.getNotificationChannel(CH_RESULT);
            if (ch == null) {
                ch = new NotificationChannel(
                        CH_RESULT, "平安打卡结果通知", NotificationManager.IMPORTANCE_HIGH);
            }
            ch.setDescription("每晚自动打卡结果、22:35 打卡确认通知与登录过期提醒");
            nm.createNotificationChannel(ch);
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
}

