package cn.dsh.kebiao;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.OutputStream;
import java.lang.ref.WeakReference;

import cn.dsh.kebiao.checkin.CheckinAuth;
import cn.dsh.kebiao.checkin.CheckinCore;
import cn.dsh.kebiao.checkin.CheckinNotify;
import cn.dsh.kebiao.checkin.CheckinScheduler;
import cn.dsh.kebiao.checkin.CheckinStore;

public class MainActivity extends Activity {

    private static final int REQ_PORTAL = 1001;
    private static final int REQ_NOTIF_PERM = 1002;
    private static final int REQ_SAVE_DOC = 1003;

    private static WeakReference<MainActivity> activeInstance;

    private WebView webView;
    private WebView silentWeb;
    private boolean silentDone = false;
    private boolean pageReady = false;
    private String pendingOpenTab = null;
    private byte[] pendingSaveBytes;

    private android.widget.FrameLayout host;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

    public static void notifyCheckinUpdatedFromBg() {
        MainActivity inst = activeInstance != null ? activeInstance.get() : null;
        if (inst != null) {
            inst.pushCheckinStateToWeb(true);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<MainActivity>(this);
        Diag.init(this);
        Diag.add("main", "onCreate");
        CheckinNotify.ensureChannels(this);
        CheckinScheduler.scheduleAll(this);
        captureIntentTab(getIntent());

        webView = new WebView(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setDatabaseEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        webView.setOverScrollMode(android.view.View.OVER_SCROLL_NEVER);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                flushPendingTab();
            }
        });
        enableEdgeToEdge();
        applyBarStyle(false);
        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.loadUrl("file:///android_asset/index.html");

