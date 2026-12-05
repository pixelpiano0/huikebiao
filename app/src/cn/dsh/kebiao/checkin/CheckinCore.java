package cn.dsh.kebiao.checkin;

/** 平安打卡核心协议与坐标生成（参考改编自 https://github.com/User168794/csuft-checkin ） */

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

/**
 * 平安打卡协议内核（优化增强版）：
 * 1. 动态基准点：优先以服务端下发的本人登记宿舍坐标（dormitoryRegisterVO.locationLat/Lng）为圆心做两级面积均匀随机，
 *    自动适配全校不同校区与宿舍楼；仅当接口未返回有效坐标时回退默认登记点。
 * 2. 半径自适应：默认 300m + 500m（最远 800m），若任务允许半径 locationAccuracy 较小则自动按比例收敛，避免越界。
 * 3. 三步幂等与落库二次核验：getOne 查重 → getTaskByIdForApp 拉详情 → stuSign 提交 → 3 秒后复查 getOne 确认落盘。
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

    static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    /** FlySource-sign = md5(path + "?sign=" + md5(毫秒时间戳 + token)) + "1." + base64(时间戳) */
    static String sign(String path, String token) throws Exception {
        long n = System.currentTimeMillis();
        String inner = md5(n + token);
        String outer = md5(path + "?sign=" + inner);
        return outer + "1." + Base64.encodeToString(String.valueOf(n).getBytes("UTF-8"), Base64.NO_WRAP);
    }

    static double distance(double lat1, double lng1, double lat2, double lng2) {
        double a = lat1 * Math.PI / 180.0;
        double i = lat2 * Math.PI / 180.0;
        double g = a - i;
        double o = lng1 * Math.PI / 180.0 - lng2 * Math.PI / 180.0;
        double l = 2.0 * Math.asin(Math.sqrt(Math.pow(Math.sin(g / 2.0), 2)
                + Math.cos(a) * Math.cos(i) * Math.pow(Math.sin(o / 2.0), 2)));
        l *= 6378.137;
        return Math.round(l * 1e4) / 10.0;
    }

    static JSONObject http(String method, String path, String query, JSONObject body,
                           String token) throws Exception {
        URL url = new URL(BASE + path + (query == null ? "" : "?" + query));
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", CheckinSecrets.UA);
        c.setRequestProperty("FlySource-Auth", token);
        c.setRequestProperty("Authorization", CheckinSecrets.BASIC);
        c.setRequestProperty("FlySource-sign", sign(path, token));
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] out = body.toString().getBytes("UTF-8");
            c.setFixedLengthStreamingMode(out.length);
            OutputStream os = c.getOutputStream();
            os.write(out);
            os.close();
        }
        int code = c.getResponseCode();
        if (code == 401 || code == 403) {
            c.disconnect();
            throw new CheckinAuth.NeedLogin("令牌已失效（HTTP " + code + "），请重新登录");
        }
        InputStream is = (code >= 400) ? c.getErrorStream() : c.getInputStream();
        String text = readAll(is);
        c.disconnect();
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.startsWith("<")) {
            throw new CheckinAuth.NeedLogin("登录态已失效：接口返回登录页，请重新认证");
        }
        return new JSONObject(trimmed);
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
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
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
                round6(lat + r * Math.cos(th) / M_PER_DEG_LAT),
                round6(lng + r * Math.sin(th) / mLng)
        };
    }

    private static double round6(double v) {
        return Math.round(v * 1e6) / 1e6;
    }

    static String alreadySigned(String token, String day) throws Exception {
        JSONObject j = http("GET", REC_PATH, "taskId=" + TASK_ID, null, token);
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

    /** 只查询今日打卡状态（不提交） */
    public static Res queryStatus(String token) {
        try {
            String t = alreadySigned(token, today());
            if (t != null) {
                Res r = new Res(true, "今日已打卡：" + t);
                r.signTime = t;
                return r;
            }
            return new Res(false, "今日尚未打卡");
        } catch (Exception e) {
            return new Res(false, "查询失败：" + e.getMessage());
        }
    }

    /**
     * 完整三步幂等打卡：查重 → 任务详情 → 提交 → 3 秒落库核验
     * @param fullRetry 前台手动执行传 true（最多 4 次重试）；后台闹钟传 false（单次尝试，失败交由闹钟短距重试链）
     */
    public static Res runOnce(String token, boolean fullRetry, StepListener listener) throws CheckinAuth.NeedLogin {
        try {
            String day = today();
            if (listener != null) listener.onStep("查重校验", "查询今日打卡记录…");
            String t0 = alreadySigned(token, day);
            if (t0 != null) {
                if (listener != null) listener.onStep("查重校验", "今日已打卡（" + t0 + "），幂等跳过");
                Res r = new Res(true, "今日已打卡：" + t0);
                r.signTime = t0;
                return r;
            }

            if (listener != null) listener.onStep("拉取任务", "读取宿舍登记点与允许半径…");
            JSONObject j1 = http("GET", TASK_PATH, "taskId=" + TASK_ID, null, token);
            JSONObject d1 = optObj(j1, "data");
            JSONObject dv = optObj(d1, "dormitoryRegisterVO");
            String roomId = dv.optString("roomId", "");
            double allow = d1.optDouble("locationAccuracy", 2000.0);
            if (roomId.isEmpty()) {
                return new Res(false, "打卡未成功", "NO_ROOM", "任务详情缺少本人宿舍登记信息（roomId 为空）");
            }

            double regLat = dv.optDouble("locationLat", 0.0);
            double regLng = dv.optDouble("locationLng", 0.0);
            double baseLat = (regLat > 1.0 && regLng > 1.0) ? regLat : FALLBACK_ORIGIN_LAT;
            double baseLng = (regLat > 1.0 && regLng > 1.0) ? regLng : FALLBACK_ORIGIN_LNG;
            String roomLabel = extractRoomLabel(dv);

            double[] rc = randCoord(baseLat, baseLng, allow);
            String latStr = String.valueOf(rc[0]);
            String lngStr = String.valueOf(rc[1]);
            double refLat = (regLat > 1.0) ? regLat : baseLat;
            double refLng = (regLng > 1.0) ? regLng : baseLng;
            double dist = distance(rc[0], rc[1], refLat, refLng);
            if (dist >= allow) {
                String rangeDetail = String.format(Locale.US,
                        "生成坐标超出打卡允许范围：%.1f 米 > %s 米", dist, trimNum(allow));
                return new Res(false, "打卡未成功", "OUT_OF_RANGE", rangeDetail);
            }

            String accStr = Double.toString(dist);
            String canonical = "{\"latitude\":\"" + latStr + "\",\"longitude\":\"" + lngStr
                    + "\",\"locationAccuracy\":\"" + accStr + "\",\"signDate\":\"" + day
                    + "\",\"taskId\":\"" + TASK_ID + "\",\"fileId\":\"\"}";
            String stuMd5 = md5(canonical);

            JSONObject body = new JSONObject();
            body.put("taskId", TASK_ID);
            Object st = d1.opt("scanType");
            body.put("scanType", (st == null || String.valueOf(st).isEmpty()) ? "1" : String.valueOf(st));
            body.put("roomId", roomId);
            body.put("isLateStuTakePhoto", d1.optInt("isLateStuTakePhoto", 0));
            body.put("signType", 0);
            body.put("scanCode", "");
            body.put("fileId", "");
            body.put("signLat", rc[0]);
            body.put("signLng", rc[1]);
            body.put("locationAccuracy", dist);
            body.put("stuTaskId", stuMd5);

            int maxTry = fullRetry ? 4 : 1;
            String lastCode = "";
            String lastErrMsg = "";
            int actualTries = 0;
            for (int attempt = 0; attempt < maxTry; attempt++) {
                actualTries = attempt + 1;
                if (listener != null) {
                    listener.onStep("提交打卡", "第 " + actualTries + "/" + maxTry + " 次提交请求…");
                }
                JSONObject jr = http("POST", SIGN_PATH, null, body, token);
                int code = jr.optInt("code", -1);
                boolean ok = jr.optBoolean("success", false) || code == 200;
                String srvMsg = jr.optString("msg", jr.optString("message", "")).trim();

                // 若服务端明确返回 4xx 业务拒绝（如 code=400 未到签到时间！），无需盲等 3s + 3轮15s 重试，立即快速返回弹窗
                if (!ok && code >= 400 && code < 500 && !srvMsg.isEmpty()) {
                    lastCode = String.valueOf(code);
                    lastErrMsg = srvMsg;
                    break;
                }

                if (listener != null) {
                    listener.onStep("落库核验", "等待 3 秒确认服务端打卡记录…");
                }
                sleep(3000);
                String ts = alreadySigned(token, day);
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
                    sleep(15000);
                }
            }
            String summary = "打卡未成功（code=" + lastCode + " " + lastErrMsg + "）";
            Res r = new Res(false, summary, lastCode, lastErrMsg);
            r.roomName = roomLabel;
            r.attempts = actualTries;
            return r;
        } catch (CheckinAuth.NeedLogin nl) {
            throw nl;
        } catch (Exception e) {
            String em = e.getMessage() != null ? e.getMessage() : e.toString();
            return new Res(false, "打卡异常：" + em, "NET_ERR", em);
        }
    }
}

