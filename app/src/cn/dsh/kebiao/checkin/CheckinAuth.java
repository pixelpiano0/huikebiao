package cn.dsh.kebiao.checkin;

import android.content.Context;
import android.util.Base64;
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
 * 统一身份认证（CAS SSO）与学工平台双层自愈鉴权：
 * 1. 学工后端的 refresh_token 为 7 天固定寿命（reuseRefreshTokens=true，刷新不延寿）；
 * 2. 本模块持久化保存 CAS TGC 根会话并与 WebView CookieManager 双向同步，平时低频轻触保活防止 CAS 闲置回收；
 * 3. 当 refresh_token 剩余不足 72 小时或遇到 401 invalid_token 时，自动用 CAS TGC 静默重走 SSO 换取全新 7 天令牌；
 * 4. 严格识别 400/401 令牌失效为 NeedLogin 并脱敏原始 JWT，杜绝误报 NET_ERR 或吐出长串乱码。
 */
public final class CheckinAuth {

    public static final String CAS = "https://cas.csuft.edu.cn";
    public static final String SERVICE = CheckinCore.BASE + "/api/flySource-cas/casLogin";
    public static final String PORTAL_CAS_ENTRY =
            "https://cas.csuft.edu.cn/cas/login?service="
            + "https%3A%2F%2Fportal.csuft.edu.cn%2F%3Fpath%3D"
            + "https%253A%252F%252Fportal.csuft.edu.cn%252Fmain.html%2523%252FScheduleCenter";

    private static final String FP_VISITOR_ID = "b15ed00ae1fe7a9ed6f67e4744ae4fef";
    private static final Object AUTH_LOCK = new Object();
    private static final long TOUCH_MIN_GAP_MS = 45L * 60 * 1000L;
    private static final long PROACTIVE_RENEW_SEC = 72L * 3600L;

    public static final class NeedLogin extends Exception {
        public NeedLogin(String msg) { super(scrubJwt(msg)); }
    }

    /** 业务接口返回 401/403 时抛出，由调用方自动强制刷新一次令牌并重试 */
    public static final class TokenRejectedException extends Exception {
        public TokenRejectedException(String msg) { super(scrubJwt(msg)); }
    }

    static final class Session {
        static String execution = "";
        static String cookies = "";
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

    // ---------- 获取有效令牌（三级递进：缓存 access → refresh_token → CAS TGC 静默重换票） ----------
    public static String getValidToken(Context c) throws Exception {
        return getValidToken(c, false);
    }

    public static String getValidToken(Context c, boolean backgroundFast) throws Exception {
        synchronized (AUTH_LOCK) {
            // 顺手同步 WebView 中可能更新过的 CAS TGC
            syncNewestTgcFromWebView(c);

            long nowSec = System.currentTimeMillis() / 1000L;
            String at = CheckinStore.accessToken(c);
            long exp = CheckinStore.accessExp(c);
            long jwtAtExp = jwtExp(at);
            if (jwtAtExp > 0L && jwtAtExp < exp) exp = jwtAtExp;

            // 若 refresh_token 已不足 24 小时且有 TGC，提前顺手尝试换新 7 天票（失败不阻塞当前仍有效的 access_token）
            long rExp = CheckinStore.refreshExp(c);
            String rt = CheckinStore.refreshToken(c);
            if (rExp == 0L && !rt.isEmpty()) {
                rExp = jwtExp(rt);
                if (rExp > 0L) {
                    CheckinStore.saveTokens(c, at, rt, Math.max(60L, exp - nowSec), jwtAtExp, rExp);
                }
            }

            if (!at.isEmpty() && exp - nowSec > 300L) {
                if (rExp > 0L && rExp - nowSec < 24L * 3600L && !bestAvailableTgc(c).isEmpty()) {
                    try {
                        silentRenewWithTgc(c, backgroundFast ? 3 : 5, false,
                                System.currentTimeMillis() + 8000L);
                        String renewed = CheckinStore.accessToken(c);
                        if (!renewed.isEmpty()) return renewed;
                    } catch (Throwable ignored) {}
                }
                return at;
            }

            return forceRefreshOrRenew(c, backgroundFast);
        }
    }

