package cn.dsh.kebiao.checkin;

import android.app.AlarmManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import cn.dsh.kebiao.Diag;

/** 平安打卡本地持久化（独立于课表数据，支持导出为前端 JSON 状态快照） */
public final class CheckinStore {

    private static final String PREF = "kebiao_checkin";
    private static final int MAX_RECORDS = 30;
    private static final int MAX_LOGS = 150;
    private static final TimeZone TZ_CN = TimeZone.getTimeZone("Asia/Shanghai");

    private CheckinStore() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    // ---------- 认证、双令牌与 CAS TGC 根会话 ----------
    public static String accessToken(Context c) {
        return sp(c).getString("access_token", "");
    }

    public static String refreshToken(Context c) {
        return sp(c).getString("refresh_token", "");
    }

    public static long accessExp(Context c) {
        return sp(c).getLong("access_exp", 0L);
    }

    public static long refreshExp(Context c) {
        long v = sp(c).getLong("refresh_exp", 0L);
        if (v == 0L) {
            String rt = refreshToken(c);
            if (!rt.isEmpty()) {
                v = CheckinAuth.jwtExp(rt);
                if (v > 0L) sp(c).edit().putLong("refresh_exp", v).apply();
            }
        }
        return v;
    }

    public static String casTgc(Context c) {
        return sp(c).getString("cas_tgc", "");
    }

    public static void saveCasTgc(Context c, String tgc) {
        if (tgc == null || tgc.isEmpty()) return;
        sp(c).edit()
                .putString("cas_tgc", tgc)
                .putLong("tgc_saved_ts", System.currentTimeMillis())
                .apply();
    }

    public static void clearCasTgc(Context c) {
        sp(c).edit().remove("cas_tgc").remove("tgc_saved_ts").apply();
    }

    public static long lastTouch(Context c) {
        return sp(c).getLong("last_touch_ts", 0L);
    }

    public static void setLastTouch(Context c, long ts) {
        sp(c).edit().putLong("last_touch_ts", ts).apply();
    }

    public static void invalidateAccessToken(Context c) {
        sp(c).edit().remove("access_token").putLong("access_exp", 0L).apply();
    }

    public static void saveTokens(Context c, String access, String refresh, long expiresInSec,
                                  long actualAccessJwtExp, long actualRefreshJwtExp) {
        long nowSec = System.currentTimeMillis() / 1000L;
        long calcAccessExp = nowSec + Math.max(expiresInSec, 60L);
        if (actualAccessJwtExp > nowSec + 30L) {
            calcAccessExp = Math.min(calcAccessExp, actualAccessJwtExp);
        }
        SharedPreferences.Editor ed = sp(c).edit()
                .putString("access_token", access == null ? "" : access)
                .putString("refresh_token", refresh == null ? "" : refresh)
                .putLong("access_exp", calcAccessExp);
        if (actualRefreshJwtExp > 0L) {
            ed.putLong("refresh_exp", actualRefreshJwtExp);
        }
        ed.apply();
    }

    public static void clearTokens(Context c) {
        sp(c).edit()
                .remove("access_token")
                .remove("refresh_token")
                .remove("access_exp")
                .remove("refresh_exp")
                .remove("cas_tgc")
                .remove("tgc_saved_ts")
                .remove("last_touch_ts")
                .remove("account_label")
                .remove("auth_source")
                .apply();
    }

    public static boolean isLoggedIn(Context c) {
        return !refreshToken(c).isEmpty() || !casTgc(c).isEmpty();
    }

    public static String accountLabel(Context c) {
        return sp(c).getString("account_label", "");
    }

    public static String authSource(Context c) {
        return sp(c).getString("auth_source", "");
    }

    public static void setAccountInfo(Context c, String label, String source) {
        sp(c).edit()
                .putString("account_label", label == null ? "" : label)
                .putString("auth_source", source == null ? "" : source)
                .apply();
    }

    public static String phone(Context c) {
        return sp(c).getString("phone", "");
    }

