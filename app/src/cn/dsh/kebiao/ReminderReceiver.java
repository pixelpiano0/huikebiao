package cn.dsh.kebiao;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.Locale;

/** 课前本地精准通知提醒：单次链式预约下一节课，零后台常驻耗电 */
public class ReminderReceiver extends BroadcastReceiver {

    public static final String ACTION_REMIND = "cn.dsh.kebiao.COURSE_REMIND";
    private static final String PREFS = "kebiao_widget";
    private static final String CHANNEL_ID = "course_reminder";
    private static final int REQ_ALARM = 2026;

    @Override
    public void onReceive(Context context, Intent intent) {
        Diag.init(context);
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (ACTION_REMIND.equals(action)) {
            String key = intent.getStringExtra("key");
            String title = intent.getStringExtra("title");
            String body = intent.getStringExtra("body");
            if (title != null && title.length() > 0) {
                SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String lastKey = sp.getString("last_reminded_key", "");
                if (key == null || !key.equals(lastKey)) {
                    if (key != null) sp.edit().putString("last_reminded_key", key).apply();
                    postNotification(context, title, body != null ? body : "", (key != null ? key.hashCode() : 1001) & 0x7FFFFFFF);
                    Diag.add("remind", "已发送课前提醒: " + title);
                }
            }
        }
        // 无论是提醒到点还是开机/改时间/覆盖安装，均自动预约下一节课
        scheduleNext(context);
    }

    public static void postTestNotification(Context c) {
        ensureChannel(c);
        postNotification(c,
                "即将上课：高等数学（测试通知）",
                "15 分钟后开始 · 14:00–15:40 · 德润楼 605（第 5–6 节）",
                8888);
    }