    /** 当 access_token 过期或被业务接口 401 拒绝时：先试 refresh_token，若已满 7 天到期则自动用 CAS TGC 换新 7 天票 */
    public static String forceRefreshOrRenew(Context c, boolean backgroundFast) throws Exception {
        synchronized (AUTH_LOCK) {
            CheckinStore.invalidateAccessToken(c);
            syncNewestTgcFromWebView(c);

            long nowSec = System.currentTimeMillis() / 1000L;
            String rt = CheckinStore.refreshToken(c);
            long rExp = CheckinStore.refreshExp(c);
            if (rExp == 0L && !rt.isEmpty()) rExp = jwtExp(rt);

            NeedLogin refreshDeadReason = null;
            // 仅当 refresh_token 尚未超过硬寿命时才请求 refresh 接口，避免明知过期白撞一次 401
            if (!rt.isEmpty() && (rExp == 0L || rExp > nowSec + 20L)) {
                try {
                    String newAt = refresh(c, rt);
                    // 若换完发现这张 7 天 refresh_token 剩余已不足 36 小时，顺手尝试用 TGC 滚一张全新 7 天票
                    long remain = CheckinStore.refreshExp(c) - nowSec;
                    if (CheckinStore.refreshExp(c) > 0L && remain < 36L * 3600L && !bestAvailableTgc(c).isEmpty()) {
                        try {
                            silentRenewWithTgc(c, 3, false, System.currentTimeMillis() + 7000L);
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
                refreshDeadReason = new NeedLogin("7天刷新凭证已到期，请重新完成一次统一认证");
                CheckinStore.addLog(c, "检测到7天刷新令牌已过有效期，启动统一认证自动换票…");
            }

            // refresh_token 已满 7 天失效（或不存在）→ 启用 CAS TGC 静默重走 SSO 换取全新 7 天令牌
            String tgc = bestAvailableTgc(c);
            if (!tgc.isEmpty()) {
                int tries = backgroundFast ? 5 : 10;
                long budgetMs = backgroundFast ? 14000L : 32000L;
                try {
                    silentRenewWithTgc(c, tries, !backgroundFast, System.currentTimeMillis() + budgetMs);
                    String freshAt = CheckinStore.accessToken(c);
                    if (!freshAt.isEmpty()) {
                        CheckinStore.addLog(c, "自动换票成功：已免密续签全新 7 天打卡令牌");
                        return freshAt;
                    }
                } catch (NeedLogin deadTgc) {
                    throw deadTgc;
                } catch (Exception jitterErr) {
                    // 注意：如果 TGC 仍活着但学校网关临时抽风超时，抛出普通异常让后台 25 秒重试链继续接力，不要误判为死会话！
                    throw new Exception("自动续签遇到学校网关繁忙（" + scrubJwt(jitterErr.getMessage()) + "），稍后将自动重试");
                }
            }

            if (refreshDeadReason != null) {
                throw refreshDeadReason;
            }
            throw new NeedLogin("尚未绑定登录或登录已到期，请重新完成一次统一身份认证");
        }
    }

    public static String refresh(Context c, String rt) throws Exception {
        String q = "tenantId=000000&refresh_token=" + URLEncoder.encode(rt, "UTF-8")
                + "&grant_type=refresh_token&scope=all";
        JSONObject j = postOAuthJson(CheckinCore.BASE + "/api/flySource-auth/oauth/token?" + q, null, 12000);
        String at = j.optString("access_token", "");
        if (at.isEmpty()) {
            throw new NeedLogin("刷新令牌已过期，请重新完成统一身份认证");
        }
        String rt2 = j.optString("refresh_token", rt);
        CheckinStore.saveTokens(c, at, rt2, j.optLong("expires_in", 3599L), jwtExp(at), jwtExp(rt2));
        return at;
    }

    // ---------- CAS TGC 保活与提前无感换票（防闲置回收 + 跨越 7 天硬限制） ----------
    public static void touchAndProactiveRenewAsync(final Context ctx) {
        if (ctx == null || !CheckinStore.isLoggedIn(ctx)) return;
        final Context app = ctx.getApplicationContext();
        if (System.currentTimeMillis() - CheckinStore.lastTouch(app) < TOUCH_MIN_GAP_MS) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                touchAndProactiveRenewSync(app);
            }
        }).start();
    }

