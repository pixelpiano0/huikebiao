package cn.dsh.kebiao;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;

import cn.dsh.kebiao.checkin.CheckinAuth;
import cn.dsh.kebiao.checkin.CheckinStore;

/**
 * 统一身份认证全功能单次登录页：
 * 用户只需在学校 WebVPN 统一认证页完成一次登录，状态机自动依次完成：
 * 1) 学工一校通（平安打卡）跨平面签发 tgc → 换取 7 天令牌并激活 75 分钟会话保活；
 * 2) 融合门户（ScheduleCenter）唤醒日历并抓取 20 周课表、教学周及作息节次；
 * 3) 强智教务（jwxt）单点登录抓取本学期考试安排 + 原生一手课表兜底。
 */
public class PortalActivity extends Activity {

    private static final int STAGE_WAIT_LOGIN = 0;
    private static final int STAGE_SIMP = 1;
    private static final int STAGE_PORTAL = 2;
    private static final int STAGE_JWXT = 3;
    private static final int STAGE_DONE = 4;

    private WebView web;
    private TextView hint;
    private Button actionBtn;
    private LinearLayout overlay;
    private TextView overlayText;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int stage = STAGE_WAIT_LOGIN;

    private volatile boolean checkinBoundOk = false;
    private Thread checkinBindThread = null;
    private String portalPayloadPath = null;
    private boolean portalHasCourses = false;
    private String examPayloadPath = null;

