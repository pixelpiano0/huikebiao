package cn.dsh.kebiao.checkin;

import android.content.Context;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 统一身份认证（CAS SSO）与平安打卡双向登录桥接：
 * 1. 【正向共享】在 WebView（获取课表/统一认证页）完成一次 CAS 登录后，自动提取 CookieManager 中的 TGC 根票据，
 *    静默走 CAS 换票（含 19 轮退避防抖自愈）换发平安打卡 access_token + refresh_token。
 * 2. 【反向共享】若使用页内手机号+短信验证码直连登录，成功后将 CAS TGC 反向写入系统 WebView CookieManager，
 *    使课表门户静默刷新 / 导入同样免密生效。
 * 3. 【无感续期】每次打卡前提前 300 秒通过 refresh_token 滑动换发新双令牌。
 */
public final class CheckinAuth {

    public static final String CAS = "https://cas.csuft.edu.cn";
    public static final String SERVICE = CheckinCore.BASE + "/api/flySource-cas/casLogin";
    public static final String PORTAL_CAS_ENTRY =
            "https://cas.csuft.edu.cn/cas/login?service="
            + "https%3A%2F%2Fportal.csuft.edu.cn%2F%3Fpath%3D"
            + "https%253A%252F%252Fportal.csuft.edu.cn%252Fmain.html%2523%252FScheduleCenter";

    private static final String FP_VISITOR_ID = "b15ed00ae1fe7a9ed6f67e4744ae4fef";

    public static final class NeedLogin extends Exception {
        public NeedLogin(String msg) { super(msg); }
    }

    static final class Session {
        static String execution = "";
        static String cookies = "";
    }

    private CheckinAuth() {}

    // ---------- 滑动续期 ----------
    public static String getValidToken(Context c) throws Exception {
        String at = CheckinStore.accessToken(c);
        long exp = CheckinStore.accessExp(c);
        if (!at.isEmpty() && exp - System.currentTimeMillis() / 1000L > 300L) {
            return at;
        }
        String rt = CheckinStore.refreshToken(c);
        if (rt.isEmpty()) {
            throw new NeedLogin("尚未绑定登录，请先完成统一身份认证");
        }
        return refresh(c, rt);
    }

    public static String refresh(Context c, String rt) throws Exception {
        String q = "tenantId=000000&refresh_token=" + URLEncoder.encode(rt, "UTF-8")
                + "&grant_type=refresh_token&scope=all";
        JSONObject j = postJson(CheckinCore.BASE + "/api/flySource-auth/oauth/token?" + q, null, null);
        String at = j.optString("access_token", "");
        if (at.isEmpty()) {
            throw new NeedLogin("登录凭证已过期，请重新登录");
        }
        String rt2 = j.optString("refresh_token", rt);
        CheckinStore.saveTokens(c, at, rt2, j.optLong("expires_in", 3599L));
        return at;
    }