    public static void touchAndProactiveRenewSync(Context c) {
        synchronized (AUTH_LOCK) {
            syncNewestTgcFromWebView(c);
            String tgc = bestAvailableTgc(c);
            if (tgc.isEmpty()) return;

            long now = System.currentTimeMillis();
            if (now - CheckinStore.lastTouch(c) < TOUCH_MIN_GAP_MS) return;

            try {
                HttpReply mr = getRef(loginPageUrl(), "TGC=" + tgc, CAS + "/", 10000);
                CheckinStore.setLastTouch(c, now);
                String rotated = cookieValue(mr.cookies, "TGC");
                if (!rotated.isEmpty()) {
                    tgc = rotated;
                    persistTgcBothWays(c, rotated);
                }

                if (mr.status == 302 && mr.location.contains("ticket=ST-")) {
                    // CAS 会话健康存活！检查 refresh_token 是否进入最后 72 小时窗口（第 4~7 天），若是则顺手利用这张现成 ST 票换新 7 天令牌
                    long nowSec = now / 1000L;
                    long rExp = CheckinStore.refreshExp(c);
                    if (rExp == 0L) rExp = jwtExp(CheckinStore.refreshToken(c));
                    boolean needRoll = CheckinStore.refreshToken(c).isEmpty()
                            || (rExp > 0L && (rExp - nowSec) < PROACTIVE_RENEW_SEC);
                    if (needRoll) {
                        StringBuilder outTgc = new StringBuilder(tgc);
                        try {
                            String platTgc = fetchTgc(mr.location, tgc, 3, outTgc, false, now + 9000L);
                            persistTgcBothWays(c, outTgc.toString());
                            exchangeOAuthToken(c, platTgc, 10000);
                            CheckinStore.addLog(c, "后台无感续签：已提前换发全新 7 天有效期令牌");
                        } catch ( Throwable ignored) {
                            // 网关偶发抖动无需告警，90 分钟后下一次保活会继续顺手尝试（72 小时内有近 48 次机会）
                        }
                    }
                } else if (mr.status == 200 || mr.status == 302) {
                    // CAS 明确拒绝了旧 TGC（返回 200 登录页）
                    purgeDeadTgc(c, tgc);
                    CheckinStore.addLog(c, "统一认证根会话已自然到期，待当前令牌到期后需重新认证");
                }
            } catch (Throwable ignored) {
                // 离线或弱网忽略，等下次恢复网络再保活
            }
        }
    }

    private static void silentRenewWithTgc(Context c, int maxTries, boolean backoff, long deadlineMs) throws Exception {
        String savedTgc = CheckinStore.casTgc(c);
        String webTgc = extractWebViewCasTgc();
        String tgc = !savedTgc.isEmpty() ? savedTgc : webTgc;
        if (tgc.isEmpty()) {
            throw new NeedLogin("登录凭证已到期，请点击重新认证");
        }
        StringBuilder updatedTgc = new StringBuilder(tgc);
        String platformTgc;
        try {
            platformTgc = fetchTgc("", tgc, maxTries, updatedTgc, backoff, deadlineMs);
        } catch (NeedLogin nl) {
            purgeDeadTgc(c, tgc);
            // 若本地旧 TGC 已死，但 WebView 恰好存有另一张更新的 TGC，再自动尝试一次 WebView TGC
            if (!webTgc.isEmpty() && !webTgc.equals(tgc)) {
                updatedTgc.setLength(0);
                updatedTgc.append(webTgc);
                try {
                    platformTgc = fetchTgc("", webTgc, Math.max(2, maxTries / 2), updatedTgc, backoff, deadlineMs);
                } catch (NeedLogin nl2) {
                    purgeDeadTgc(c, webTgc);
                    throw nl2;
                }
            } else {
                throw nl;
            }
        }
        persistTgcBothWays(c, updatedTgc.toString());
        int remainMs = deadlineMs > 0
                ? (int) Math.max(5000L, Math.min(15000L, deadlineMs - System.currentTimeMillis()))
                : 15000;
        exchangeOAuthToken(c, platformTgc, remainMs);
        CheckinStore.setLastTouch(c, System.currentTimeMillis());
    }