        host = new android.widget.FrameLayout(this);
        host.setBackgroundColor(android.graphics.Color.parseColor("#F4F5F7"));
        host.addView(webView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(host);
        applyInsetsFromWindow(0);

        webView.setOnApplyWindowInsetsListener(new android.view.View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(android.view.View v, android.view.WindowInsets insets) {
                int top, bottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sb = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                            | android.view.WindowInsets.Type.displayCutout());
                    top = sb.top;
                    bottom = sb.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                pushInsets(top, bottom);
                return insets;
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        captureIntentTab(intent);
        flushPendingTab();
    }

    private void captureIntentTab(Intent it) {
        if (it == null) return;
        String tab = it.getStringExtra("openTab");
        if (tab != null && tab.length() > 0) {
            pendingOpenTab = tab;
            it.removeExtra("openTab");
        }
    }

    private void flushPendingTab() {
        if (!pageReady || webView == null || pendingOpenTab == null) return;
        final String t = pendingOpenTab;
        pendingOpenTab = null;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (webView != null) {
                    webView.evaluateJavascript("try{window.switchTab&&window.switchTab(" + JSONObject.quote(t) + ");}catch(e){}", null);
                }
            }
        });
    }

    public void pushCheckinStateToWeb(final boolean queryRemoteToo) {
        final String snap = CheckinStore.toStateJson(this);
        injectJsonCallback("__onCheckinStateUpdate", snap);
        if (queryRemoteToo && CheckinStore.isLoggedIn(this)) {
            runCheckinStatusQueryAsync();
        }
    }

    private void runCheckinStatusQueryAsync() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONObject out = new JSONObject();
                try {
                    CheckinCore.Res r = CheckinCore.queryStatusWithAutoRefresh(MainActivity.this, false);
                    if ("NET_ERR".equals(r.errCode)) {
                        out.put("ok", false);
                        out.put("msg", r.msg);
                    } else {
                        out.put("ok", true);
                        out.put("signed", r.ok);
                        out.put("msg", r.msg);
                        out.put("signTime", r.signTime);
                        if (r.ok) {
                            CheckinStore.setLast(MainActivity.this, true, r.msg, null, -1);
                        }
                    }
                } catch (CheckinAuth.NeedLogin nl) {
                    try {
                        out.put("ok", false);
                        out.put("needLogin", true);
                        out.put("msg", nl.getMessage());
                    } catch (Exception ignored) {}
                } catch (Exception e) {
                    try {
                        out.put("ok", false);
                        out.put("msg", CheckinAuth.scrubJwt(e.getMessage()));
                    } catch (Exception ignored) {}
                }
                try {
                    out.put("state", new JSONObject(CheckinStore.toStateJson(MainActivity.this)));
                } catch (Exception ignored) {}
                injectJsonCallback("__onCheckinQueryDone", out.toString());
            }
        }).start();
    }

    public class Bridge {
        @JavascriptInterface
        public void openPortal() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    destroySilentWeb();
                    Intent it = new Intent(MainActivity.this, PortalActivity.class);
                    it.putExtra("mode", "portal");
                    startActivityForResult(it, REQ_PORTAL);
                }
            });
        }

        /** 打开统一身份认证页（一次登录同时打通平安打卡与课表；可指定是否顺带同步课表） */
        @JavascriptInterface
        public void openUnifiedAuth(final boolean syncTimetableToo) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    destroySilentWeb();
                    Intent it = new Intent(MainActivity.this, PortalActivity.class);
                    it.putExtra("mode", "unified_auth");
                    it.putExtra("alsoSyncTimetable", syncTimetableToo);
                    startActivityForResult(it, REQ_PORTAL);
                }
            });
        }

        /** 后台静默同步门户课表：复用系统 WebView 同源登录态，过期自动通知前端回退登录页 */
        @JavascriptInterface
        public void silentSyncPortal() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    startSilentPortalSync();
                }
            });
        }

        /** 打开 WebVPN + 强智教务考试抓取专页（未登录时引导登录，登录后自动单点进入教务抓取考试 JSON） */
        @JavascriptInterface
        public void openExamPortal(final String term) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    destroySilentWeb();
                    Intent it = new Intent(MainActivity.this, PortalActivity.class);
                    it.putExtra("mode", "exams");
                    it.putExtra("examTerm", term == null ? "" : term);
                    startActivityForResult(it, REQ_PORTAL);
                }
            });
        }

        /** 后台静默同步教务考试信息：若 WebView 已有 WebVPN/教务会话则无感拉取，否则自动通知前端弹登录页 */
        @JavascriptInterface
        public void silentSyncExams(final String term) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    startSilentExamSync(term == null ? "" : term);
                }
            });
        }

        // ---------- 平安打卡原生桥接 ----------
        @JavascriptInterface
        public String getCheckinState() {
            return CheckinStore.toStateJson(MainActivity.this);
        }

        /** 尝试直接复用当前 WebView 已有的 CAS TGC 免输密码开通平安打卡 */
        @JavascriptInterface
        public void trySilentBindCheckin() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = new JSONObject();
                    try {
                        String tgc = CheckinAuth.extractWebViewCasTgc();
                        if (tgc.isEmpty()) {
                            res.put("ok", false);
                            res.put("needInteractive", true);
                            res.put("msg", "当前未检测到活跃的统一认证会话，请完成一次登录");
                        } else {
                            CheckinAuth.loginWithCasTgc(MainActivity.this, tgc, "统一身份认证（复用课表登录态）");
                            res.put("ok", true);
                            res.put("msg", "已复用课表统一认证会话，成功开通平安打卡自动续期");
                        }
                    } catch (Exception e) {
                        try {
                            res.put("ok", false);
                            res.put("needInteractive", true);
                            res.put("msg", e.getMessage());
                        } catch (Exception ignored) {}
                    }
                    try {
                        res.put("state", new JSONObject(CheckinStore.toStateJson(MainActivity.this)));
                    } catch (Exception ignored) {}
                    injectJsonCallback("__onCheckinLoginDone", res.toString());
                    if (res.optBoolean("ok", false)) {
                        runCheckinStatusQueryAsync();
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public void checkinSendSms(final String phone) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = new JSONObject();
                    try {
                        CheckinAuth.loginSendSms(phone != null ? phone.trim() : "");
                        res.put("ok", true);
                        res.put("msg", "验证码已发送，请注意查收短信");
                    } catch (Exception e) {
                        try {
                            res.put("ok", false);
                            res.put("msg", e.getMessage());
                        } catch (Exception ignored) {}
                    }
                    injectJsonCallback("__onCheckinSmsSent", res.toString());
                }
            }).start();
        }

        @JavascriptInterface
        public void checkinVerifySms(final String phone, final String code) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = new JSONObject();
                    try {
                        CheckinAuth.loginWithSms(MainActivity.this,
                                phone != null ? phone.trim() : "",
                                code != null ? code.trim() : "");
                        res.put("ok", true);
                        res.put("msg", "登录成功！已同时打通平安打卡自动续期与课表免密认证");
                    } catch (Exception e) {
                        try {
                            res.put("ok", false);
                            res.put("msg", e.getMessage());
                        } catch (Exception ignored) {}
                    }
                    try {
                        res.put("state", new JSONObject(CheckinStore.toStateJson(MainActivity.this)));
                    } catch (Exception ignored) {}
                    injectJsonCallback("__onCheckinLoginDone", res.toString());
                    if (res.optBoolean("ok", false)) {
                        runCheckinStatusQueryAsync();
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public String checkinLogout() {
            CheckinStore.clearTokens(MainActivity.this);
            CheckinScheduler.cancelAll(MainActivity.this);
            CheckinStore.addLog(MainActivity.this, "已退出平安打卡登录绑定");
            return CheckinStore.toStateJson(MainActivity.this);
        }

        @JavascriptInterface
        public void checkinQueryStatus() {
            runCheckinStatusQueryAsync();
        }

        @JavascriptInterface
        public void checkinRunNow() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    JSONObject out = new JSONObject();
                    try {
                        CheckinCore.Res r = CheckinCore.runWithAutoRefresh(MainActivity.this, true, false,
                                new CheckinCore.StepListener() {
                            @Override
                            public void onStep(String action, String detail) {
                                try {
                                    JSONObject prog = new JSONObject();
                                    prog.put("action", action);
                                    prog.put("detail", detail);
                                    injectJsonCallback("__onCheckinProgress", prog.toString());
                                } catch (Exception ignored) {}
                            }
                        });
                        CheckinStore.setLast(MainActivity.this, r.ok, r.msg, r.roomName, r.dist, r.errCode, r.errMsg);
                        CheckinStore.addRecord(MainActivity.this, r.ok, r.msg, r.errCode, r.errMsg);
                        CheckinStore.addLog(MainActivity.this, "手动打卡：" + r.msg);
                        out.put("ok", r.ok);
                        out.put("msg", r.msg);
                        out.put("errCode", r.errCode);
                        out.put("errMsg", r.errMsg);
                        out.put("dist", r.dist);
                    } catch (CheckinAuth.NeedLogin nl) {
                        String m = nl.getMessage();
                        CheckinStore.setLast(MainActivity.this, false, m, null, -1, "401", m);
                        CheckinStore.addRecord(MainActivity.this, false, m, "401", m);
                        CheckinStore.addLog(MainActivity.this, "手动打卡：登录凭证已到期（401）");
                        try {
                            out.put("ok", false);
                            out.put("needLogin", true);
                            out.put("errCode", "401");
                            out.put("errMsg", m);
                            out.put("msg", m);
                        } catch (Exception ignored) {}
                    } catch (Exception e) {
                        String em = CheckinAuth.scrubJwt(e.getMessage() != null ? e.getMessage() : e.toString());
                        String m = "执行异常：" + em;
                        CheckinStore.setLast(MainActivity.this, false, m, null, -1, "NET_ERR", em);
                        CheckinStore.addRecord(MainActivity.this, false, m, "NET_ERR", em);
                        CheckinStore.addLog(MainActivity.this, "手动打卡：" + m);
                        try {
                            out.put("ok", false);
                            out.put("errCode", "NET_ERR");
                            out.put("errMsg", em);
                            out.put("msg", m);
                        } catch (Exception ignored) {}
                    }
                    try {
                        out.put("state", new JSONObject(CheckinStore.toStateJson(MainActivity.this)));
                    } catch (Exception ignored) {}
                    injectJsonCallback("__onCheckinRunDone", out.toString());
                }
            }).start();
        }

        @JavascriptInterface
        public String setCheckinPref(final String key, final boolean val) {
            if ("auto".equals(key)) {
                CheckinStore.setAuto(MainActivity.this, val);
                CheckinStore.addLog(MainActivity.this, "每日自动打卡 → " + (val ? "开启" : "关闭"));
                if (val) requestNotificationPermission();
            } else if ("recheck".equals(key)) {
                CheckinStore.setRecheck(MainActivity.this, val);
                CheckinStore.addLog(MainActivity.this, "22:35 终局复核 → " + (val ? "开启" : "关闭"));
            } else if ("heartbeat".equals(key)) {
                CheckinStore.setHeartbeat(MainActivity.this, val);
                CheckinStore.addLog(MainActivity.this, "后台15分钟心跳 → " + (val ? "开启" : "关闭"));
                if (!val) CheckinScheduler.cancelHeartbeat(MainActivity.this);
            } else if ("exitWarn".equals(key)) {
                CheckinStore.setExitWarn(MainActivity.this, val);
                CheckinStore.addLog(MainActivity.this, "退出后台提醒通知 → " + (val ? "开启" : "关闭"));
                if (val) requestNotificationPermission();
            }
            CheckinScheduler.scheduleAll(MainActivity.this);
            return CheckinStore.toStateJson(MainActivity.this);
        }

        @JavascriptInterface
        public void requestBatteryWhitelist() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (CheckinStore.isBatteryWhitelisted(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "已在电池优化白名单中（无限制）", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        i.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception e) {
                        try {
                            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                        } catch (Exception e2) {
                            Toast.makeText(MainActivity.this, "请在系统设置 → 电池中手动设为无限制", Toast.LENGTH_LONG).show();
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public void openAppSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                        i.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "无法打开应用详情页", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public String clearCheckinLogs() {
            CheckinStore.clearLogs(MainActivity.this);
            return CheckinStore.toStateJson(MainActivity.this);
        }

        // ---------- 原有课表与通用桥接 ----------
        @JavascriptInterface
        public String platform() {
            return "android-app";
        }

        @JavascriptInterface
        public void saveWidgetData(final String json) {
            try { TodayWidget.saveData(MainActivity.this, json); } catch (Throwable t) { Diag.addErr("widget", "save", t); }
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (Build.VERSION.SDK_INT >= 33) {
                        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF_PERM);
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public void testReminder() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF_PERM);
                        return;
                    }
                    ReminderReceiver.postTestNotification(MainActivity.this);
                }
            });
        }

        @JavascriptInterface
        public void saveOrShareFile(final String filename, final String mimeType, final String content) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        pendingSaveBytes = (content != null ? content : "").getBytes("UTF-8");
                        Intent it = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        it.addCategory(Intent.CATEGORY_OPENABLE);
                        it.setType(mimeType != null && mimeType.length() > 0 ? mimeType : "*/*");
                        it.putExtra(Intent.EXTRA_TITLE, filename != null ? filename : "huikebiao.txt");
                        startActivityForResult(it, REQ_SAVE_DOC);
                    } catch (Throwable t) {
                        Diag.addErr("main", "saveOrShareFile", t);
                        Toast.makeText(MainActivity.this, "调起系统保存失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void setBars(final int dark) {
            runOnUiThread(new Runnable() {
                @Override public void run() { applyBarStyle(dark == 1); }
            });
        }

        @JavascriptInterface
        public void log(String msg) {
            Diag.add("js", String.valueOf(msg));
        }

        @JavascriptInterface
        public String getDiag() {
            return Diag.dump();
        }

        @JavascriptInterface
        public void clearDiag() {
            Diag.clear();
        }

        @JavascriptInterface
        public void copyText(final String text) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("huikebiao", text));
                }
            });
        }
    }

    private void startSilentPortalSync() {
        Diag.add("silent", "开始静默门户同步");
        destroySilentWeb();
        silentDone = false;

        silentWeb = new WebView(this);
        WebSettings s = silentWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        silentWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, final String url) {
                if (silentDone || silentWeb == null) return;
                Diag.add("silent", "onPageFinished " + url);
                if (url != null && url.indexOf("cas.csuft.edu.cn") >= 0) {
                    finishSilentSync("{\"needLogin\":true,\"reason\":\"redirected_to_cas\"}");
                    return;
                }
                if (url != null && url.indexOf("portal.csuft.edu.cn") >= 0) {
                    view.evaluateJavascript(PortalScripts.HOOK_JS, null);
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (!silentDone && silentWeb != null) {
                                silentWeb.evaluateJavascript(PortalScripts.buildGrabJs("SilentPortalBridge"), null);
                            }
                        }
                    }, 350);
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (!silentDone && failingUrl != null && failingUrl.indexOf("portal.csuft.edu.cn") >= 0) {
                    finishSilentSync("{\"fatal\":\"网络错误: " + description + "\"}");
                }
            }
        });
        silentWeb.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void done(final String payload) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        finishSilentSync(payload);
                    }
                });
            }
        }, "SilentPortalBridge");

        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!silentDone) {
                    finishSilentSync("{\"needLogin\":true,\"reason\":\"timeout\"}");
                }
            }
        }, 15000);

        silentWeb.loadUrl("https://portal.csuft.edu.cn/main.html#/ScheduleCenter");
    }

    private void finishSilentSync(String payload) {
        if (silentDone) return;
        silentDone = true;
        destroySilentWeb();
        String safe = (payload != null && payload.length() > 0) ? payload : "{\"needLogin\":true}";
        Diag.add("silent", "完成 bytes=" + safe.length());
        injectJsonCallback("__onSilentPortalResult", safe);
    }

    private void startSilentExamSync(final String term) {
        Diag.add("silentExam", "开始静默教务考试同步 term=" + term);
        destroySilentWeb();
        silentDone = false;

        silentWeb = new WebView(this);
        WebSettings s = silentWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            if (cm != null) {
                cm.setAcceptCookie(true);
                if (Build.VERSION.SDK_INT >= 21) {
                    cm.setAcceptThirdPartyCookies(silentWeb, true);
                }
            }
        } catch (Throwable ignored) {}

        silentWeb.setWebViewClient(new WebViewClient() {
            private boolean grabTriggered = false;

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, final String url) {
                if (silentDone || silentWeb == null || url == null) return;
                Diag.add("silentExam", "onPageFinished " + url);
                if (url.indexOf("/cas/login") >= 0
                        || url.indexOf("/auth/login") >= 0
                        || url.indexOf("/jsxsd/xk/Login") >= 0) {
                    finishSilentExamSync("{\"needLogin\":true,\"reason\":\"redirected_to_login\"}");
                    return;
                }
                if (!grabTriggered && (url.indexOf("/jsxsd/framework/xsMain") >= 0 || url.indexOf("/jsxsd/xsks/") >= 0)) {
                    grabTriggered = true;
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (!silentDone && silentWeb != null) {
                                silentWeb.evaluateJavascript(
                                        PortalScripts.buildExamGrabJs("SilentExamBridge", term), null);
                            }
                        }
                    }, 250);
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (!silentDone && failingUrl != null
                        && (failingUrl.indexOf("webvpn.csuft.edu.cn") >= 0 || failingUrl.indexOf("jwxt.csuft.edu.cn") >= 0)) {
                    finishSilentExamSync("{\"needLogin\":true,\"reason\":\"net_err_" + errorCode + "\"}");
                }
            }
        });
        silentWeb.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void done(final String payload) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        finishSilentExamSync(payload);
                    }
                });
            }
        }, "SilentExamBridge");

        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!silentDone) {
                    finishSilentExamSync("{\"needLogin\":true,\"reason\":\"timeout\"}");
                }
            }
        }, 12000);

        silentWeb.loadUrl(PortalScripts.WEBVPN_JWXT_SSO);
    }

    private void finishSilentExamSync(String payload) {
        if (silentDone) return;
        silentDone = true;
        destroySilentWeb();
        String safe = (payload != null && payload.length() > 0) ? payload : "{\"needLogin\":true}";
        Diag.add("silentExam", "完成 bytes=" + safe.length());
        injectJsonCallback("__onSilentExamResult", safe);
    }

    private void destroySilentWeb() {
        if (silentWeb != null) {
            try {
                silentWeb.stopLoading();
                silentWeb.destroy();
            } catch (Throwable ignored) {}
            silentWeb = null;
        }
    }

    private void injectJsonCallback(final String fnName, final String text) {
        if (webView == null || text == null) return;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (webView == null) return;
                final int CHUNK = 120000;
                webView.evaluateJavascript("window.__portalBuf = '';", null);
                for (int i = 0; i < text.length(); i += CHUNK) {
                    String part = text.substring(i, Math.min(text.length(), i + CHUNK));
                    String q;
                    try { q = JSONObject.quote(part); } catch (Exception e) { return; }
                    webView.evaluateJavascript("window.__portalBuf += " + q + ";", null);
                }
                webView.evaluateJavascript(
                    "try{ window." + fnName + " && window." + fnName + "(window.__portalBuf); }catch(e){ console.error(e); }",
                    null);
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF_PERM && webView != null) {
            boolean ok = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            webView.evaluateJavascript("window.__onNotifPermResult && window.__onNotifPermResult(" + ok + ");", null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PORTAL && resultCode == RESULT_OK && data != null) {
            boolean bound = data.getBooleanExtra("checkinBound", false);
            String path = data.getStringExtra("payloadPath");
            if (path != null) {
                try {
                    String payload = readFile(path);
                    if (payload != null && payload.length() > 0) {
                        Diag.add("main", "读到大 JSON " + payload.length() + " 字节");
                        injectJsonCallback("__importPortal", payload);
                    }
                } catch (Throwable ignored) {}
            }
            String examPath = data.getStringExtra("examPayloadPath");
            if (examPath != null) {
                try {
                    String examPayload = readFile(examPath);
                    if (examPayload != null && examPayload.length() > 0) {
                        Diag.add("main", "读到考试 JSON " + examPayload.length() + " 字节");
                        injectJsonCallback("__importExams", examPayload);
                    }
                } catch (Throwable ignored) {}
            }
            if (bound || CheckinStore.isLoggedIn(this)) {
                pushCheckinStateToWeb(true);
            }
        } else if (requestCode == REQ_SAVE_DOC) {
            byte[] bytes = pendingSaveBytes;
            pendingSaveBytes = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && bytes != null) {
                Uri uri = data.getData();
                try {
                    OutputStream os = getContentResolver().openOutputStream(uri);
                    if (os != null) {
                        os.write(bytes);
                        os.flush();
                        os.close();
                        Toast.makeText(this, "文件已保存", Toast.LENGTH_SHORT).show();
                    }
                } catch (Throwable t) {
                    Diag.addErr("main", "saveDoc", t);
                    Toast.makeText(this, "保存失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
        }
    }

    private String readFile(String path) throws Exception {
        java.io.File f = new java.io.File(path);
        if (!f.exists()) return null;
        byte[] buf = new byte[(int) f.length()];
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n <= 0) break;
                off += n;
            }
        } finally {
            in.close();
        }
        return new String(buf, "UTF-8");
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    private void applyInsetsFromWindow(final int attempt) {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            android.view.WindowInsets wi = getWindow().getDecorView().getRootWindowInsets();
            if (wi == null) {
                if (attempt < 20) {
                    handler.postDelayed(new Runnable() {
                        @Override public void run() { applyInsetsFromWindow(attempt + 1); }
                    }, 100);
                }
                return;
            }
            android.graphics.Insets sb = wi.getInsets(
                android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout());
            if (host != null) host.setPadding(0, sb.top, 0, sb.bottom);
            Diag.add("main", "applyInsets top=" + sb.top + " bottom=" + sb.bottom + " attempt=" + attempt);
        } catch (Throwable t) {
            Diag.addErr("main", "applyInsetsFromWindow", t);
        }
    }

    private void enableEdgeToEdge() {
        try {
            android.view.Window w = getWindow();
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            } else {
                w.getDecorView().setSystemUiVisibility(
                    android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarContrastEnforced(false);
                w.setStatusBarContrastEnforced(false);
            }
            w.setStatusBarColor(android.graphics.Color.TRANSPARENT);
            w.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        } catch (Throwable t) {
            Diag.addErr("main", "enableEdgeToEdge", t);
        }
    }

    private int lastTop = -1, lastBottom = -1;

    private void pushInsets(int topPx, int bottomPx) {
        final float d = getResources().getDisplayMetrics().density;
        final int t = Math.round(topPx / d);
        final int b = Math.round(bottomPx / d);
        if (t == lastTop && b == lastBottom) return;
        lastTop = t; lastBottom = b;
        Diag.add("main", "insets top=" + t + " bottom=" + b);
        if (webView == null) return;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (webView == null) return;
                int topPxVal = Math.round(t * d);
                int botPxVal = Math.round(b * d);
                if (host != null) host.setPadding(0, topPxVal, 0, botPxVal);
            }
        });
    }

    private void applyBarStyle(boolean dark) {
        try {
            android.view.Window w = getWindow();
            int bg = dark ? android.graphics.Color.parseColor("#0F1216")
                          : android.graphics.Color.parseColor("#F4F5F7");
            int nav = dark ? android.graphics.Color.parseColor("#10141A")
                           : android.graphics.Color.parseColor("#FAFBFC");
            if (Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarContrastEnforced(false);
            }
            w.setStatusBarColor(bg);
            w.setNavigationBarColor(nav);
            w.getDecorView().setBackgroundColor(bg);
            if (host != null) host.setBackgroundColor(bg);
            android.view.View v = w.getDecorView();
            int flags = v.getSystemUiVisibility();
            if (dark) flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                if (dark) flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                else flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            v.setSystemUiVisibility(flags);
        } catch (Throwable t) {
            Diag.addErr("main", "applyBarStyle", t);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        CheckinScheduler.cancelHeartbeat(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyInsetsFromWindow(0);
        CheckinScheduler.scheduleAll(this);
        CheckinAuth.touchAndProactiveRenewAsync(this);
        TodayWidget.refreshAll(this);
        if (pageReady && webView != null) {
            pushCheckinStateToWeb(false);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        CheckinScheduler.armHeartbeat(this);
    }

    @Override
    protected void onDestroy() {
        Diag.add("main", "onDestroy");
        if (isFinishing()) {
            CheckinNotify.closed(this);
        }
        if (activeInstance != null && activeInstance.get() == this) {
            activeInstance = null;
        }
        handler.removeCallbacksAndMessages(null);
        destroySilentWeb();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