    // ---------- 通道一：从 WebView 统一身份认证（CAS TGC）无感换发平安打卡令牌 ----------
    public static String extractWebViewCasTgc() {
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm == null) return "";
            String c1 = cm.getCookie(CAS + "/cas/login");
            String tgc = cookieValue(c1, "TGC");
            if (!tgc.isEmpty()) return tgc;
            String c2 = cm.getCookie(CAS + "/cas/");
            tgc = cookieValue(c2, "TGC");
            if (!tgc.isEmpty()) return tgc;
            String c3 = cm.getCookie(CAS + "/");
            return cookieValue(c3, "TGC");
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 将 CAS TGC 反向写入 WebView CookieManager，供门户课表同步免密单点登录 */
    public static void syncTgcToWebView(String tgcSess) {
        if (tgcSess == null || tgcSess.isEmpty()) return;
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm == null) return;
            cm.setAcceptCookie(true);
            cm.setCookie(CAS + "/cas", "TGC=" + tgcSess + "; Path=/cas; Secure; HttpOnly");
            cm.flush();
        } catch (Throwable ignored) {}
    }

    /** 用已有的 CAS TGC 根会话直接换取平安打卡 OAuth2 双令牌 */
    public static void loginWithCasTgc(Context c, String tgcSess, String labelHint) throws Exception {
        if (tgcSess == null || tgcSess.isEmpty()) {
            throw new Exception("未检测到统一认证会话票据（TGC）");
        }
        String tgc = fetchTgc("", tgcSess);
        exchangeOAuthToken(c, tgc);
        String lbl = (labelHint != null && !labelHint.isEmpty()) ? labelHint : "统一身份认证已互通";
        CheckinStore.setAccountInfo(c, lbl, "cas_sso");
        CheckinStore.addLog(c, "统一认证打通成功（课表与平安打卡已共享登录态）");
        CheckinScheduler.scheduleAll(c);
    }

    // ---------- 通道二：页内手机号 + 短信验证码直连（同时反向写入 WebView TGC） ----------
    private static String loginPageUrl() throws Exception {
        return CAS + "/cas/login?service=" + URLEncoder.encode(SERVICE, "UTF-8");
    }

    public static void loginSendSms(String phone) throws Exception {
        HttpReply page = get(loginPageUrl(), null);
        Matcher m = Pattern.compile("name=\"execution\" value=\"([^\"]+)\"").matcher(page.body);
        if (!m.find()) {
            throw new Exception("CAS 登录页解析失败（未找到 execution）");
        }
        Session.execution = m.group(1);
        String cookies = page.cookies;
        HttpReply qr = get(CAS + "/cas/qr/qrcode?r=" + System.currentTimeMillis(), cookies);
        cookies = mergeCookies(cookies, qr.cookies);

        HttpReply pr = postForm(CAS + "/cas/passwordlessTokenSend",
                "username=" + URLEncoder.encode(phone, "UTF-8") + "&captcha=",
                cookies, true);
        Session.cookies = mergeCookies(cookies, pr.cookies);
        String hint = hintText(pr.body);
        if (hint.contains("频繁") || hint.contains("失败") || hint.contains("错误")
                || hint.contains("上限") || hint.contains("稍后再试")) {
            throw new Exception("验证码发送未成功：" + hint);
        }
    }

    public static void loginWithSms(Context c, String phone, String code) throws Exception {
        if (Session.execution.isEmpty()) {
            throw new Exception("请先点击「获取验证码」");
        }
        String body = "username=" + URLEncoder.encode(phone, "UTF-8")
                + "&password=" + URLEncoder.encode(code, "UTF-8")
                + "&captcha=&currentMenu=2&failN=-1"
                + "&execution=" + URLEncoder.encode(Session.execution, "UTF-8")
                + "&_eventId=submitPasswordlessToken"
                + "&geolocation="
                + "&fpVisitorId=" + FP_VISITOR_ID
                + "&trustAgent="
                + "&submit2=Login2";
        HttpReply r = postForm(loginPageUrl(), body, Session.cookies, true);
        Session.execution = "";
        Session.cookies = "";
        if (r.status != 301 && r.status != 302 && r.status != 303) {
            String snip = strip(r.body);
            if (snip.length() > 70) snip = snip.substring(0, 70);
            throw new Exception("验证码登录未通过（HTTP " + r.status + "）" + snip);
        }
        String tgcSess = cookieValue(r.cookies, "TGC");
        if (tgcSess.isEmpty()) {
            throw new Exception("登录未通过（未获取到 CAS TGC 会话）");
        }
        // 反向注入 WebView，使门户课表同步也共享该登录态
        syncTgcToWebView(tgcSess);

        String tgc = fetchTgc(r.location, tgcSess);
        exchangeOAuthToken(c, tgc);
        CheckinStore.setPhone(c, phone);
        CheckinStore.setAccountInfo(c, maskPhone(phone) + "（已同步课表SSO）", "sms");
        CheckinStore.addLog(c, "短信认证成功（" + maskPhone(phone) + "，已同步 CAS 会话）");
        CheckinScheduler.scheduleAll(c);
    }

    private static void exchangeOAuthToken(Context c, String tgc) throws Exception {
        String q = "tenantId=000000&tgc=" + URLEncoder.encode(tgc, "UTF-8")
                + "&grant_type=cas&scope=all";
        String ref = CheckinCore.BASE + "/login?tgc=" + URLEncoder.encode(tgc, "UTF-8");
        JSONObject j = postJson(CheckinCore.BASE + "/api/flySource-auth/oauth/token?" + q, null, ref);
        String at = j.optString("access_token", "");
        String rt = j.optString("refresh_token", "");
        if (at.isEmpty() || rt.isEmpty()) {
            throw new Exception("OAuth2 换票失败：" + j);
        }
        CheckinStore.saveTokens(c, at, rt, j.optLong("expires_in", 3599L));
    }

    /** 19 轮渐进退避换票：利用 CAS TGC 对冲学工网关 casLogin 随机换票抖动 */
    private static String fetchTgc(String firstTicket, String tgcSess) throws Exception {
        int[] sleeps = {700, 700, 1000, 1000, 1500, 1500, 2000, 2000, 3000, 3000,
                4000, 4000, 5000, 5000, 5000, 6000, 6000, 8000};
        String ticket = firstTicket == null ? "" : firstTicket;
        String tgc = "";
        String last = "";
        for (int i = 0; i <= sleeps.length && tgc.isEmpty(); i++) {
            if (ticket.isEmpty()) {
                HttpReply mr = getRef(loginPageUrl(), "TGC=" + tgcSess, CAS + "/");
                if (mr.status == 302 && mr.location.contains("ticket=ST-")) {
                    ticket = mr.location;
                } else {
                    last = "（CAS 出票返回 HTTP " + mr.status + "，请重新登录统一认证）";
                    break;
                }
            }
            HttpReply h1 = getRef(ticket, null, CAS + "/");
            Matcher m1 = Pattern.compile("tgc=([A-Za-z0-9\\-_]+)").matcher(h1.location);
            if (m1.find()) {
                tgc = m1.group(1);
                break;
            }
            String s1 = cookieValue(h1.cookies, "JSESSIONID");
            HttpReply h2 = getRef(CheckinCore.BASE + "/api/flySource-cas/casLogin",
                    s1.isEmpty() ? null : "JSESSIONID=" + s1, CAS + "/");
            Matcher m2 = Pattern.compile("tgc=([A-Za-z0-9\\-_]+)").matcher(h2.location);
            if (m2.find()) {
                tgc = m2.group(1);
                break;
            }
            last = "（第 " + (i + 1) + " 次网关换票 HTTP " + h2.status + "）";
            ticket = "";
            if (i < sleeps.length) {
                try {
                    Thread.sleep(sleeps[i]);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Exception("登录换票已取消");
                }
            }
        }
        if (tgc.isEmpty()) {
            throw new Exception("学工平台换票未完成" + last + "，请稍后重试");
        }
        return tgc;
    }

    public static String maskPhone(String p) {
        if (p == null || p.isEmpty()) return "未知账号";
        if (p.length() < 7) return p;
        return p.substring(0, 3) + "****" + p.substring(p.length() - 4);
    }

    // ---------- 底层 HTTP 工具 ----------
    static final class HttpReply {
        int status;
        String body = "";
        String location = "";
        String cookies = "";
    }

    static String mergeCookies(String old, String add) {
        LinkedHashMap<String, String> map = new LinkedHashMap<String, String>();
        for (String part : (old == null ? "" : old).split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) map.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
        }
        for (String part : (add == null ? "" : add).split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) map.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append("=").append(e.getValue());
        }
        return sb.toString();
    }

    public static String cookieValue(String cookies, String name) {
        if (cookies == null) return "";
        for (String part : cookies.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).trim().equalsIgnoreCase(name)) {
                return part.substring(eq + 1).trim();
            }
        }
        return "";
    }

    private static String strip(String html) {
        if (html == null) return "";
        return html.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    private static String hintText(String body) {
        if (body == null || body.isEmpty()) return "";
        try {
            JSONObject j = new JSONObject(body);
            for (String k : new String[]{"msg", "message", "error", "detail"}) {
                if (j.has(k)) return j.optString(k, "");
            }
        } catch (Exception ignored) {}
        return strip(body);
    }

    private static HttpReply get(String url, String cookies) throws Exception {
        return getRef(url, cookies, null);
    }

    private static HttpReply getRef(String url, String cookies, String referer) throws Exception {
        HttpURLConnection c = open(url, "GET", cookies);
        if (referer != null) c.setRequestProperty("Referer", referer);
        return collect(c);
    }

    private static HttpReply postForm(String url, String formBody, String cookies, boolean ajax) throws Exception {
        HttpURLConnection c = open(url, "POST", cookies);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        c.setRequestProperty("Origin", CAS);
        c.setRequestProperty("Referer", loginPageUrl());
        if (ajax) {
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            c.setRequestProperty("Accept", "*/*");
        }
        byte[] out = formBody.getBytes("UTF-8");
        c.setFixedLengthStreamingMode(out.length);
        OutputStream os = c.getOutputStream();
        os.write(out);
        os.close();
        return collect(c);
    }

    private static JSONObject postJson(String url, String body, String referer) throws Exception {
        HttpURLConnection c = open(url, "POST", null);
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", CheckinSecrets.BASIC);
        c.setRequestProperty("Tenant-Id", "000000");
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
        c.setRequestProperty("Origin", CheckinCore.BASE);
        c.setRequestProperty("Referer", referer != null ? referer : (CheckinCore.BASE + "/"));
        byte[] out = (body == null ? "" : body).getBytes("UTF-8");
        c.setFixedLengthStreamingMode(out.length);
        OutputStream os = c.getOutputStream();
        os.write(out);
        os.close();
        HttpReply r = collect(c);
        if (r.status >= 400) {
            throw new Exception("OAuth 接口 HTTP " + r.status + "：" + strip(r.body));
        }
        return new JSONObject(r.body);
    }

    private static HttpURLConnection open(String url, String method, String cookies) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestMethod(method);
        c.setRequestProperty("User-Agent", CheckinSecrets.UA);
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        if (cookies != null && !cookies.isEmpty()) {
            c.setRequestProperty("Cookie", cookies);
        }
        return c;
    }

    private static HttpReply collect(HttpURLConnection c) throws Exception {
        HttpReply r = new HttpReply();
        r.status = c.getResponseCode();
        String loc = c.getHeaderField("Location");
        r.location = loc == null ? "" : loc;
        StringBuilder ck = new StringBuilder();
        for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie")) {
                for (String v : e.getValue()) {
                    int semi = v.indexOf(';');
                    String kv = semi > 0 ? v.substring(0, semi) : v;
                    if (ck.length() > 0) ck.append("; ");
                    ck.append(kv.trim());
                }
            }
        }
        r.cookies = ck.toString();
        r.body = CheckinCore.readAll(r.status >= 400 ? c.getErrorStream() : c.getInputStream());
        c.disconnect();
        return r;
    }
}