    public static void setPhone(Context c, String p) {
        sp(c).edit().putString("phone", p == null ? "" : p).apply();
    }

    // ---------- 开关策略 ----------
    public static boolean auto(Context c) {
        return sp(c).getBoolean("auto", true);
    }

    public static void setAuto(Context c, boolean on) {
        sp(c).edit().putBoolean("auto", on).apply();
    }

    public static boolean recheck(Context c) {
        return sp(c).getBoolean("recheck", true);
    }

    public static void setRecheck(Context c, boolean on) {
        sp(c).edit().putBoolean("recheck", on).apply();
    }

    public static boolean heartbeat(Context c) {
        return sp(c).getBoolean("heartbeat_enabled", false);
    }

    public static void setHeartbeat(Context c, boolean on) {
        sp(c).edit().putBoolean("heartbeat_enabled", on).apply();
    }

    public static boolean exitWarn(Context c) {
        return sp(c).getBoolean("exit_warn_enabled", false);
    }

    public static void setExitWarn(Context c, boolean on) {
        sp(c).edit().putBoolean("exit_warn_enabled", on).apply();
    }

    // ---------- 状态与重试计数 ----------
    public static void setLast(Context c, boolean ok, String msg, String roomName, double dist) {
        setLast(c, ok, msg, roomName, dist, "", "");
    }

    public static void setLast(Context c, boolean ok, String msg, String roomName, double dist,
                               String errCode, String errMsg) {
        SharedPreferences.Editor ed = sp(c).edit()
                .putBoolean("last_ok", ok)
                .putString("last_msg", msg == null ? "" : msg)
                .putString("last_err_code", ok ? "" : (errCode == null ? "" : errCode))
                .putString("last_err_msg", ok ? "" : (errMsg == null ? "" : errMsg))
                .putLong("last_ts", System.currentTimeMillis());
        if (roomName != null && !roomName.isEmpty()) {
            ed.putString("room_name", roomName);
        }
        if (dist >= 0) {
            ed.putFloat("last_dist", (float) dist);
        }
        ed.apply();
    }

    public static boolean isLastOkToday(Context c) {
        SharedPreferences p = sp(c);
        if (!p.getBoolean("last_ok", false)) return false;
        long ts = p.getLong("last_ts", 0L);
        if (ts <= 0L) return false;
        return fmt(ts, "yyyy-MM-dd").equals(fmt(System.currentTimeMillis(), "yyyy-MM-dd"));
    }

    public static long lastAttempt(Context c) {
        return sp(c).getLong("last_attempt_ts", 0L);
    }

    public static void setLastAttempt(Context c, long ts) {
        sp(c).edit().putLong("last_attempt_ts", ts).apply();
    }

    public static long nextSlot(Context c) {
        return sp(c).getLong("next_slot_ts", 0L);
    }

    public static void setNextSlot(Context c, long ts) {
        sp(c).edit().putLong("next_slot_ts", ts).apply();
    }

    public static int incRetry(Context c) {
        String today = fmt(System.currentTimeMillis(), "yyyy-MM-dd");
        SharedPreferences p = sp(c);
        int n = today.equals(p.getString("retry_day", "")) ? p.getInt("retry_n", 0) + 1 : 1;
        p.edit().putString("retry_day", today).putInt("retry_n", n).apply();
        return n;
    }

    // ---------- 历史记录与诊断日志 ----------
    public static synchronized void addRecord(Context c, boolean ok, String msg) {
        addRecord(c, ok, msg, "", "");
    }