    private int portalTokenPolls = 0;
    private boolean portalGrabFired = false;
    private boolean jwxtGrabFired = false;
    private boolean triedDirectJwxt = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Diag.init(this);
        Diag.add("portal", "onCreate unified single-login pipeline");

        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Color.parseColor("#F4F5F7"));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));
        bar.setBackgroundColor(Color.parseColor("#FFFFFF"));

        Button back = new Button(this);
        back.setText("返回");
        back.setTextSize(13);
        back.setAllCaps(false);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });

        hint = new TextView(this);
        hint.setText("登录一次统一身份认证，自动同步课表、考试与平安打卡");
        hint.setTextSize(12);
        hint.setTextColor(Color.parseColor("#666C76"));
        hint.setSingleLine(true);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        hintLp.setMargins(dp(8), 0, dp(8), 0);

        actionBtn = new Button(this);
        actionBtn.setText("刷新页面");
        actionBtn.setTextSize(13);
        actionBtn.setAllCaps(false);
        actionBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (web == null) return;
                if (stage == STAGE_WAIT_LOGIN) {
                    web.loadUrl(PortalScripts.WEBVPN_AUTH_LOGIN);
                } else {
                    Toast.makeText(PortalActivity.this, "正在自动同步全平台数据，请稍候…", Toast.LENGTH_SHORT).show();
                }
            }
        });

        bar.addView(back);
        bar.addView(hint, hintLp);
        bar.addView(actionBtn);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUserAgentString(s.getUserAgentString());
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm != null) {
                cm.setAcceptCookie(true);
                if (Build.VERSION.SDK_INT >= 21) {
                    cm.setAcceptThirdPartyCookies(web, true);
                }
            }
        } catch (Throwable ignored) {}

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (Build.VERSION.SDK_INT >= 21 && request != null && request.getUrl() != null) {
                    if (interceptSimpTgcIfPresent(view, request.getUrl().toString())) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return interceptSimpTgcIfPresent(view, url);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                interceptSimpTgcIfPresent(view, url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                Diag.add("portal", "stage=" + stage + " onPageFinished " + url);
                flushCookiesSafely();
                if (url == null || isFinishing() || stage == STAGE_DONE) return;

                if (interceptSimpTgcIfPresent(view, url)) {
                    return;
                }

                if (stage == STAGE_WAIT_LOGIN) {
                    if (url.indexOf("webvpn.csuft.edu.cn/site-nav") >= 0) {
                        onWebvpnAuthenticated();
                    }
                    return;
                }

                if (stage == STAGE_PORTAL) {
                    if (url.indexOf("portal-csuft-edu-cn") >= 0 || url.indexOf("portal.csuft.edu.cn") >= 0) {
                        if (url.indexOf("ticket=") >= 0 || url.indexOf("redirect=true") >= 0 || url.indexOf("path=") >= 0) {
                            Diag.add("portal", "门户处于 ticket 跳板页，等待落稳至 main.html");
                            return;
                        }
                        view.evaluateJavascript(PortalScripts.HOOK_JS, null);
                        startPortalTokenPoll();
                    }
                    return;
                }

                if (stage == STAGE_JWXT) {
                    if (!jwxtGrabFired
                            && url.indexOf("/jsxsd/") >= 0
                            && url.indexOf("sso.jsp") < 0
                            && url.indexOf("/cas/login") < 0
                            && url.indexOf("/auth/login") < 0) {
                        jwxtGrabFired = true;
                        // 已成功进入教务首页，重置充裕的抓取超时窗口（避免前面 SSO 跳转耗时挤占接口预算）
                        handler.removeCallbacks(stageTimeoutRunnable);
                        handler.postDelayed(stageTimeoutRunnable, 20000);
                        final boolean needKbFallback = !portalHasCourses;
                        handler.postDelayed(new Runnable() {
                            @Override public void run() {
                                if (web != null && stage == STAGE_JWXT && !isFinishing()) {
                                    web.evaluateJavascript(
                                            PortalScripts.buildJwxtSyncJs("PortalBridge", "", needKbFallback), null);
                                }
                            }
                        }, 300);
                    }
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                Diag.add("portal", "stage=" + stage + " err=" + errorCode + " " + description + " " + failingUrl);
                if (stage == STAGE_JWXT && failingUrl != null && !triedDirectJwxt
                        && failingUrl.indexOf("jwxt") >= 0) {
                    triedDirectJwxt = true;
                    view.loadUrl(PortalScripts.DIRECT_JWXT_SSO);
                }
            }
        });
        web.addJavascriptInterface(new ResultBridge(), "PortalBridge");

        content.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        content.addView(web, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER);
        overlay.setBackgroundColor(Color.parseColor("#D90F1216"));
        overlay.setVisibility(View.GONE);
        ProgressBar pb = new ProgressBar(this);
        overlayText = new TextView(this);
        overlayText.setText("正在同步全平台数据…");
        overlayText.setTextColor(Color.WHITE);
        overlayText.setTextSize(15);
        overlayText.setPadding(dp(28), 0, dp(28), 0);
        overlayText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tLp.setMargins(0, dp(14), 0, 0);
        overlay.addView(pb);
        overlay.addView(overlayText, tLp);

        root.addView(content, new FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(overlay, new FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);

        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top, bottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sb = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    top = sb.top;
                    bottom = sb.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                v.setPadding(0, top, 0, bottom);
                return insets;
            }
        });

        // 清空旧 WebView Cookie 后再打开登录页，彻底杜绝外层 WebVPN 未过期但内层 CAS 已过期的半死状态，并支持干净切换账号
        showOverlay("正在准备统一身份认证环境…");
        CheckinAuth.clearAllWebViewAuthCookies(new Runnable() {
            @Override
            public void run() {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing() || web == null) return;
                        hideOverlay();
                        web.loadUrl(PortalScripts.WEBVPN_AUTH_LOGIN);
                    }
                });
            }
        });
    }

    private void onWebvpnAuthenticated() {
        if (stage != STAGE_WAIT_LOGIN || isFinishing()) return;
        flushCookiesSafely();
        Context appCtx = getApplicationContext();
        CheckinAuth.syncSessionsFromWebView(appCtx);
        CheckinStore.markUnifiedLoginDone(appCtx);
        Diag.add("portal", "WebVPN + CAS 统一认证通过，启动三阶段全自动同步");
        enterStageSimp();
    }

    /** 阶段 1/3：通过 WebVPN 代理 CAS 免密签发学工平台 tgc 并换取 7 天打卡令牌 */
    private void enterStageSimp() {
        if (isFinishing() || web == null) return;
        stage = STAGE_SIMP;
        hint.setText("已认证 · 正在激活平安打卡自动续签（1/3）");
        showOverlay("统一认证成功！\n正在激活平安打卡跨周自动续签（1/3）…");
        handler.removeCallbacks(stageTimeoutRunnable);
        handler.postDelayed(stageTimeoutRunnable, 8500);
        web.loadUrl(PortalScripts.WEBVPN_CAS_SIMP_ENTRY);
    }

    private boolean interceptSimpTgcIfPresent(WebView view, String url) {
        if (url == null || stage != STAGE_SIMP) return false;
        final String platTgc = CheckinAuth.extractTgcParam(url);
        if (platTgc.isEmpty()) return false;

        Diag.add("portal", "成功截获学工平台 tgc，立即转后台换发 7 天令牌");
        handler.removeCallbacks(stageTimeoutRunnable);
        try { view.stopLoading(); } catch (Throwable ignored) {}
        flushCookiesSafely();
        final String vpnCookies = CheckinAuth.extractWebvpnCasCookies();
        final Context appCtx = getApplicationContext();

        checkinBindThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CheckinAuth.bindWithPlatformTgc(appCtx, platTgc, vpnCookies);
                    checkinBoundOk = true;
                    MainActivity.notifyCheckinUpdatedFromBg();
                } catch (Exception e) {
                    Diag.add("portal", "学工 OAuth 换票异常: " + e.getMessage());
                }
            }
        });
        checkinBindThread.start();

        handler.post(new Runnable() {
            @Override
            public void run() {
                enterStagePortal();
            }
        });
        return true;
    }

    /** 阶段 2/3：进入融合门户 ScheduleCenter 抓取课表、作息节次与教学周 */
    private void enterStagePortal() {
        if (isFinishing() || web == null || stage >= STAGE_PORTAL) return;
        stage = STAGE_PORTAL;
        portalTokenPolls = 0;
        portalGrabFired = false;
        portalHasCourses = false;
        hint.setText("正在同步课程表与教学周（2/3）");
        showOverlay("正在同步课程表与教学周信息（2/3）…");
        handler.removeCallbacks(stageTimeoutRunnable);
        handler.postDelayed(stageTimeoutRunnable, 18000);
        web.loadUrl(PortalScripts.WEBVPN_PORTAL_SCHEDULE);
    }

    private final Runnable portalTokenPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (stage != STAGE_PORTAL || portalGrabFired || web == null || isFinishing()) return;
            web.evaluateJavascript(
                PortalScripts.CHECK_PORTAL_TOKEN_JS,
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        if (stage != STAGE_PORTAL || portalGrabFired || web == null || isFinishing()) return;
                        if (v != null && v.indexOf("REFRESH") >= 0) {
                            Diag.add("portal", "门户旧 JWT 已到期，正在通过 CAS 会话免密刷新 token");
                            portalTokenPolls = 0;
                            handler.postDelayed(portalTokenPollRunnable, 600);
                        } else if (v != null && v.indexOf("1") >= 0) {
                            portalGrabFired = true;
                            Diag.add("portal", "门户 token 就绪，开始分块拉取学期课表数据");
                            web.evaluateJavascript(PortalScripts.buildGrabJs("PortalBridge"), null);
                        } else if (++portalTokenPolls < 28) {
                            handler.postDelayed(portalTokenPollRunnable, 400);
                        } else {
                            Diag.add("portal", "门户 token 等待超时，切入教务兜底阶段");
                            enterStageJwxt();
                        }
                    }
                });
        }
    };

    private void startPortalTokenPoll() {
        if (stage != STAGE_PORTAL || portalGrabFired) return;
        handler.removeCallbacks(portalTokenPollRunnable);
        handler.postDelayed(portalTokenPollRunnable, 350);
    }

    /** 阶段 3/3：单点登录强智教务系统，一次性拉取考试信息与原生 20 周一手课表兜底 */
    private void enterStageJwxt() {
        if (isFinishing() || web == null || stage >= STAGE_JWXT) return;
        stage = STAGE_JWXT;
        jwxtGrabFired = false;
        triedDirectJwxt = false;
        handler.removeCallbacks(portalTokenPollRunnable);
        hint.setText("正在同步教务考试信息（3/3）");
        showOverlay("正在进入教务系统同步考试安排（3/3）…");
        handler.removeCallbacks(stageTimeoutRunnable);
        handler.postDelayed(stageTimeoutRunnable, 22000);
        web.loadUrl(PortalScripts.WEBVPN_JWXT_SSO);
    }

    private final Runnable stageTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || stage == STAGE_DONE) return;
            if (stage == STAGE_SIMP) {
                Diag.add("portal", "阶段1(学工tgc跳转)超时，启动后台会话兜底绑定并进入阶段2");
                startFallbackSessionBindIfNeeded();
                enterStagePortal();
            } else if (stage == STAGE_PORTAL) {
                Diag.add("portal", "阶段2(融合门户)超时，自动切入阶段3教务一手课表兜底");
                enterStageJwxt();
            } else if (stage == STAGE_JWXT) {
                Diag.add("portal", "阶段3(强智教务)超时，结束并汇总已拿到的同步结果");
                completeUnifiedPipeline();
            }
        }
    };

    private void startFallbackSessionBindIfNeeded() {
        if (checkinBindThread != null) return;
        final Context appCtx = getApplicationContext();
        checkinBindThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CheckinAuth.loginWithAvailableSession(appCtx);
                    checkinBoundOk = true;
                    MainActivity.notifyCheckinUpdatedFromBg();
                } catch (Exception e) {
                    Diag.add("portal", "后台会话兜底绑定学工未完成: " + e.getMessage());
                }
            }
        });
        checkinBindThread.start();
    }

    private void completeUnifiedPipeline() {
        if (stage == STAGE_DONE || isFinishing()) return;
        stage = STAGE_DONE;
        handler.removeCallbacks(stageTimeoutRunnable);
        handler.removeCallbacks(portalTokenPollRunnable);
        flushCookiesSafely();
        CheckinAuth.syncSessionsFromWebView(getApplicationContext());
        showOverlay("正在汇总并写入同步结果…");

        new Thread(new Runnable() {
            @Override
            public void run() {
                if (checkinBindThread != null) {
                    try { checkinBindThread.join(4500); } catch (InterruptedException ignored) {}
                }
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        Intent data = new Intent();
                        data.putExtra("unifiedLogin", true);
                        data.putExtra("checkinBound", checkinBoundOk || CheckinStore.isLoggedIn(PortalActivity.this));
                        if (portalPayloadPath != null) {
                            data.putExtra("payloadPath", portalPayloadPath);
                        }
                        if (examPayloadPath != null) {
                            data.putExtra("examPayloadPath", examPayloadPath);
                        }
                        setResult(RESULT_OK, data);
                        finish();
                    }
                });
            }
        }).start();
    }

    public class ResultBridge {
        @JavascriptInterface
        public void donePortal(final String payload) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || stage != STAGE_PORTAL) return;
                    Diag.add("portal", "donePortal len=" + (payload == null ? 0 : payload.length()));
                    flushCookiesSafely();
                    if (payload != null && payload.length() > 10 && payload.indexOf("\"needLogin\":true") < 0) {
                        portalPayloadPath = writeCacheFile("portal-payload.json", payload);
                        portalHasCourses = payload.indexOf("\"courseDateCount\":0") < 0
                                && payload.indexOf("startDateStr") >= 0;
                    }
                    enterStageJwxt();
                }
            });
        }

        @JavascriptInterface
        public void doneJwxt(final String payload) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || stage != STAGE_JWXT) return;
                    Diag.add("portal", "doneJwxt len=" + (payload == null ? 0 : payload.length()));
                    flushCookiesSafely();
                    if (payload != null && payload.length() > 10 && payload.indexOf("\"needLogin\":true") < 0) {
                        examPayloadPath = writeCacheFile("exam-payload.json", payload);
                    }
                    completeUnifiedPipeline();
                }
            });
        }
    }

    private String writeCacheFile(String name, String content) {
        try {
            File f = new File(getCacheDir(), name);
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(content.getBytes("UTF-8"));
            fos.close();
            return f.getAbsolutePath();
        } catch (Throwable t) {
            Diag.addErr("portal", "writeCacheFile " + name, t);
            return null;
        }
    }

    private void flushCookiesSafely() {
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm != null) cm.flush();
        } catch (Throwable ignored) {}
    }

    private void showOverlay(String msg) {
        if (overlay != null) overlay.setVisibility(View.VISIBLE);
        if (overlayText != null && msg != null) overlayText.setText(msg);
    }

    private void hideOverlay() {
        if (overlay != null) overlay.setVisibility(View.GONE);
    }

    @Override
    protected void onDestroy() {
        flushCookiesSafely();
        handler.removeCallbacksAndMessages(null);
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
