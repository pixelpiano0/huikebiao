package cn.dsh.kebiao.checkin;

/** 平安打卡核心协议与坐标生成（参考改编自 https://github.com/User168794/csuft-checkin ） */

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 平安打卡协议内核（全链路容错加固版）：
 * 1. 动态基准点与半径自适应：优先以服务端下发的本人登记宿舍坐标为圆心做两级面积均匀随机，自动收敛于允许半径内；
 * 2. 消除浮点数尾零序列化歧义：坐标第 6 位小数与距离第 1 位小数恒非零，避免 Android JSONObject 抹除 .0 引发 10% 概率的 stuTaskId MD5 失配；
 * 3. 401 自动换票单次自愈：业务请求若遇 401/403 或网关鉴权失效，自动触发 forceRefreshOrRenew（含跨 7 天 CAS TGC 续签）并立即无缝重发；
 * 4. 精准区分 Nginx 502/503/504 HTML 报错页与登录失效页，防止晚高峰网关抖动被误判为退出登录；
 * 5. 自动根据学校服务端 HTTP Date 响应头校准本机时钟偏差，固定东八区时区，杜绝手机时间快慢导致 FlySource-sign 验签失败。
 */
public final class CheckinCore {

    public static final String BASE = "https://simp.csuft.edu.cn";
    public static final String TASK_ID = "45f90f7a3a61ccd4e35611bb59ed7f25";
    public static final String REC_PATH = "/api/flySource-yxgl/dormSignRecord/getOne";
    public static final String TASK_PATH = "/api/flySource-yxgl/dormSignTask/getTaskByIdForApp";
    public static final String SIGN_PATH = "/api/flySource-yxgl/dormSignRecord/stuSign";

    public static final double FALLBACK_ORIGIN_LAT = 28.1310823200672;
    public static final double FALLBACK_ORIGIN_LNG = 112.994627660259;
    public static final double DEFAULT_R1_M = 300.0;
    public static final double DEFAULT_R2_M = 500.0;
    private static final double M_PER_DEG_LAT = 111320.0;
    private static final TimeZone TZ_CN = TimeZone.getTimeZone("Asia/Shanghai");

    /** 服务端时间与本机时间的毫秒偏移（|偏差| > 30s 时生效，保障 FlySource-sign 时间戳验签） */
    private static volatile long serverOffsetMs = 0L;

    public interface StepListener {
        void onStep(String action, String detail);
    }

    public static final class Res {
        public final boolean ok;
        public final String msg;
        public String signTime = "";
        public String roomName = "";
        public String errCode = "";
        public String errMsg = "";
        public double dist = -1;
        public int attempts = 0;

        public Res(boolean ok, String msg) {
            this.ok = ok;
            this.msg = msg;
        }

        public Res(boolean ok, String msg, String errCode, String errMsg) {
            this.ok = ok;
            this.msg = msg;
            this.errCode = errCode == null ? "" : errCode;
            this.errMsg = errMsg == null ? "" : errMsg;
        }
    }

    private CheckinCore() {}

    public static void calibrateServerClock(HttpURLConnection c) {
        if (c == null) return;
        try {
            long srv = c.getHeaderFieldDate("Date", 0L);
            if (srv > 1700000000000L) {
                long diff = srv - System.currentTimeMillis();
                if (Math.abs(diff) > 30_000L && Math.abs(diff) < 86_400_000L) {
                    serverOffsetMs = diff;
                } else if (Math.abs(diff) <= 30_000L) {
                    serverOffsetMs = 0L;
                }
            }
        } catch (Throwable ignored) {}
    }

    public static long calibratedNowMs() {
        return System.currentTimeMillis() + serverOffsetMs;
    }