    public static synchronized void addRecord(Context c, boolean ok, String msg, String errCode, String errMsg) {
        try {
            JSONArray arr = getRecords(c);
            JSONObject item = new JSONObject();
            item.put("ts", System.currentTimeMillis());
            item.put("timeStr", fmt(System.currentTimeMillis(), "MM-dd HH:mm"));
            item.put("ok", ok);
            item.put("msg", msg == null ? "" : msg);
            if (!ok) {
                item.put("errCode", errCode == null ? "" : errCode);
                item.put("errMsg", errMsg == null ? "" : errMsg);
            }
            JSONArray out = new JSONArray();
            out.put(item);
            for (int i = 0; i < arr.length() && out.length() < MAX_RECORDS; i++) {
                out.put(arr.get(i));
            }
            sp(c).edit().putString("records", out.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static JSONArray getRecords(Context c) {
        try {
            return new JSONArray(sp(c).getString("records", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public static synchronized void addLog(Context c, String msg) {
        Diag.init(c);
        Diag.add("checkin", msg);
        try {
            JSONArray arr = getLogs(c);
            String line = fmt(System.currentTimeMillis(), "MM-dd HH:mm:ss") + "  " + msg;
            JSONArray out = new JSONArray();
            out.put(line);
            for (int i = 0; i < arr.length() && out.length() < MAX_LOGS; i++) {
                out.put(arr.get(i));
            }
            sp(c).edit().putString("logs", out.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static JSONArray getLogs(Context c) {
        try {
            return new JSONArray(sp(c).getString("logs", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public static void clearLogs(Context c) {
        sp(c).edit().putString("logs", "[]").apply();
    }

    public static String fmt(long ts, String pat) {
        if (ts <= 0) return "";
        SimpleDateFormat sdf = new SimpleDateFormat(pat, Locale.US);
        sdf.setTimeZone(TZ_CN);
        return sdf.format(new Date(ts));
    }

    public static boolean isBatteryWhitelisted(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
            }
        } catch (Throwable ignored) {}
        return true;
    }

    public static boolean canExactAlarm(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
                return am != null && am.canScheduleExactAlarms();
            }
        } catch (Throwable ignored) {}
        return true;
    }

    public static String toStateJson(Context c) {
        try {
            SharedPreferences p = sp(c);
            JSONObject o = new JSONObject();
            boolean logged = isLoggedIn(c);
            long nowSec = System.currentTimeMillis() / 1000L;
            long rExp = refreshExp(c);
            boolean hasTgc = !casTgc(c).isEmpty() || !CheckinAuth.extractWebViewCasTgc().isEmpty();
            boolean authExpired = logged && rExp > 0L && rExp <= nowSec && !hasTgc;
            o.put("loggedIn", logged);
            o.put("accountLabel", accountLabel(c));
            o.put("authSource", authSource(c));
            o.put("phone", phone(c));
            o.put("accessExp", accessExp(c));
            o.put("refreshExp", rExp);
            o.put("refreshExpStr", rExp > 0 ? fmt(rExp * 1000L, "MM-dd HH:mm") : "");
            o.put("tgcReady", hasTgc);
            o.put("authExpired", authExpired);
            o.put("auto", auto(c));
            o.put("recheck", recheck(c));
            o.put("heartbeat", heartbeat(c));
            o.put("exitWarn", exitWarn(c));
            o.put("batteryWhitelisted", isBatteryWhitelisted(c));
            o.put("exactAlarmAllowed", canExactAlarm(c));
            o.put("inWindow", CheckinScheduler.inWindowNow());
            long nextTs = nextSlot(c);
            o.put("nextSlotTs", nextTs);
            o.put("nextSlotStr", nextTs > 0 ? fmt(nextTs, "MM-dd HH:mm") : "未预约");
            o.put("lastOk", p.getBoolean("last_ok", false));
            o.put("lastMsg", p.getString("last_msg", ""));
            o.put("lastErrCode", p.getString("last_err_code", ""));
            o.put("lastErrMsg", p.getString("last_err_msg", ""));
            long lastTs = p.getLong("last_ts", 0L);
            o.put("lastTs", lastTs);
            o.put("lastTimeStr", lastTs > 0 ? fmt(lastTs, "MM-dd HH:mm:ss") : "");
            o.put("roomName", p.getString("room_name", ""));
            o.put("lastDist", Math.round(p.getFloat("last_dist", -1f) * 10.0) / 10.0);
            o.put("records", getRecords(c));
            o.put("logs", getLogs(c));
            return o.toString();
        } catch (Exception e) {
            return "{\"loggedIn\":false}";
        }
    }
}