    private static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "上课与任务提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("在课程或自建任务开始前发出本地通知提醒");
            ch.enableVibration(true);
            nm.createNotificationChannel(ch);
        }
    }

    private static void postNotification(Context c, String title, String text, int id) {
        try {
            ensureChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent open = new Intent(c, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, CHANNEL_ID)
                    : new Notification.Builder(c);
            int iconId = c.getResources().getIdentifier("ic_launcher", "drawable", c.getPackageName());
            if (iconId == 0) iconId = android.R.drawable.ic_popup_reminder;

            b.setSmallIcon(iconId)
             .setContentTitle(title)
             .setContentText(text)
             .setContentIntent(pi)
             .setAutoCancel(true);
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
            }
            nm.notify(id, b.build());
        } catch (Throwable t) {
            Diag.addErr("remind", "postNotification", t);
        }
    }

    /** 扫描未来 14 天内最近一节需要提醒的课程并设定单次唤醒闹钟 */
    public static void scheduleNext(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;

            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = sp.getString("json", "");
            if (json == null || json.length() < 10) {
                cancelAlarm(c, am);
                return;
            }

            JSONObject root = new JSONObject(json);
            JSONObject prefs = root.optJSONObject("prefs");
            int leadMins = prefs != null ? prefs.optInt("reminderMins", 0) : 0;
            boolean remindCustom = prefs == null || prefs.optBoolean("reminderCustom", true);
            if (leadMins <= 0) {
                cancelAlarm(c, am);
                return;
            }

            JSONArray periods = root.optJSONArray("periods");
            JSONArray courses = root.optJSONArray("courses");
            JSONArray exams = root.optJSONArray("exams");
            boolean hasCourses = courses != null && courses.length() > 0;
            boolean hasExams = exams != null && exams.length() > 0;
            if (periods == null || (!hasCourses && !hasExams)) {
                cancelAlarm(c, am);
                return;
            }

            long now = System.currentTimeMillis();
            long bestTrigger = Long.MAX_VALUE;
            String bestKey = null, bestTitle = null, bestBody = null;

            for (int dayOff = 0; dayOff <= 14; dayOff++) {
                Calendar dayCal = Calendar.getInstance();
                dayCal.add(Calendar.DAY_OF_YEAR, dayOff);
                int dow = dayCal.get(Calendar.DAY_OF_WEEK);
                int isoDow = (dow == Calendar.SUNDAY) ? 7 : (dow - 1);
                String ds = String.format(Locale.US, "%04d-%02d-%02d",
                        dayCal.get(Calendar.YEAR), dayCal.get(Calendar.MONTH) + 1, dayCal.get(Calendar.DAY_OF_MONTH));

                for (int i = 0; courses != null && i < courses.length(); i++) {
                    JSONObject o = courses.optJSONObject(i);
                    if (o == null) continue;
                    if (o.optInt("day", 0) != isoDow) continue;
                    boolean isCustom = o.optBoolean("custom", false);
                    if (isCustom && !remindCustom) continue;

                    // 检查日期匹配
                    JSONArray dates = o.optJSONArray("dates");
                    if (dates != null && dates.length() > 0) {
                        boolean hit = false;
                        for (int k = 0; k < dates.length(); k++) {
                            if (ds.equals(dates.optString(k))) { hit = true; break; }
                        }
                        if (!hit) continue;
                    }

                    // 已完成的任务不再提醒
                    if (isCustom) {
                        JSONArray doneDates = o.optJSONArray("doneDates");
                        boolean done = false;
                        if (doneDates != null) {
                            for (int k = 0; k < doneDates.length(); k++) {
                                if (ds.equals(doneDates.optString(k))) { done = true; break; }
                            }
                        }
                        if (done) continue;
                    }

                    int startP = Math.max(1, o.optInt("start", 1));
                    int span = Math.max(1, o.optInt("span", 1));
                    String exactStart = o.optString("exactStart", "");
                    String exactEnd = o.optString("exactEnd", "");
                    String startHm = exactStart.length() >= 4 ? exactStart : periodTime(periods, startP, true);
                    String endHm = exactEnd.length() >= 4 ? exactEnd : periodTime(periods, startP + span - 1, false);
                    if (startHm.length() < 4) continue;

                    String[] spHm = startHm.split(":");
                    Calendar clsCal = (Calendar) dayCal.clone();
                    clsCal.set(Calendar.HOUR_OF_DAY, Integer.parseInt(spHm[0]));
                    clsCal.set(Calendar.MINUTE, Integer.parseInt(spHm[1]));
                    clsCal.set(Calendar.SECOND, 0);
                    clsCal.set(Calendar.MILLISECOND, 0);

                    long startMs = clsCal.getTimeInMillis();
                    long triggerMs = startMs - leadMins * 60_000L;
                    if (triggerMs <= now + 3000L) continue;

                    if (triggerMs < bestTrigger) {
                        bestTrigger = triggerMs;
                        String name = o.optString("name", "课程");
                        String room = o.optString("room", "");
                        boolean isExamTask = o.optString("examTaskId", "").length() > 0;
                        bestKey = o.optString("id", name) + "@" + ds + "@" + startHm;
                        bestTitle = (isExamTask ? "即将考试：" : (isCustom ? "任务提醒：" : "即将上课：")) + name;
                        String cleanRoom = room;
                        if (isExamTask && cleanRoom.startsWith(startHm)) {
                            int spIdx = cleanRoom.indexOf(' ');
                            cleanRoom = spIdx > 0 ? cleanRoom.substring(spIdx + 1).trim() : "";
                        }
                        bestBody = leadMins + " 分钟后" + (isExamTask ? "开考 · " : "开始 · ")
                                + startHm + (endHm.length() > 0 ? "–" + endHm : "")
                                + (cleanRoom.length() > 0 ? " · " + cleanRoom : "")
                                + "（第 " + startP + (span > 1 ? "–" + (startP + span - 1) : "") + " 节）";
                    }
                }

                java.util.HashSet<String> remindedExamIds = new java.util.HashSet<String>();
                if (courses != null) {
                    for (int ci = 0; ci < courses.length(); ci++) {
                        JSONObject co = courses.optJSONObject(ci);
                        if (co != null && co.optString("examTaskId", "").length() > 0) {
                            remindedExamIds.add(co.optString("examTaskId", ""));
                        }
                    }
                }

                for (int j = 0; exams != null && j < exams.length(); j++) {
                    JSONObject ex = exams.optJSONObject(j);
                    if (ex == null || !ds.equals(ex.optString("date", ""))) continue;
                    if (remindedExamIds.contains(ex.optString("id", ""))) continue;
                    String st = ex.optString("start", "");
                    if (st.length() < 4 || st.indexOf(':') <= 0) continue;
                    String[] spHm = st.split(":");
                    Calendar exCal = (Calendar) dayCal.clone();
                    exCal.set(Calendar.HOUR_OF_DAY, Integer.parseInt(spHm[0]));
                    exCal.set(Calendar.MINUTE, Integer.parseInt(spHm[1]));
                    exCal.set(Calendar.SECOND, 0);
                    exCal.set(Calendar.MILLISECOND, 0);
                    long triggerMs = exCal.getTimeInMillis() - leadMins * 60_000L;
                    if (triggerMs <= now + 3000L) continue;
                    if (triggerMs < bestTrigger) {
                        bestTrigger = triggerMs;
                        String name = ex.optString("name", "考试");
                        String et = ex.optString("end", "");
                        String camp = ex.optString("examCampus", "");
                        String rm = ex.optString("room", "");
                        String seat = ex.optString("seatNo", "");
                        String campFmt = camp.length() > 0
                                ? ((camp.endsWith("园") || camp.endsWith("区")) ? camp : (camp + "校区")) : "";
                        String loc = (campFmt.length() > 0 ? campFmt + " " : "") + rm;
                        bestKey = "exam:" + ex.optString("id", name) + "@" + ds + "@" + st;
                        bestTitle = "即将考试：" + name;
                        bestBody = leadMins + " 分钟后开考 · " + st + (et.length() > 0 ? "–" + et : "")
                                + (loc.trim().length() > 0 ? " · " + loc.trim() : "")
                                + (seat.length() > 0 ? "（座位 " + seat + "）" : "");
                    }
                }
                if (bestTrigger < Long.MAX_VALUE) break; // 当天已找到最早一节，无需往更远天找
            }

            if (bestKey == null) {
                cancelAlarm(c, am);
                return;
            }

            Intent it = new Intent(c, ReminderReceiver.class);
            it.setAction(ACTION_REMIND);
            it.putExtra("key", bestKey);
            it.putExtra("title", bestTitle);
            it.putExtra("body", bestBody);
            PendingIntent pi = PendingIntent.getBroadcast(c, REQ_ALARM, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            boolean scheduledExact = false;
            if (Build.VERSION.SDK_INT >= 31) {
                if (am.canScheduleExactAlarms()) {
                    try {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, bestTrigger, pi);
                        scheduledExact = true;
                    } catch (SecurityException ignored) {}
                }
            } else {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, bestTrigger, pi);
                    scheduledExact = true;
                } catch (Throwable ignored) {}
            }
            if (!scheduledExact) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, bestTrigger, pi);
            }
            Diag.add("remind", "已预约下一次提醒: " + bestKey + " in " + ((bestTrigger - now) / 60000L) + "m");
        } catch (Throwable t) {
            Diag.addErr("remind", "scheduleNext", t);
        }
    }

    private static void cancelAlarm(Context c, AlarmManager am) {
        Intent it = new Intent(c, ReminderReceiver.class);
        it.setAction(ACTION_REMIND);
        PendingIntent pi = PendingIntent.getBroadcast(c, REQ_ALARM, it,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            am.cancel(pi);
            pi.cancel();
        }
    }

    private static String periodTime(JSONArray periods, int n, boolean isStart) {
        for (int i = 0; i < periods.length(); i++) {
            JSONObject p = periods.optJSONObject(i);
            if (p != null && p.optInt("n") == n) {
                return p.optString(isStart ? "s" : "e", "");
            }
        }
        return "";
    }
}