    // ---------- WebView 与本地存储的双向 TGC 同步 ----------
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

    private static void syncNewestTgcFromWebView(Context c) {
        String webTgc = extractWebViewCasTgc();
        if (!webTgc.isEmpty() && CheckinStore.casTgc(c).isEmpty()) {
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

    /** 清理已被 CAS 明确拒绝的过期 TGC（同步清除本地存储与 WebView 同值僵尸 Cookie，防止死循环复活） */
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

    // ---------- 交互式登录通道一：从 WebView 统一身份认证（CAS TGC）绑定 ----------
    public static void loginWithCasTgc(Context c, String tgcSess, String labelHint) throws Exception {
        if (tgcSess == null || tgcSess.isEmpty()) {
            throw new Exception("未检测到统一认证会话票据（TGC）");
        }
        synchronized (AUTH_LOCK) {
            CheckinStore.saveCasTgc(c, tgcSess);
            StringBuilder updated = new StringBuilder(tgcSess);
            String tgc;
            try {
                tgc = fetchTgc("", tgcSess, 19, updated, true, 0L);
            } catch (NeedLogin nl) {
                purgeDeadTgc(c, tgcSess);
                throw nl;
            }
            exchangeOAuthToken(c, tgc, 20000);
            persistTgcBothWays(c, updated.toString());
            CheckinStore.setLastTouch(c, System.currentTimeMillis());
            String lbl = (labelHint != null && !labelHint.isEmpty()) ? labelHint : "统一身份认证已互通";
            CheckinStore.setAccountInfo(c, lbl, "cas_sso");
            CheckinStore.addLog(c, "统一认证绑定成功（已开启 CAS 会话保活与 7 天令牌自动续签）");
            CheckinScheduler.scheduleAll(c);
        }
    }

    // ---------- 交互式登录通道二：页内手机号 + 短信验证码直连 ----------
    private static String loginPageUrl() throws Exception {
        return CAS + "/cas/login?service=" + URLEncoder.encode(SERVICE, "UTF-8");
    }

    public static void loginSendSms(String phone) throws Exception {
        HttpReply page = getRef(loginPageUrl(), null, null, 15000);
        Matcher m = Pattern.compile("name=\"execution\" value=\"([^\"]+)\"").matcher(page.body);
        if (!m.find()) {
            throw new Exception("CAS 登录页解析失败（未找到 execution）");
        }
        Session.execution = m.group(1);
        String cookies = page.cookies;
        HttpReply qr = getRef(CAS + "/cas/qr/qrcode?r=" + System.currentTimeMillis(), cookies, null, 15000);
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

        synchronized (AUTH_LOCK) {
            StringBuilder updated = new StringBuilder(tgcSess);
            String tgc = fetchTgc(r.location, tgcSess, 19, updated, true, 0L);
            exchangeOAuthToken(c, tgc, 20000);
            persistTgcBothWays(c, updated.toString());
            CheckinStore.setLastTouch(c, System.currentTimeMillis());
            CheckinStore.setPhone(c, phone);
            CheckinStore.setAccountInfo(c, maskPhone(phone) + "（已同步课表SSO）", "sms");
            CheckinStore.addLog(c, "短信认证成功（" + maskPhone(phone) + "，已保存根会话供跨周自动续签）");
            CheckinScheduler.scheduleAll(c);
        }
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

    /**
     * 走 CAS → 学工网关换票跳转链提取平台 tgc：
     * - 实时捕获 CAS 可能轮换的新 TGC Cookie 写回 tgcOut；
     * - 严格区分「CAS 根会话真失效（HTTP 200 登录页）」与「学工网关偶发随机抖动」。
     */
    private static String fetchTgc(String firstTicket, String tgcSess, int maxTries,
                                   StringBuilder tgcOut, boolean backoff, long deadlineMs) throws Exception {
        int[] sleeps = {700, 700, 1000, 1000, 1500, 1500, 2000, 2000, 3000, 3000,
                4000, 4000, 5000, 5000, 5000, 6000, 6000, 8000};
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
                HttpReply mr = getRef(loginPageUrl(), "TGC=" + tgcSess, CAS + "/", perReqTimeout);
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
                        break; // CAS 明确要求重新输密码登录，不再盲目重试
                    }
                    if (i + 1 < tries && backoff) {
                        sleepInterruptibly(sleeps[Math.min(i, sleeps.length - 1)]);
                    }
                    continue;
                }
            }

            HttpReply h1 = getRef(ticket, null, CAS + "/", perReqTimeout);
            Matcher m1 = Pattern.compile("tgc=([A-Za-z0-9\\-_]+)").matcher(h1.location);
            if (m1.find()) {
                tgc = m1.group(1);
                break;
            }
            String s1 = cookieValue(h1.cookies, "JSESSIONID");
            HttpReply h2 = getRef(CheckinCore.BASE + "/api/flySource-cas/casLogin",
                    s1.isEmpty() ? null : "JSESSIONID=" + s1, CAS + "/", perReqTimeout);
            Matcher m2 = Pattern.compile("tgc=([A-Za-z0-9\\-_]+)").matcher(h2.location);
            if (m2.find()) {
                tgc = m2.group(1);
                break;
            }
            last = "（第 " + (i + 1) + " 次网关换票 HTTP " + h2.status + "）";
            ticket = ""; // ST 票据一次性，下一轮用 TGC 重新签发
            if (i + 1 < tries && backoff) {
                sleepInterruptibly(sleeps[Math.min(i, sleeps.length - 1)]);
            }
        }

