package cn.dsh.kebiao;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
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

import cn.dsh.kebiao.checkin.CheckinAuth;

public class PortalActivity extends Activity {

    private WebView web;
    private TextView hint;
    private LinearLayout overlay;
    private TextView overlayText;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean autoTried = false;
    private boolean autoMode = false;
    private int pollTries = 0;

    private boolean unifiedAuthMode = false;
    private boolean examMode = false;
    private String examTerm = "";
    private boolean examSsoJumped = false;
    private boolean examGrabbing = false;
    private boolean triedDirectCampusFallback = false;

    private boolean alsoSyncTimetable = true;
    private boolean checkinBindStarted = false;
    private boolean checkinBoundOk = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Diag.init(this);

        Intent launch = getIntent();
        String mode = launch != null ? launch.getStringExtra("mode") : null;
        unifiedAuthMode = "unified_auth".equals(mode);
        examMode = "exams".equals(mode);
        examTerm = (launch != null && launch.getStringExtra("examTerm") != null)
                ? launch.getStringExtra("examTerm") : "";
        alsoSyncTimetable = launch == null || launch.getBooleanExtra("alsoSyncTimetable", true);
        Diag.add("portal", "onCreate mode=" + (examMode ? "exams" : (unifiedAuthMode ? "unified_auth" : "portal"))
                + " syncTable=" + alsoSyncTimetable + " term=" + examTerm);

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
        if (examMode) {
            hint.setText("登录 WebVPN（融合门户账号）后自动跳转教务读取考试");
        } else if (unifiedAuthMode) {
            hint.setText("统一认证登录（自动打通平安打卡与课表）");
        } else {
            hint.setText("登录后自动同步课表并打通平安打卡");
        }
        hint.setTextSize(12);
        hint.setTextColor(Color.parseColor("#666C76"));
        hint.setSingleLine(true);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        hintLp.setMargins(dp(8), 0, dp(8), 0);