    static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    /** FlySource-sign = md5(path + "?sign=" + md5(校准毫秒时间戳 + token)) + "1." + base64(时间戳) */
    static String sign(String path, String token) throws Exception {
        long n = calibratedNowMs();
        String inner = md5(n + token);
        String outer = md5(path + "?sign=" + inner);
        return outer + "1." + Base64.encodeToString(String.valueOf(n).getBytes("UTF-8"), Base64.NO_WRAP);
    }

    /**
     * 计算球面距离（米），保留 1 位小数且确保十分位非 0（如 185.0 → 185.1）：
     * 防止 Java Double.toString("185.0") 与 Android JSONObject.put(185.0 → 185) 序列化不一致导致 stuTaskId MD5 校验失败。
     */
    static double distance(double lat1, double lng1, double lat2, double lng2) {
        double a = lat1 * Math.PI / 180.0;
        double i = lat2 * Math.PI / 180.0;
        double g = a - i;
        double o = lng1 * Math.PI / 180.0 - lng2 * Math.PI / 180.0;
        double l = 2.0 * Math.asin(Math.sqrt(Math.pow(Math.sin(g / 2.0), 2)
                + Math.cos(a) * Math.cos(i) * Math.pow(Math.sin(o / 2.0), 2)));
        l *= 6378.137;
        long tenths = Math.round(l * 1e4);
        if (tenths % 10L == 0L) tenths += 1L;
        return tenths / 10.0;
    }

    static JSONObject http(String method, String path, String query, JSONObject body,
                           String token, boolean fastTimeout) throws Exception {
        URL url = new URL(BASE + path + (query == null ? "" : "?" + query));
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(fastTimeout ? 8000 : 12000);
        c.setReadTimeout(fastTimeout ? 12000 : 22000);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", CheckinSecrets.UA);
        c.setRequestProperty("FlySource-Auth", token);
        c.setRequestProperty("Authorization", CheckinSecrets.BASIC);
        c.setRequestProperty("FlySource-sign", sign(path, token));
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
            byte[] out = body.toString().getBytes("UTF-8");
            c.setFixedLengthStreamingMode(out.length);
            OutputStream os = c.getOutputStream();
            os.write(out);
            os.close();
        }
        int code = c.getResponseCode();
        calibrateServerClock(c);

        if (code == 401 || code == 403) {
            c.disconnect();
            throw new CheckinAuth.TokenRejectedException("业务令牌已过期（HTTP " + code + "）");
        }
        if (code == 301 || code == 302 || code == 303) {
            String loc = c.getHeaderField("Location");
            c.disconnect();
            if (loc != null && (loc.contains("cas.csuft.edu.cn") || loc.contains("login"))) {
                throw new CheckinAuth.TokenRejectedException("业务接口重定向至登录页");
            }
            throw new Exception("学工网关重定向异常（HTTP " + code + "）");
        }

        InputStream is = (code >= 400) ? c.getErrorStream() : c.getInputStream();
        String text = readAll(is);
        c.disconnect();
        String trimmed = text == null ? "" : text.trim();

        // 严格区分 502/503/504 网关 HTML 错误页与登录态失效，绝不把晚高峰服务器拥堵误判为退出登录
        if (code >= 500 && !trimmed.startsWith("{")) {
            throw new Exception("学工服务器高峰繁忙（HTTP " + code + "），稍后将自动重试");
        }
        if (trimmed.startsWith("<")) {
            String lower = trimmed.toLowerCase(Locale.US);
            if (code < 400 && (lower.contains("cas.csuft.edu.cn") || lower.contains("login"))) {
                throw new CheckinAuth.TokenRejectedException("接口返回统一认证登录页");
            }
            throw new Exception("学工网关返回非预期页面（HTTP " + code + "）");
        }
        if (!trimmed.startsWith("{")) {
            throw new Exception("学工接口响应异常（HTTP " + code + "）");
        }