        if (tgc.isEmpty()) {
            if (sessionDead) {
                throw new NeedLogin("统一认证登录会话已到期，请点击「重新认证」登录一次");
            }
            throw new Exception("学工平台换票繁忙" + last);
        }
        return tgc;
    }

    private static void sleepInterruptibly(long ms) throws Exception {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Exception("换票已取消");
        }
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

    private static HttpReply postForm(String url, String formBody, String cookies, boolean ajax) throws Exception {
        HttpURLConnection c = open(url, "POST", cookies, 15000);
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

    /** OAuth 专用请求：精准识别 400/401 invalid_token / invalid_grant 为 NeedLogin，不再误抛普通网络异常 */
    private static JSONObject postOAuthJson(String url, String referer, int timeoutMs) throws Exception {
        HttpURLConnection c = open(url, "POST", null, timeoutMs);
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", CheckinSecrets.BASIC);
        c.setRequestProperty("Tenant-Id", "000000");
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
        c.setRequestProperty("Origin", CheckinCore.BASE);
        c.setRequestProperty("Referer", referer != null ? referer : (CheckinCore.BASE + "/"));
        c.setFixedLengthStreamingMode(0);
        c.getOutputStream().close();

        HttpReply r = collect(c);
        String bodyTrim = r.body == null ? "" : r.body.trim();

        if (r.status == 400 || r.status == 401 || r.status == 403) {
            String lower = bodyTrim.toLowerCase();
            if (r.status == 401
                    || lower.contains("invalid_token")
                    || lower.contains("invalid_grant")
                    || lower.contains("expired")) {
                throw new NeedLogin("登录刷新凭证已到期（HTTP " + r.status + "），请重新完成一次统一认证");
            }
            throw new Exception("认证接口拒绝（HTTP " + r.status + "）：" + hintText(bodyTrim));
        }
        if (r.status >= 400) {
            throw new Exception("学工认证服务异常（HTTP " + r.status + "），请稍后重试");
        }
        if (bodyTrim.startsWith("<") || !bodyTrim.startsWith("{")) {
            throw new Exception("学工认证网关返回非 JSON 响应（HTTP " + r.status + "）");
        }
        JSONObject j = new JSONObject(bodyTrim);
        if (j.has("error") && ("invalid_token".equals(j.optString("error"))
                || "invalid_grant".equals(j.optString("error")))) {
            throw new NeedLogin("登录刷新凭证已到期，请重新完成一次统一认证");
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
