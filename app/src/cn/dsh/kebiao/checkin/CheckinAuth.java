package cn.dsh.kebiao.checkin;

import android.content.Context;
import android.os.Build;
import android.util.Base64;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 统一身份认证（WebVPN + CAS 单次登录）与学工打卡跨周自动续签鉴权：
 * 1. 用户只需通过 WebVPN 统一身份认证登录一次，即可同时获取 WebVPN 会话、门户课表、强智教务考试/兜底课表以及学工打卡 7 天令牌；
 * 2. 后台每 75 分钟用低功耗请求轻触 WebVPN 代理 CAS（遇临时断网自动 10 分钟短距补试，上限 3 次），同时保活 WebVPN 与内层 CAS 会话；
 * 3. 当学工 7 天固定寿命 refresh_token 剩余不足 72 小时或遇 401 时，自动走已保活的统一会话免密签发全新 7 天令牌。
 */
public final class CheckinAuth {

    public static final String CAS = "https://cas.csuft.edu.cn";
    public static final String WEBVPN_ROOT = "https://webvpn.csuft.edu.cn";
    public static final String WEBVPN_CAS = "https://https-cas-csuft-edu-cn-443.webvpn.csuft.edu.cn";
    public static final String WEBVPN_SIMP = "https://https-simp-csuft-edu-cn-443.webvpn.csuft.edu.cn";
    public static final String SERVICE = CheckinCore.BASE + "/api/flySource-cas/casLogin";

    private static final Object AUTH_LOCK = new Object();
    private static final long TOUCH_MIN_GAP_MS = 45L * 60 * 1000L;
    private static final long PROACTIVE_RENEW_SEC = 72L * 3600L;

    public enum TouchResult {
        OK,
        SKIPPED_RECENT,
        NET_FAIL,
        SESSION_DEAD
    }

    public static final class NeedLogin extends Exception {
        public NeedLogin(String msg) { super(scrubJwt(msg)); }
    }

    /** 业务接口返回 401/403 时抛出，由调用方自动强制刷新一次令牌并重试 */
    public static final class TokenRejectedException extends Exception {
        public TokenRejectedException(String msg) { super(scrubJwt(msg)); }
    }

    private CheckinAuth() {}

    /** 剔除服务端报错信息中夹带的原始长串 JWT，避免弹窗乱码与凭据外露 */
    public static String scrubJwt(String s) {
        if (s == null || s.isEmpty()) return "";
        String cleaned = s.replaceAll("eyJ[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]*", "[令牌已省略]");
        if (cleaned.length() > 180) {
            cleaned = cleaned.substring(0, 180) + "…";
        }
        return cleaned;
    }

    /** 解析 JWT 载荷中的真实 exp（秒）；非 JWT 或解析失败返回 0 */
    public static long jwtExp(String token) {
        if (token == null || token.isEmpty()) return 0L;
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) return 0L;
            byte[] raw = Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            JSONObject o = new JSONObject(new String(raw, "UTF-8"));
            return o.optLong("exp", 0L);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    // ---------- 获取有效令牌（三级递进：缓存 access → refresh_token → 统一会话静默重换票） ----------
    public static String getValidToken(Context c) throws Exception {
        return getValidToken(c, false);
    }

    public static String getValidToken(Context c, boolean backgroundFast) throws Exception {
        synchronized (AUTH_LOCK) {
            syncSessionsFromWebView(c);

            long nowSec = System.currentTimeMillis() / 1000L;
            String at = CheckinStore.accessToken(c);
            long exp = CheckinStore.accessExp(c);
            long jwtAtExp = jwtExp(at);
            if (jwtAtExp > 0L && jwtAtExp < exp) exp = jwtAtExp;

            long rExp = CheckinStore.refreshExp(c);
            String rt = CheckinStore.refreshToken(c);
            if (rExp == 0L && !rt.isEmpty()) {
                rExp = jwtExp(rt);
                if (rExp > 0L) {
                    CheckinStore.saveTokens(c, at, rt, Math.max(60L, exp - nowSec), jwtAtExp, rExp);
                }
            }

            if (!at.isEmpty() && exp - nowSec > 300L) {
                if (rExp > 0L && rExp - nowSec < 24L * 3600L && CheckinStore.hasKeepAliveSession(c)) {
                    try {
                        silentRenewWithUnifiedSession(c, backgroundFast ? 3 : 5, false,
                                System.currentTimeMillis() + 9000L);
                        String renewed = CheckinStore.accessToken(c);
                        if (!renewed.isEmpty()) return renewed;
                    } catch (Throwable ignored) {}
                }
                return at;
            }

            return forceRefreshOrRenew(c, backgroundFast);
        }
    }