        Button imp = new Button(this);
        imp.setText(examMode ? "手动抓取" : (unifiedAuthMode && !alsoSyncTimetable ? "完成绑定" : "手动导入"));
        imp.setTextSize(13);
        imp.setAllCaps(false);
        imp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (examMode) {
                    handleManualExamClick();
                } else if (unifiedAuthMode && !alsoSyncTimetable) {
                    tryBindCheckinFromPage(true);
                } else {
                    autoMode = false;
                    showOverlay("正在同步课程与教学周信息…");
                    grab();
                }
            }
        });

        bar.addView(back);
        bar.addView(hint, hintLp);
        bar.addView(imp);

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
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                Diag.add("portal", "onPageFinished " + url);
                flushCookiesSafely();
                if (examMode) {
                    onExamPageFinished(view, url);
                    return;
                }
                if (url != null && url.indexOf("portal.csuft.edu.cn") >= 0) {
                    view.evaluateJavascript(PortalScripts.HOOK_JS, null);
                    if (unifiedAuthMode && !alsoSyncTimetable) {
                        tryBindCheckinFromPage(false);
                    } else {
                        trySilentBindCheckinInBackground();
                        startLoginWatch();
                    }
                } else if (!unifiedAuthMode) {
                    startLoginWatch();
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                Diag.add("portal", "onReceivedError " + errorCode + " " + description + " " + failingUrl);
                if (examMode && failingUrl != null) {
                    if (failingUrl.indexOf("webvpn.csuft.edu.cn") >= 0 && !triedDirectCampusFallback) {
                        triedDirectCampusFallback = true;
                        Diag.add("portal", "WebVPN 连接异常，尝试校内直连教务 SSO");
                        hint.setText("正在尝试校内直连教务系统…");
                        view.loadUrl(PortalScripts.DIRECT_JWXT_SSO);
                    } else if (failingUrl.indexOf("jwxt.csuft.edu.cn") >= 0) {
                        hideOverlay();
                        hint.setText("教务连接未响应，请确认已登录 WebVPN 后点右侧重试");
                    }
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
        overlay.setBackgroundColor(Color.parseColor("#CC000000"));
        overlay.setVisibility(View.GONE);
        ProgressBar pb = new ProgressBar(this);
        overlayText = new TextView(this);
        overlayText.setText(examMode ? "正在读取教务考试安排…" : "正在同步课程与教学周信息…");
        overlayText.setTextColor(Color.WHITE);
        overlayText.setTextSize(15);
        overlayText.setPadding(dp(24), 0, dp(24), 0);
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

        String entryUrl;
        if (examMode) {
            entryUrl = PortalScripts.WEBVPN_HOME;
        } else if (unifiedAuthMode) {
            entryUrl = CheckinAuth.PORTAL_CAS_ENTRY;
        } else {
            entryUrl = "https://portal.csuft.edu.cn/main.html#/ScheduleCenter";
        }
        web.loadUrl(entryUrl);
    }

    private void flushCookiesSafely() {
        try {
            CookieManager cm = CookieManager.getInstance();
            if (cm != null) cm.flush();
        } catch (Throwable ignored) {}
    }

    /** 考试抓取模式下的页面路由状态机：WebVPN 登录 → 教务 SSO 单点登录 → 自动读取考试 JSON */
    private void onExamPageFinished(WebView view, String url) {
        if (url == null || isFinishing()) return;
        trySilentBindCheckinInBackground();

        if (url.indexOf("webvpn.csuft.edu.cn/site-nav") >= 0) {
            if (!examSsoJumped) {
                examSsoJumped = true;
                hint.setText("已登录 WebVPN，正在单点登录教务系统…");
                showOverlay("已通过 WebVPN 认证，正在进入教务系统抓取考试…");
                view.loadUrl(PortalScripts.WEBVPN_JWXT_SSO);
            }
            return;
        }

        if (url.indexOf("/jsxsd/framework/xsMain") >= 0 || url.indexOf("/jsxsd/xsks/") >= 0) {
            if (!examGrabbing) {
                grabExams(true);
            }
            return;
        }

        if (url.indexOf("/cas/login") >= 0
                || url.indexOf("/auth/login") >= 0
                || url.indexOf("/jsxsd/xk/Login") >= 0
                || url.endsWith("/jsxsd/")
                || url.endsWith("/jsxsd")) {
            examGrabbing = false;
            hideOverlay();
            hint.setText("请完成统一身份认证登录，成功后自动读取考试信息");
        }
    }

    private void handleManualExamClick() {
        if (web == null) return;
        String cur = web.getUrl();
        if (cur != null && cur.indexOf("/jsxsd/") >= 0
                && cur.indexOf("/cas/login") < 0
                && cur.indexOf("/auth/login") < 0) {
            grabExams(false);
        } else if (cur != null && cur.indexOf("webvpn.csuft.edu.cn/site-nav") >= 0) {
            examSsoJumped = true;
            showOverlay("正在进入教务系统抓取考试…");
            web.loadUrl(PortalScripts.WEBVPN_JWXT_SSO);
        } else {
            Toast.makeText(this, "请先在页面中完成登录，进入教务后将自动抓取考试信息", Toast.LENGTH_SHORT).show();
        }
    }

    private void grabExams(boolean auto) {
        if (web == null) return;
        examGrabbing = true;
        autoMode = auto;
        Diag.add("portal", "grabExams 开始 auto=" + auto + " term=" + examTerm);
        hint.setText("正在读取教务考试安排…");
        showOverlay("已进入教务系统，正在拉取考试时间与考场信息…");
        web.evaluateJavascript(PortalScripts.buildExamGrabJs("PortalBridge", examTerm), null);
    }

    /** 课表导入模式下：顺带把刚登录的 CAS TGC 在后台静默绑定到平安打卡（不阻塞课表导入） */
    private void trySilentBindCheckinInBackground() {
        if (checkinBindStarted) return;
        final String tgc = CheckinAuth.extractWebViewCasTgc();
        if (tgc.isEmpty()) return;
        checkinBindStarted = true;
        final Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CheckinAuth.loginWithCasTgc(appCtx, tgc, "统一身份认证（与课表互通）");
                    checkinBoundOk = true;
                    MainActivity.notifyCheckinUpdatedFromBg();
                } catch (Exception e) {
                    Diag.add("portal", "顺带绑定平安打卡未完成: " + e.getMessage());
                }
            }
        }).start();
    }

    /** 统一认证专场模式（仅绑定登录态 + 刷新门户会话，不重抓课表） */
    private void tryBindCheckinFromPage(final boolean manualClick) {
        if (checkinBindStarted && !manualClick) return;
        final String tgc = CheckinAuth.extractWebViewCasTgc();
        if (tgc.isEmpty()) {
            if (manualClick) {
                Toast.makeText(this, "请先在页面中完成统一身份认证登录", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        checkinBindStarted = true;
        showOverlay("已通过统一身份认证，正在开通平安打卡自动续期…\n（遇学校网关抖动会自动重试，请稍候）");
        final Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String err = null;
                try {
                    CheckinAuth.loginWithCasTgc(appCtx, tgc, "统一身份认证（与课表互通）");
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final String fErr = err;
                try { Thread.sleep(800); } catch (InterruptedException ignored) {}
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        if (fErr == null) {
                            checkinBoundOk = true;
                            Intent data = new Intent();
                            data.putExtra("checkinBound", true);
                            setResult(RESULT_OK, data);
                            finish();
                        } else {
                            checkinBindStarted = false;
                            hideOverlay();
                            hint.setText("换票未完成，可点右侧重试");
                            Toast.makeText(PortalActivity.this, fErr, Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    private final Runnable watchRunnable = new Runnable() {
        @Override public void run() {
            if (autoTried || examMode || web == null || isFinishing()) return;
            web.evaluateJavascript(
                "(function(){try{var t=localStorage.getItem('token')||'';return t.length>20?'1':'0'}catch(e){return '0'}})()",
                new ValueCallback<String>() {
                    @Override public void onReceiveValue(String v) {
                        if (v != null && v.indexOf("1") >= 0) {
                            autoTried = true;
                            autoMode = true;
                            Diag.add("portal", "检测到登录态，自动导入");
                            trySilentBindCheckinInBackground();
                            showOverlay("正在同步课程与教学周信息…");
                            handler.postDelayed(new Runnable() {
                                @Override public void run() { grab(); }
                            }, 500);
                        } else if (++pollTries < 120) {
                            handler.postDelayed(watchRunnable, 1000);
                        } else {
                            Diag.add("portal", "等待登录超时");
                            hint.setText("没检测到登录，可点右侧手动导入");
                        }
                    }
                });
        }
    };

    private void startLoginWatch() {
        if (autoTried || examMode || pollTries >= 120) return;
        handler.removeCallbacks(watchRunnable);
        handler.postDelayed(watchRunnable, 800);
    }

    private void showOverlay(String msg) {
        if (overlay != null) overlay.setVisibility(View.VISIBLE);
        if (overlayText != null && msg != null) overlayText.setText(msg);
    }

    private void hideOverlay() {
        if (overlay != null) overlay.setVisibility(View.GONE);
    }

    private void grab() {
        Diag.add("portal", "grab 开始 auto=" + autoMode);
        hint.setText("正在读取…");
        web.evaluateJavascript(PortalScripts.buildGrabJs("PortalBridge"), null);
    }

    public class ResultBridge {
        @JavascriptInterface
        public void done(final String payload) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    Diag.add("portal", "done exam=" + examMode + " payload=" + (payload == null ? "null" : payload.length() + "B"));
                    flushCookiesSafely();
                    if (payload == null || payload.length() < 10) {
                        examGrabbing = false;
                        hideOverlay();
                        hint.setText("没拿到数据，可重试");
                        Toast.makeText(PortalActivity.this, "没拿到数据，请确认已登录", Toast.LENGTH_SHORT).show();
                        autoMode = false;
                        return;
                    }
                    if (examMode) {
                        if (payload.indexOf("\"needLogin\":true") >= 0) {
                            examGrabbing = false;
                            hideOverlay();
                            hint.setText("教务会话未登录或已过期，请在页面完成登录");
                            if (!autoMode) {
                                Toast.makeText(PortalActivity.this, "请先在页面中完成教务登录", Toast.LENGTH_SHORT).show();
                            }
                            autoMode = false;
                            return;
                        }
                        try {
                            java.io.File f = new java.io.File(getCacheDir(), "exam-payload.json");
                            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
                            fos.write(payload.getBytes("UTF-8"));
                            fos.close();
                            Intent data = new Intent();
                            data.putExtra("examPayloadPath", f.getAbsolutePath());
                            data.putExtra("checkinBound", checkinBoundOk);
                            setResult(RESULT_OK, data);
                            finish();
                        } catch (Throwable t) {
                            examGrabbing = false;
                            Diag.addErr("portal", "写 exam payload 文件失败", t);
                            hideOverlay();
                            Toast.makeText(PortalActivity.this, "写入失败: " + t, Toast.LENGTH_LONG).show();
                        }
                        return;
                    }

                    if (autoMode && payload.indexOf("\"needLogin\":true") >= 0) {
                        hideOverlay();
                        hint.setText("登录已过期，请重新登录");
                        autoMode = false;
                        autoTried = false;
                        pollTries = 0;
                        if (web != null) {
                            web.evaluateJavascript("try{localStorage.removeItem('token');location.reload();}catch(e){}", null);
                        }
                        return;
                    }
                    trySilentBindCheckinInBackground();
                    try {
                        java.io.File f = new java.io.File(getCacheDir(), "portal-payload.json");
                        java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
                        fos.write(payload.getBytes("UTF-8"));
                        fos.close();
                        Intent data = new Intent();
                        data.putExtra("payloadPath", f.getAbsolutePath());
                        data.putExtra("checkinBound", checkinBoundOk);
                        setResult(RESULT_OK, data);
                        finish();
                    } catch (Throwable t) {
                        Diag.addErr("portal", "写 payload 文件失败", t);
                        hideOverlay();
                        hint.setText("写入失败");
                        Toast.makeText(PortalActivity.this, "写入失败: " + t, Toast.LENGTH_LONG).show();
                    }
                }
            });
        }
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