        JSONObject j = new JSONObject(trimmed);
        if (j.optInt("code", -1) == 401) {
            throw new CheckinAuth.TokenRejectedException("业务令牌已失效（code=401）");
        }
        return j;
    }

    static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        is.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    static JSONObject optObj(JSONObject o, String key) {
        JSONObject v = (o == null) ? null : o.optJSONObject(key);
        return v == null ? new JSONObject() : v;
    }

    public static String today() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TZ_CN);
        return sdf.format(new Date(calibratedNowMs()));
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    private static String trimNum(double v) {
        if (v == Math.rint(v)) return String.valueOf((long) v);
        return String.valueOf(v);
    }

    /** 两级圆内面积均匀随机：r = R * sqrt(U), theta = 2 * pi * V */
    static double[] randCoord(double originLat, double originLng, double allowRadius) {
        double r1 = DEFAULT_R1_M;
        double r2 = DEFAULT_R2_M;
        if (allowRadius > 20 && (r1 + r2) > allowRadius * 0.65) {
            double scale = (allowRadius * 0.65) / (r1 + r2);
            r1 *= scale;
            r2 *= scale;
        }
        double[] p1 = randInDisk(originLat, originLng, r1);
        return randInDisk(p1[0], p1[1], r2);
    }

    private static double[] randInDisk(double lat, double lng, double radiusM) {
        double r = radiusM * Math.sqrt(Math.random());
        double th = 2.0 * Math.PI * Math.random();
        double mLng = M_PER_DEG_LAT * Math.cos(Math.toRadians(lat));
        return new double[]{
                round6NonZero(lat + r * Math.cos(th) / M_PER_DEG_LAT),
                round6NonZero(lng + r * Math.sin(th) / mLng)
        };
    }

    private static double round6NonZero(double v) {
        long micro = Math.round(v * 1_000_000.0);
        if (micro % 10L == 0L) micro += 1L;
        return micro / 1_000_000.0;
    }

    static String alreadySigned(String token, String day, boolean fastTimeout) throws Exception {
        JSONObject j = http("GET", REC_PATH, "taskId=" + TASK_ID, null, token, fastTimeout);
        JSONObject data = optObj(j, "data");
        String d = data.optString("signDate", "");
        String t = data.optString("signTime", "");
        return (day.equals(d) && !t.isEmpty()) ? t : null;
    }

    private static String extractRoomLabel(JSONObject dv) {
        if (dv == null) return "";
        String full = dv.optString("dormitoryFullName", "");
        if (!full.isEmpty()) return full;
        String bld = dv.optString("buildingName", dv.optString("buildName", ""));
        String rm = dv.optString("roomName", dv.optString("roomCode", ""));
        if (!bld.isEmpty() || !rm.isEmpty()) return (bld + " " + rm).trim();
        return "";
    }

    /** 带令牌自动刷新自愈的今日状态查询（不提交打卡） */
    public static Res queryStatusWithAutoRefresh(Context ctx, boolean backgroundFast) throws CheckinAuth.NeedLogin {
        try {
            String token = CheckinAuth.getValidToken(ctx, backgroundFast);
            String t;
            try {
                t = alreadySigned(token, today(), backgroundFast);
            } catch (CheckinAuth.TokenRejectedException tre) {
                token = CheckinAuth.forceRefreshOrRenew(ctx, backgroundFast);
                t = alreadySigned(token, today(), backgroundFast);
            }
            if (t != null) {
                Res r = new Res(true, "今日已打卡：" + t);
                r.signTime = t;
                return r;
            }
            return new Res(false, "今日尚未打卡");
        } catch (CheckinAuth.NeedLogin nl) {
            throw nl;
        } catch (CheckinAuth.TokenRejectedException tre2) {
            throw new CheckinAuth.NeedLogin("登录凭证已失效，请重新完成一次统一身份认证");
        } catch (Exception e) {
            String em = CheckinAuth.scrubJwt(e.getMessage() != null ? e.getMessage() : e.toString());
            return new Res(false, "查询失败：" + em, "NET_ERR", em);
        }
    }

    /** 带令牌自动刷新自愈的完整打卡入口（遇缓存 access_token 被服务端 401 拒绝时自动强刷/CAS换票并重试一次） */
    public static Res runWithAutoRefresh(Context ctx, boolean fullRetry, boolean backgroundFast,
                                         StepListener listener) throws CheckinAuth.NeedLogin {
        try {
            String token = CheckinAuth.getValidToken(ctx, backgroundFast);
            try {
                return runOnceInternal(token, fullRetry, backgroundFast, listener);
            } catch (CheckinAuth.TokenRejectedException tre) {
                CheckinStore.addLog(ctx, "业务接口提示令牌失效，正在自动刷新/续签并重试…");
                if (listener != null) {
                    listener.onStep("自动续期", "检测到旧令牌失效，正在自动换发新令牌…");
                }
                token = CheckinAuth.forceRefreshOrRenew(ctx, backgroundFast);
                try {
                    return runOnceInternal(token, fullRetry, backgroundFast, listener);
                } catch (CheckinAuth.TokenRejectedException tre2) {
                    throw new CheckinAuth.NeedLogin("登录凭证已失效，请重新完成一次统一身份认证");
                }
            }
        } catch (CheckinAuth.NeedLogin nl) {
            throw nl;
        } catch (Exception e) {
            String em = CheckinAuth.scrubJwt(e.getMessage() != null ? e.getMessage() : e.toString());
            return new Res(false, "打卡异常：" + em, "NET_ERR", em);
        }
    }

    private static Res runOnceInternal(String token, boolean fullRetry, boolean fastTimeout,
                                       StepListener listener) throws Exception {
        String day = today();
        if (listener != null) listener.onStep("查重校验", "查询今日打卡记录…");
        String t0 = alreadySigned(token, day, fastTimeout);
        if (t0 != null) {
            if (listener != null) listener.onStep("查重校验", "今日已打卡（" + t0 + "），幂等跳过");
            Res r = new Res(true, "今日已打卡：" + t0);
            r.signTime = t0;
            return r;
        }

        if (listener != null) listener.onStep("拉取任务", "读取宿舍登记点与允许半径…");
        JSONObject j1 = http("GET", TASK_PATH, "taskId=" + TASK_ID, null, token, fastTimeout);
        int taskCode = j1.optInt("code", 200);
        if (taskCode >= 500) {
            String tm = j1.optString("msg", j1.optString("message", "学工任务接口繁忙"));
            throw new Exception(tm + "（code=" + taskCode + "）");
        }
        JSONObject d1 = optObj(j1, "data");
        JSONObject dv = optObj(d1, "dormitoryRegisterVO");
        String roomId = dv.optString("roomId", "");
        double allow = d1.optDouble("locationAccuracy", 2000.0);
        if (roomId.isEmpty()) {
            String srvHint = j1.optString("msg", j1.optString("message", "")).trim();
            if (!srvHint.isEmpty() && !j1.optBoolean("success", true)) {
                return new Res(false, "打卡未成功（code=" + taskCode + " " + srvHint + "）",
                        String.valueOf(taskCode), srvHint);
            }
            return new Res(false, "打卡未成功", "NO_ROOM", "任务详情缺少本人宿舍登记信息（roomId 为空）");
        }

        double regLat = dv.optDouble("locationLat", 0.0);
        double regLng = dv.optDouble("locationLng", 0.0);
        double baseLat = (regLat > 1.0 && regLng > 1.0) ? regLat : FALLBACK_ORIGIN_LAT;
        double baseLng = (regLat > 1.0 && regLng > 1.0) ? regLng : FALLBACK_ORIGIN_LNG;
        double refLat = (regLat > 1.0) ? regLat : baseLat;
        double refLng = (regLng > 1.0) ? regLng : baseLng;
        String roomLabel = extractRoomLabel(dv);
        Object st = d1.opt("scanType");
        String scanTypeStr = (st == null || String.valueOf(st).isEmpty()) ? "1" : String.valueOf(st);
        int latePhoto = d1.optInt("isLateStuTakePhoto", 0);

        int maxTry = fullRetry ? 4 : 1;
        String lastCode = "";
        String lastErrMsg = "";
        int actualTries = 0;

        for (int attempt = 0; attempt < maxTry; attempt++) {
            actualTries = attempt + 1;
            day = today();

            // 每次尝试独立现算随机坐标与防篡改 MD5，确保绝对无重放与无尾零歧义
            double[] rc = randCoord(baseLat, baseLng, allow);
            double dist = distance(rc[0], rc[1], refLat, refLng);
            if (dist >= allow) {
                String rangeDetail = String.format(Locale.US,
                        "生成坐标超出打卡允许范围：%.1f 米 > %s 米", dist, trimNum(allow));
                return new Res(false, "打卡未成功", "OUT_OF_RANGE", rangeDetail);
            }

            String latStr = Double.toString(rc[0]);
            String lngStr = Double.toString(rc[1]);
            String accStr = Double.toString(dist);
            String canonical = "{\"latitude\":\"" + latStr + "\",\"longitude\":\"" + lngStr
                    + "\",\"locationAccuracy\":\"" + accStr + "\",\"signDate\":\"" + day
                    + "\",\"taskId\":\"" + TASK_ID + "\",\"fileId\":\"\"}";
            String stuMd5 = md5(canonical);

            JSONObject body = new JSONObject();
            body.put("taskId", TASK_ID);
            body.put("scanType", scanTypeStr);
            body.put("roomId", roomId);
            body.put("isLateStuTakePhoto", latePhoto);
            body.put("signType", 0);
            body.put("scanCode", "");
            body.put("fileId", "");
            body.put("signLat", rc[0]);
            body.put("signLng", rc[1]);
            body.put("locationAccuracy", dist);
            body.put("stuTaskId", stuMd5);

            if (listener != null) {
                listener.onStep("提交打卡", "第 " + actualTries + "/" + maxTry + " 次提交请求…");
            }
            JSONObject jr = http("POST", SIGN_PATH, null, body, token, fastTimeout);
            int code = jr.optInt("code", -1);
            boolean ok = jr.optBoolean("success", false) || code == 200;
            String srvMsg = CheckinAuth.scrubJwt(jr.optString("msg", jr.optString("message", "")).trim());

            // 服务端明确返回 4xx 业务拒绝（如 code=400 未到签到时间！），立即返回弹窗，不盲等重试
            if (!ok && code >= 400 && code < 500 && !srvMsg.isEmpty()) {
                lastCode = String.valueOf(code);
                lastErrMsg = srvMsg;
                break;
            }

            if (listener != null) {
                listener.onStep("落库核验", "等待 3 秒确认服务端打卡记录…");
            }
            sleep(3000);
            String ts = alreadySigned(token, day, fastTimeout);
            if (ts != null) {
                Res r = new Res(true, "打卡成功：" + ts);
                r.signTime = ts;
                r.roomName = roomLabel;
                r.dist = dist;
                r.attempts = actualTries;
                return r;
            }
            if (ok) {
                lastCode = "200";
                lastErrMsg = "服务端返回 200，但复查未查到今日落库记录";
            } else {
                lastCode = code >= 0 ? String.valueOf(code) : "UNKNOWN";
                lastErrMsg = srvMsg.isEmpty() ? "服务端未返回具体原因" : srvMsg;
            }
            if (attempt + 1 < maxTry) {
                sleep(10000);
            }
        }
        String summary = "打卡未成功（code=" + lastCode + " " + lastErrMsg + "）";
        Res r = new Res(false, summary, lastCode, lastErrMsg);
        r.roomName = roomLabel;
        r.attempts = actualTries;
        return r;
    }
}