    /** 当 access_token 过期或被业务接口 401 拒绝时：先试 refresh_token，若已满 7 天到期则自动用统一会话换新 7 天票 */
    public static String forceRefreshOrRenew(Context c, boolean backgroundFast) throws Exception {
        synchronized (AUTH_LOCK) {
            CheckinStore.invalidateAccessToken(c);
            syncSessionsFromWebView(c);

            long nowSec = System.currentTimeMillis() / 1000L;
            String rt = CheckinStore.refreshToken(c);
            long rExp = CheckinStore.refreshExp(c);
            if (rExp == 0L && !rt.isEmpty()) rExp = jwtExp(rt);

            NeedLogin refreshDeadReason = null;
            if (!rt.isEmpty() && (rExp == 0L || rExp > nowSec + 20L)) {
                try {
                    String newAt = refresh(c, rt);
                    long remain = CheckinStore.refreshExp(c) - nowSec;
                    if (CheckinStore.refreshExp(c) > 0L && remain < 36L * 3600L && CheckinStore.hasKeepAliveSession(c)) {
                        try {
                            silentRenewWithUnifiedSession(c, 3, false, System.currentTimeMillis() + 8000L);
                            String freshAt = CheckinStore.accessToken(c);
                            if (!freshAt.isEmpty()) return freshAt;
                        } catch (Throwable ignored) {}
                    }
                    return newAt;
                } catch (NeedLogin nl) {
                    refreshDeadReason = nl;
                    CheckinStore.addLog(c, "7天刷新令牌已到期，尝试使用统一认证会话自动续签…");
                }
            } else if (!rt.isEmpty()) {
                refreshDeadReason = new NeedLogin("登录凭证已到期，请前往「设置」最顶端点击重新登录");
                CheckinStore.addLog(c, "检测到7天刷新令牌已过有效期，启动统一认证自动换票…");
            }

            if (CheckinStore.hasKeepAliveSession(c)) {
                int tries = backgroundFast ? 4 : 8;
                long budgetMs = backgroundFast ? 14000L : 28000L;
                try {
                    silentRenewWithUnifiedSession(c, tries, !backgroundFast, System.currentTimeMillis() + budgetMs);
                    String freshAt = CheckinStore.accessToken(c);
                    if (!freshAt.isEmpty()) {
                        CheckinStore.addLog(c, "自动换票成功：已免密续签全新 7 天打卡令牌");
                        return freshAt;
                    }
                } catch (NeedLogin deadSess) {
                    throw deadSess;
                } catch (Exception jitterErr) {
                    throw new Exception("自动续签遇到学校网关繁忙（" + scrubJwt(jitterErr.getMessage()) + "），稍后将自动重试");
                }
            }

            if (refreshDeadReason != null) {
                throw refreshDeadReason;
            }
            throw new NeedLogin("尚未完成登录或登录已到期，请前往「设置」最顶端点击登录");
        }
    }

    public static String refresh(Context c, String rt) throws Exception {
        String q = "tenantId=000000&refresh_token=" + URLEncoder.encode(rt, "UTF-8")
                + "&grant_type=refresh_token&scope=all";
        JSONObject j = postOAuthJson(CheckinCore.BASE + "/api/flySource-auth/oauth/token?" + q, null, 12000);
        String at = j.optString("access_token", "");
        if (at.isEmpty()) {
            throw new NeedLogin("刷新令牌已过期，请前往「设置」最顶端重新登录");
        }
        String rt2 = j.optString("refresh_token", rt);
        CheckinStore.saveTokens(c, at, rt2, j.optLong("expires_in", 3599L), jwtExp(at), jwtExp(rt2));
        return at;
    }

    // ---------- 统一认证绑定入口（由 PortalActivity 单次登录流水线捕获平台 tgc 后直接调用） ----------
    public static void bindWithPlatformTgc(Context c, String platTgc, String webvpnCookies) throws Exception {
        if (platTgc == null || platTgc.isEmpty()) {
            throw new Exception("未获取到学工平台换票凭证（tgc）");
        }
        synchronized (AUTH_LOCK) {
            if (webvpnCookies != null && !webvpnCookies.trim().isEmpty()) {
                persistWebvpnCookiesBothWays(c, webvpnCookies.trim());
            } else {
                syncSessionsFromWebView(c);
            }
            exchangeOAuthToken(c, platTgc, 20000);
            CheckinStore.markUnifiedLoginDone(c);
            CheckinStore.setLastTouch(c, System.currentTimeMillis());
            CheckinStore.setKeepAliveRetryCount(c, 0);
            CheckinStore.addLog(c, CheckinStore.keepalive(c)
                    ? "统一身份认证登录完成（自动延长登录有效期已生效）"
                    : "统一身份认证登录完成（打卡凭证已就绪，开启总开关后生效）");
            CheckinScheduler.scheduleAll(c);
        }
    }

    /** 兼容：当没有直接截获 platTgc 但已有 WebVPN 会话或公网 CAS TGC 时，后台主动走一次换票绑定 */
    public static void loginWithAvailableSession(Context c) throws Exception {
        synchronized (AUTH_LOCK) {
            syncSessionsFromWebView(c);
            silentRenewWithUnifiedSession(c, 10, true, System.currentTimeMillis() + 30000L);
            CheckinStore.markUnifiedLoginDone(c);
            CheckinStore.setLastTouch(c, System.currentTimeMillis());
            CheckinStore.setKeepAliveRetryCount(c, 0);
            CheckinStore.addLog(c, CheckinStore.keepalive(c)
                    ? "统一身份认证会话换票完成（自动延长登录有效期已生效）"
                    : "统一身份认证会话换票完成（打卡凭证已就绪，开启总开关后生效）");
            CheckinScheduler.scheduleAll(c);
        }
    }

    public static void loginWithCasTgc(Context c, String tgcSess, String unusedLabel) throws Exception {
        if (tgcSess != null && !tgcSess.isEmpty()) {
            persistTgcBothWays(c, tgcSess);
        }
        loginWithAvailableSession(c);
    }

    // ---------- 75 分钟低功耗保活 + 断网识别（返回精确结果供调度器决定 75m 正常周期或 10m 断网补试） ----------
    public static void touchAndProactiveRenewAsync(final Context ctx) {
        if (ctx == null || !CheckinStore.isLoggedIn(ctx) || !CheckinStore.keepalive(ctx)) return;
        final Context app = ctx.getApplicationContext();
        if (System.currentTimeMillis() - CheckinStore.lastTouch(app) < TOUCH_MIN_GAP_MS) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                TouchResult tr = touchAndProactiveRenewSync(app);
                if (tr == TouchResult.OK) {
                    CheckinStore.setKeepAliveRetryCount(app, 0);
                }
            }
        }).start();
    }

    public static TouchResult touchAndProactiveRenewSync(Context c) {
        synchronized (AUTH_LOCK) {
            syncSessionsFromWebView(c);
            String vpnCk = bestAvailableWebvpnCookies(c);
            String directTgc = bestAvailableTgc(c);
            if (vpnCk.isEmpty() && directTgc.isEmpty()) {
                return TouchResult.SESSION_DEAD;
            }

            long now = System.currentTimeMillis();
            // 若当前处于断网补试阶段（retryCount > 0），允许突破 45 分钟节流立即执行补试
            if (CheckinStore.keepAliveRetryCount(c) == 0 && (now - CheckinStore.lastTouch(c) < TOUCH_MIN_GAP_MS)) {
                return TouchResult.SKIPPED_RECENT;
            }

            // 优先保活 WebVPN 统一认证平面（同时续命 WebVPN 网关票据与内层代理 CAS TGC）
            if (!vpnCk.isEmpty()) {
                TouchResult vr = touchViaWebvpn(c, vpnCk, now);
                if (vr == TouchResult.OK || vr == TouchResult.NET_FAIL) {
                    return vr;
                }
                // vr == SESSION_DEAD：WebVPN 内层 CAS 已明确过期，若本地还有公网 CAS TGC 再兜底试一次
            }

            if (!directTgc.isEmpty()) {
                return touchViaDirectCas(c, directTgc, now);
            }
            return TouchResult.SESSION_DEAD;
        }
    }

    private static TouchResult touchViaWebvpn(Context c, String vpnCk, long now) {
        try {
            HttpReply mr = getRef(webvpnCasSimpUrl(), vpnCk, WEBVPN_ROOT + "/", 12000);
            if (mr.status >= 500 || mr.status <= 0) {
                return TouchResult.NET_FAIL;
            }
            if (!mr.cookies.isEmpty()) {
                vpnCk = mergeCookies(vpnCk, mr.cookies);
                persistWebvpnCookiesBothWays(c, vpnCk);
            }

            boolean issuedTicket = (mr.status == 301 || mr.status == 302 || mr.status == 303)
                    && (mr.location.contains("ticket=ST-") || mr.location.contains("tgc="));
            if (issuedTicket) {
                CheckinStore.setLastTouch(c, now);
                maybeProactiveRollWithWebvpn(c, mr.location, vpnCk, now);
                return TouchResult.OK;
            }

            // 返回 200 登录页或重定向回 /auth/login /cas/login：会话已在服务端自然到期
            if (mr.status == 200 || mr.location.contains("/auth/login") || mr.location.contains("/cas/login")) {
                purgeDeadWebvpnSession(c);
                CheckinStore.addLog(c, "统一认证根会话已自然到期，待当前7天令牌到期后请在设置顶端重新登录");
                return TouchResult.SESSION_DEAD;
            }
            return TouchResult.NET_FAIL;
        } catch (Throwable netErr) {
            return TouchResult.NET_FAIL;
        }
    }

    private static void maybeProactiveRollWithWebvpn(Context c, String firstLoc, String vpnCk, long now) {
        long nowSec = now / 1000L;
        long rExp = CheckinStore.refreshExp(c);
        if (rExp == 0L) rExp = jwtExp(CheckinStore.refreshToken(c));
        boolean needRoll = CheckinStore.refreshToken(c).isEmpty()
                || (rExp > 0L && (rExp - nowSec) < PROACTIVE_RENEW_SEC);
        if (!needRoll) return;
        try {
            StringBuilder outCk = new StringBuilder(vpnCk);
            String platTgc = fetchPlatTgcViaWebvpn(firstLoc, vpnCk, 3, outCk, false, now + 10000L);
            persistWebvpnCookiesBothWays(c, outCk.toString());
            exchangeOAuthToken(c, platTgc, 10000);
            CheckinStore.addLog(c, "后台无感续签：已通过统一会话提前换发全新 7 天打卡令牌");
        } catch (Throwable ignored) {}
    }

    private static TouchResult touchViaDirectCas(Context c, String tgc, long now) {
        try {
            HttpReply mr = getRef(directCasSimpUrl(), "TGC=" + tgc, CAS + "/", 10000);
            if (mr.status >= 500 || mr.status <= 0) {
                return TouchResult.NET_FAIL;
            }
            String rotated = cookieValue(mr.cookies, "TGC");
            if (!rotated.isEmpty()) {
                tgc = rotated;
                persistTgcBothWays(c, rotated);
            }
            if (mr.status == 302 && mr.location.contains("ticket=ST-")) {
                CheckinStore.setLastTouch(c, now);
                long nowSec = now / 1000L;
                long rExp = CheckinStore.refreshExp(c);
                if (rExp == 0L) rExp = jwtExp(CheckinStore.refreshToken(c));
                boolean needRoll = CheckinStore.refreshToken(c).isEmpty()
                        || (rExp > 0L && (rExp - nowSec) < PROACTIVE_RENEW_SEC);
                if (needRoll) {
                    StringBuilder outTgc = new StringBuilder(tgc);
                    try {
                        String platTgc = fetchPlatTgcDirect(mr.location, tgc, 3, outTgc, false, now + 9000L);
                        persistTgcBothWays(c, outTgc.toString());
                        exchangeOAuthToken(c, platTgc, 10000);
                        CheckinStore.addLog(c, "后台无感续签：已提前换发全新 7 天有效期令牌");
                    } catch (Throwable ignored) {}
                }
                return TouchResult.OK;
            }
            if (mr.status == 200 || mr.status == 302) {
                purgeDeadTgc(c, tgc);
                CheckinStore.addLog(c, "统一认证根会话已自然到期，待当前令牌到期后请在设置顶端重新登录");
                return TouchResult.SESSION_DEAD;
            }
            return TouchResult.NET_FAIL;
        } catch (Throwable netErr) {
            return TouchResult.NET_FAIL;
        }
    }

    private static void silentRenewWithUnifiedSession(Context c, int maxTries, boolean backoff, long deadlineMs) throws Exception {
        String vpnCk = bestAvailableWebvpnCookies(c);
        NeedLogin lastDead = null;
        if (!vpnCk.isEmpty()) {
            StringBuilder outCk = new StringBuilder(vpnCk);
            try {
                String platTgc = fetchPlatTgcViaWebvpn("", vpnCk, maxTries, outCk, backoff, deadlineMs);
                persistWebvpnCookiesBothWays(c, outCk.toString());
                int remainMs = deadlineMs > 0
                        ? (int) Math.max(5000L, Math.min(15000L, deadlineMs - System.currentTimeMillis()))
                        : 15000;
                exchangeOAuthToken(c, platTgc, remainMs);
                CheckinStore.setLastTouch(c, System.currentTimeMillis());
                return;
            } catch (NeedLogin nl) {
                purgeDeadWebvpnSession(c);
                lastDead = nl;
            }
        }

        String tgc = bestAvailableTgc(c);
        if (!tgc.isEmpty()) {
            StringBuilder outTgc = new StringBuilder(tgc);
            try {
                String platTgc = fetchPlatTgcDirect("", tgc, maxTries, outTgc, backoff, deadlineMs);
                persistTgcBothWays(c, outTgc.toString());
                int remainMs = deadlineMs > 0
                        ? (int) Math.max(5000L, Math.min(15000L, deadlineMs - System.currentTimeMillis()))
                        : 15000;
                exchangeOAuthToken(c, platTgc, remainMs);
                CheckinStore.setLastTouch(c, System.currentTimeMillis());
                return;
            } catch (NeedLogin nl) {
                purgeDeadTgc(c, tgc);
                lastDead = nl;
            }
        }

        if (lastDead != null) throw lastDead;
        throw new NeedLogin("登录凭证已到期，请前往「设置」最顶端点击重新登录");
    }

    // ---------- WebVPN 会话（webvpn-token + 代理域 TGC/SESSION）与公网 TGC 的提取、注入和清理 ----------
    public static String extractWebvpnCasCookies() {
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm == null) return "";
            String merged = "";
            String c1 = cm.getCookie(WEBVPN_ROOT + "/");
            if (c1 != null && !c1.isEmpty()) merged = mergeCookies(merged, c1);
            String c2 = cm.getCookie(WEBVPN_CAS + "/cas/login");
            if (c2 != null && !c2.isEmpty()) merged = mergeCookies(merged, c2);
            String c3 = cm.getCookie(WEBVPN_CAS + "/cas/");
            if (c3 != null && !c3.isEmpty()) merged = mergeCookies(merged, c3);
            if (!merged.contains("webvpn-token")
                    && !merged.contains("wengine_vpn_ticket")
                    && cookieValue(merged, "TGC").isEmpty()) {
                return "";
            }
            return merged;
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void syncWebvpnCookiesToWebView(String cookies) {
        if (cookies == null || cookies.isEmpty()) return;
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm == null) return;
            cm.setAcceptCookie(true);
            for (String part : cookies.split(";")) {
                int eq = part.indexOf('=');
                if (eq <= 0) continue;
                String k = part.substring(0, eq).trim();
                String v = part.substring(eq + 1).trim();
                if (k.isEmpty() || v.isEmpty()) continue;
                if ("webvpn-token".equalsIgnoreCase(k)) {
                    cm.setCookie("https://csuft.edu.cn", k + "=" + v + "; Domain=.csuft.edu.cn; Path=/; Secure");
                    cm.setCookie(WEBVPN_ROOT, k + "=" + v + "; Domain=.csuft.edu.cn; Path=/; Secure");
                } else if (k.contains("wengine_vpn_ticket") || "show_vpn".equals(k) || "refresh".equals(k)) {
                    cm.setCookie(WEBVPN_ROOT, k + "=" + v + "; Domain=.webvpn.csuft.edu.cn; Path=/; Secure");
                    cm.setCookie(WEBVPN_ROOT, k + "=" + v + "; Path=/; Secure");
                } else if ("TGC".equalsIgnoreCase(k)) {
                    cm.setCookie(WEBVPN_CAS + "/cas/", "TGC=" + v + "; Path=/cas/; Secure; HttpOnly");
                    cm.setCookie(CAS + "/cas", "TGC=" + v + "; Path=/cas; Secure; HttpOnly");
                } else if ("SESSION".equalsIgnoreCase(k)) {
                    cm.setCookie(WEBVPN_CAS + "/cas/", "SESSION=" + v + "; Path=/cas/; Secure; HttpOnly");
                }
            }
            cm.flush();
        } catch (Throwable ignored) {}
    }

    private static void persistWebvpnCookiesBothWays(Context c, String cookies) {
        if (cookies == null || cookies.isEmpty()) return;
        CheckinStore.saveWebvpnCookies(c, cookies);
        syncWebvpnCookiesToWebView(cookies);
    }

    private static String bestAvailableWebvpnCookies(Context c) {
        String web = extractWebvpnCasCookies();
        String saved = CheckinStore.webvpnCookies(c);
        if (!web.isEmpty()) {
            String merged = saved.isEmpty() ? web : mergeCookies(saved, web);
            CheckinStore.saveWebvpnCookies(c, merged);
            return merged;
        }
        return saved;
    }

    private static void purgeDeadWebvpnSession(Context c) {
        CheckinStore.clearWebvpnCookies(c);
    }

    /** 交互式重新登录前清空旧 WebView Cookie，彻底消除外层 WebVPN 存活但内层 CAS 过期的半死卡顿态，并支持干净切换账号 */
    public static void clearAllWebViewAuthCookies(final Runnable onDone) {
        try {
            final CookieManager cm = CookieManager.getInstance();
            if (cm != null && Build.VERSION.SDK_INT >= 21) {
                cm.removeAllCookies(new android.webkit.ValueCallback<Boolean>() {
                    @Override
                    public void onReceiveValue(Boolean value) {
                        try { cm.flush(); } catch (Throwable ignored) {}
                        if (onDone != null) onDone.run();
                    }
                });
                return;
            } else if (cm != null) {
                cm.removeAllCookie();
                cm.flush();
            }
        } catch (Throwable ignored) {}
        if (onDone != null) onDone.run();
    }

    public static String extractWebViewCasTgc() {
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm == null) return "";
            String[] urls = new String[]{
                    WEBVPN_CAS + "/cas/login",
                    WEBVPN_CAS + "/cas/",
                    CAS + "/cas/login",
                    CAS + "/cas/",
                    CAS + "/"
            };
            for (String u : urls) {
                String tgc = cookieValue(cm.getCookie(u), "TGC");
                if (!tgc.isEmpty()) return tgc;
            }
            return "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void syncSessionsFromWebView(Context c) {
        String vpn = extractWebvpnCasCookies();
        if (!vpn.isEmpty()) {
            String prev = CheckinStore.webvpnCookies(c);
            CheckinStore.saveWebvpnCookies(c, prev.isEmpty() ? vpn : mergeCookies(prev, vpn));
        }
        String webTgc = extractWebViewCasTgc();
        if (!webTgc.isEmpty()) {
            CheckinStore.saveCasTgc(c, webTgc);
        }
    }

    private static String bestAvailableTgc(Context c) {
        String saved = CheckinStore.casTgc(c);
        if (!saved.isEmpty()) return saved;
        String web = extractWebViewCasTgc();
        if (!web.isEmpty()) {
            CheckinStore.saveCasTgc(c, web);
            return web;
        }
        return "";
    }

    private static void persistTgcBothWays(Context c, String tgcSess) {
        if (tgcSess == null || tgcSess.isEmpty()) return;
        CheckinStore.saveCasTgc(c, tgcSess);
        syncTgcToWebView(tgcSess);
    }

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

    private static void purgeDeadTgc(Context c, String deadTgc) {
        if (deadTgc != null && deadTgc.equals(CheckinStore.casTgc(c))) {
            CheckinStore.clearCasTgc(c);
        } else if (deadTgc == null) {
            CheckinStore.clearCasTgc(c);
        }
        try {
            String web = extractWebViewCasTgc();
            if (!web.isEmpty() && (deadTgc == null || web.equals(deadTgc))) {
                CookieManager cm = CookieManager.getInstance();
                if (cm != null) {
                    cm.setCookie(CAS + "/cas", "TGC=; Path=/cas; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; HttpOnly");
                    cm.setCookie(CAS + "/", "TGC=; Path=/; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT");
                    cm.flush();
                }
            }
        } catch (Throwable ignored) {}
    }

    // ---------- OAuth2 换票与 WebVPN / 公网双通道 ST→tgc 解析 ----------
    private static String directCasSimpUrl() throws Exception {
        return CAS + "/cas/login?service=" + URLEncoder.encode(SERVICE, "UTF-8");
    }

    public static String webvpnCasSimpUrl() throws Exception {
        return WEBVPN_CAS + "/cas/login?service=" + URLEncoder.encode(SERVICE, "UTF-8");
    }

    private static void exchangeOAuthToken(Context c, String tgc, int timeoutMs) throws Exception {
        String q = "tenantId=000000&tgc=" + URLEncoder.encode(tgc, "UTF-8")
                + "&grant_type=cas&scope=all";
        String ref = CheckinCore.BASE + "/login?tgc=" + URLEncoder.encode(tgc, "UTF-8");
        JSONObject j = postOAuthJson(CheckinCore.BASE + "/api/flySource-auth/oauth/token?" + q, ref, timeoutMs);
        String at = j.optString("access_token", "");
        String rt = j.optString("refresh_token", "");
        if (at.isEmpty() || rt.isEmpty()) {
            throw new Exception("OAuth2 换票缺少令牌字段");
        }
        CheckinStore.saveTokens(c, at, rt, j.optLong("expires_in", 3599L), jwtExp(at), jwtExp(rt));
    }

    /** 通过已登录的 WebVPN 代理 CAS 签发 ST 票据并提取学工平台 tgc */
    private static String fetchPlatTgcViaWebvpn(String firstLoc, String vpnCookies, int maxTries,
                                                StringBuilder ckOut, boolean backoff, long deadlineMs) throws Exception {
        int[] sleeps = {700, 1000, 1500, 2000, 3000, 4000, 5000, 6000};
        String loc = firstLoc == null ? "" : firstLoc;
        String platTgc = extractTgcParam(loc);
        if (!platTgc.isEmpty()) return platTgc;

        String curCk = vpnCookies;
        String last = "";
        boolean sessionDead = false;
        int tries = Math.max(1, Math.min(maxTries, sleeps.length + 1));

        for (int i = 0; i < tries && platTgc.isEmpty(); i++) {
            if (deadlineMs > 0L && System.currentTimeMillis() >= deadlineMs) {
                last = "（换票预算时间到）";
                break;
            }
            int to = deadlineMs > 0L
                    ? (int) Math.max(3500L, Math.min(12000L, deadlineMs - System.currentTimeMillis()))
                    : 14000;

            if (loc.isEmpty()) {
                HttpReply mr = getRef(webvpnCasSimpUrl(), curCk, WEBVPN_ROOT + "/", to);
                if (!mr.cookies.isEmpty()) {
                    curCk = mergeCookies(curCk, mr.cookies);
                    if (ckOut != null) { ckOut.setLength(0); ckOut.append(curCk); }
                }
                platTgc = extractTgcParam(mr.location);
                if (!platTgc.isEmpty()) break;

                if ((mr.status == 301 || mr.status == 302 || mr.status == 303) && mr.location.contains("ticket=ST-")) {
                    loc = resolveRedirectUrl(WEBVPN_CAS, mr.location);
                    sessionDead = false;
                } else {
                    last = "（代理 CAS 出票 HTTP " + mr.status + "）";
                    if (mr.status == 200 || mr.location.contains("/auth/login") || mr.location.contains("/cas/login")) {
                        sessionDead = true;
                        break;
                    }
                    if (i + 1 < tries && backoff) {
                        sleepInterruptibly(sleeps[Math.min(i, sleeps.length - 1)]);
                    }
                    continue;
                }
            }

            // ST 票据签发给 service=https://simp.csuft.edu.cn/api/flySource-cas/casLogin：
            // 若跳转地址在 *.webvpn.csuft.edu.cn 域下则附带 WebVPN Cookie，否则直连公网 simp
            boolean isVpnTarget = loc.contains(".webvpn.csuft.edu.cn");
            HttpReply h1 = getRef(loc, isVpnTarget ? curCk : null, WEBVPN_CAS + "/", to);
            platTgc = extractTgcParam(h1.location);
            if (!platTgc.isEmpty()) break;

            // 若 WebVPN 代理跳转多经过一跳或需要携带 JSESSIONID 二次请求 casLogin
            String s1 = cookieValue(h1.cookies, "JSESSIONID");
            String casLoginBase = isVpnTarget
                    ? (WEBVPN_SIMP + "/api/flySource-cas/casLogin")
                    : (CheckinCore.BASE + "/api/flySource-cas/casLogin");
            String hop2Ck = isVpnTarget
                    ? (s1.isEmpty() ? curCk : mergeCookies(curCk, "JSESSIONID=" + s1))
                    : (s1.isEmpty() ? null : "JSESSIONID=" + s1);
            HttpReply h2 = getRef(casLoginBase, hop2Ck, WEBVPN_CAS + "/", to);
            platTgc = extractTgcParam(h2.location);
            if (!platTgc.isEmpty()) break;

            // 兜底：若首跳是 WebVPN 改写 URL 未拿到，提取原始 ST 票号直连公网 simp 再试一次
            Matcher stm = Pattern.compile("ticket=(ST-[A-Za-z0-9\\-_.]+)").matcher(loc);
            if (isVpnTarget && stm.find()) {
                HttpReply hd = getRef(SERVICE + "?ticket=" + stm.group(1), null, CAS + "/", to);
                platTgc = extractTgcParam(hd.location);
                if (!platTgc.isEmpty()) break;
            }

            last = "（第 " + (i + 1) + " 次网关换票 HTTP " + h2.status + "）";
            loc = "";
            if (i + 1 < tries && backoff) {
                sleepInterruptibly(sleeps[Math.min(i, sleeps.length - 1)]);
            }
        }

        if (platTgc.isEmpty()) {
            if (sessionDead) {
                throw new NeedLogin("统一认证登录会话已到期，请前往「设置」最顶端重新登录");
            }
            throw new Exception("学工平台换票繁忙" + last);
        }
        return platTgc;
    }

    private static String fetchPlatTgcDirect(String firstTicket, String tgcSess, int maxTries,
                                             StringBuilder tgcOut, boolean backoff, long deadlineMs) throws Exception {
        int[] sleeps = {700, 1000, 1500, 2000, 3000, 4000, 5000, 6000};
        String ticket = firstTicket == null ? "" : firstTicket;
        String tgc = "";
        String last = "";
        boolean sessionDead = false;
        int tries = Math.max(1, Math.min(maxTries, sleeps.length + 1));

        for (int i = 0; i < tries && tgc.isEmpty(); i++) {
            if (deadlineMs > 0L && System.currentTimeMillis() >= deadlineMs) {
                last = "（本轮换票预算时间到）";
                break;
            }
            int perReqTimeout = deadlineMs > 0L
                    ? (int) Math.max(3000L, Math.min(12000L, deadlineMs - System.currentTimeMillis()))
                    : 15000;

            if (ticket.isEmpty()) {
                HttpReply mr = getRef(directCasSimpUrl(), "TGC=" + tgcSess, CAS + "/", perReqTimeout);
                String nextTgc = cookieValue(mr.cookies, "TGC");
                if (!nextTgc.isEmpty()) {
                    tgcSess = nextTgc;
                    if (tgcOut != null) { tgcOut.setLength(0); tgcOut.append(nextTgc); }
                }
                if (mr.status == 302 && mr.location.contains("ticket=ST-")) {
                    ticket = mr.location;
                    sessionDead = false;
                } else {
                    last = "（CAS 出票返回 HTTP " + mr.status + "）";
                    if (mr.status == 200 || mr.status == 302) {
                        sessionDead = true;
                        break;
                    }
                    if (i + 1 < tries && backoff) {
                        sleepInterruptibly(sleeps[Math.min(i, sleeps.length - 1)]);
                    }
                    continue;
                }
            }

            HttpReply h1 = getRef(ticket, null, CAS + "/", perReqTimeout);
            tgc = extractTgcParam(h1.location);
            if (!tgc.isEmpty()) break;

            String s1 = cookieValue(h1.cookies, "JSESSIONID");
            HttpReply h2 = getRef(CheckinCore.BASE + "/api/flySource-cas/casLogin",
                    s1.isEmpty() ? null : "JSESSIONID=" + s1, CAS + "/", perReqTimeout);
            tgc = extractTgcParam(h2.location);
            if (!tgc.isEmpty()) break;

            last = "（第 " + (i + 1) + " 次网关换票 HTTP " + h2.status + "）";
            ticket = "";
            if (i + 1 < tries && backoff) {
                sleepInterruptibly(sleeps[Math.min(i, sleeps.length - 1)]);
            }
        }

        if (tgc.isEmpty()) {
            if (sessionDead) {
                throw new NeedLogin("统一认证登录会话已到期，请前往「设置」最顶端重新登录");
            }
            throw new Exception("学工平台换票繁忙" + last);
        }
        return tgc;
    }

    public static String extractTgcParam(String url) {
        if (url == null || url.isEmpty()) return "";
        Matcher m = Pattern.compile("[?&]tgc=([A-Za-z0-9\\-_]+)").matcher(url);
        return m.find() ? m.group(1) : "";
    }

    private static String resolveRedirectUrl(String baseOrigin, String loc) {
        if (loc == null || loc.isEmpty()) return "";
        if (loc.startsWith("http://") || loc.startsWith("https://")) return loc;
        if (loc.startsWith("/")) return baseOrigin + loc;
        return baseOrigin + "/" + loc;
    }

    private static void sleepInterruptibly(long ms) throws Exception {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Exception("换票已取消");
        }
    }

    // ---------- 底层 HTTP 工具 ----------
    static final class HttpReply {
        int status;
        String body = "";
        String location = "";
        String cookies = "";
    }

    public static String mergeCookies(String old, String add) {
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
        return scrubJwt(html.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim());
    }

    private static String hintText(String body) {
        if (body == null || body.isEmpty()) return "";
        try {
            JSONObject j = new JSONObject(body);
            for (String k : new String[]{"error_description", "msg", "message", "error", "detail"}) {
                if (j.has(k) && !j.optString(k, "").isEmpty()) {
                    return scrubJwt(j.optString(k, ""));
                }
            }
        } catch (Exception ignored) {}
        return strip(body);
    }

    private static HttpReply getRef(String url, String cookies, String referer, int timeoutMs) throws Exception {
        HttpURLConnection c = open(url, "GET", cookies, timeoutMs);
        if (referer != null) c.setRequestProperty("Referer", referer);
        return collect(c);
    }

    private static JSONObject postOAuthJson(String url, String referer, int timeoutMs) throws Exception {
        java.io.OutputStream os = null;
        HttpURLConnection c = open(url, "POST", null, timeoutMs);
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", CheckinSecrets.BASIC);
        c.setRequestProperty("Tenant-Id", "000000");
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
        c.setRequestProperty("Origin", CheckinCore.BASE);
        c.setRequestProperty("Referer", referer != null ? referer : (CheckinCore.BASE + "/"));
        c.setFixedLengthStreamingMode(0);
        os = c.getOutputStream();
        os.close();

        HttpReply r = collect(c);
        String bodyTrim = r.body == null ? "" : r.body.trim();

        if (r.status == 400 || r.status == 401 || r.status == 403) {
            String lower = bodyTrim.toLowerCase();
            if (r.status == 401
                    || lower.contains("invalid_token")
                    || lower.contains("invalid_grant")
                    || lower.contains("expired")) {
                throw new NeedLogin("学校登录状态已过期，请前往「设置」最顶端重新登录");
            }
            throw new Exception("学校登录认证服务暂时拒绝请求（HTTP " + r.status + "）：" + hintText(bodyTrim));
        }
        if (r.status >= 400) {
            throw new Exception("学校登录认证服务器当前繁忙（HTTP " + r.status + "），请稍后重试");
        }
        if (bodyTrim.startsWith("<") || !bodyTrim.startsWith("{")) {
            throw new Exception("学校登录认证网关返回了网页而非数据（HTTP " + r.status + "），若连着校园 Wi-Fi 请先完成上网认证");
        }
        JSONObject j = new JSONObject(bodyTrim);
        if (j.has("error") && ("invalid_token".equals(j.optString("error"))
                || "invalid_grant".equals(j.optString("error")))) {
            throw new NeedLogin("学校登录状态已过期，请前往「设置」最顶端重新登录");
        }
        return j;
    }

    private static HttpURLConnection open(String url, String method, String cookies, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        int connTo = Math.max(3000, Math.min(15000, timeoutMs));
        c.setConnectTimeout(connTo);
        c.setReadTimeout(Math.max(4000, timeoutMs));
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
        CheckinCore.calibrateServerClock(c);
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
