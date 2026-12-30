package cn.dsh.kebiao;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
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
    private static final int REQ_CK_CHAIN_NOTIF_PERM = 1011;
    private static final int REQ_CK_CHAIN_NOTIF_SETTINGS = 1012;
    private static final int REQ_CK_CHAIN_BATTERY = 1013;
    private static final int REQ_CK_CHAIN_EXACT_ALARM = 1014;
    private static final int REQ_INSTALL_UNKNOWN_APP = 1021;

    private static WeakReference<MainActivity> activeInstance;

    private WebView webView;
    private WebView silentWeb;
    private boolean silentDone = false;
    private boolean pageReady = false;
    private boolean activityResumed = false;
    private boolean startupUpdateChecked = false;
    private boolean pendingReadyUpdatePrompt = false;
    private boolean pendingInstallAfterUnknownPerm = false;
    private long lastBackgroundAtMs = 0L;
    private boolean launchingInternalChild = false;
    private String pendingOpenTab = null;
    private boolean pendingAutoSync = false;
    private byte[] pendingSaveBytes;
    private int ckPermChainStep = 0;

    private android.widget.FrameLayout host;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());

    public static MainActivity getVisibleResumedInstance() {
        MainActivity inst = activeInstance != null ? activeInstance.get() : null;
        return (inst != null && inst.activityResumed && !inst.isFinishing()) ? inst : null;
    }

    public static void dispatchUpdaterEventToActiveWeb(JSONObject payload) {
        if (payload == null) return;
        MainActivity inst = activeInstance != null ? activeInstance.get() : null;
        if (inst != null && inst.pageReady && inst.webView != null) {
            inst.injectJsonCallback("__onAppUpdateEvent", payload.toString());
        }
    }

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
        AppUpdater.cleanObsoleteCache(this);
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
        if ("syncPortal".equals(it.getStringExtra("autoAction"))) {
            pendingAutoSync = true;
            it.removeExtra("autoAction");
        } else if ("promptReadyUpdate".equals(it.getStringExtra("autoAction"))) {
            pendingReadyUpdatePrompt = true;
            it.removeExtra("autoAction");
        }
    }

    private void flushPendingTab() {
        if (!pageReady || webView == null) return;
        if (pendingOpenTab != null) {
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
        if (pendingAutoSync) {
            pendingAutoSync = false;
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (webView != null) {
                        webView.evaluateJavascript("try{window.triggerPortalImport&&window.triggerPortalImport();}catch(e){}", null);
                    }
                }
            });
        }
        if (pendingReadyUpdatePrompt) {
            pendingReadyUpdatePrompt = false;
            JSONObject ready = AppUpdater.buildReadyPromptPayload(this, true);
            if (ready != null) {
                injectJsonCallback("__onAppUpdateEvent", ready.toString());
            }
        }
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
                    if (r.errCode != null && !r.errCode.isEmpty()) {
                        out.put("ok", false);
                        out.put("errCode", r.errCode);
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

    private void launchUnifiedLoginActivity() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                destroySilentWeb();
                launchingInternalChild = true;
                Intent it = new Intent(MainActivity.this, PortalActivity.class);
                startActivityForResult(it, REQ_PORTAL);
            }
        });
    }

    public class Bridge {
        /** 全局唯一交互式登录入口（初次启动弹窗与设置最顶端大按钮调用） */
        @JavascriptInterface
        public void openUnifiedLogin() {
            launchUnifiedLoginActivity();
        }

        @JavascriptInterface
        public void openPortal() {
            launchUnifiedLoginActivity();
        }

        @JavascriptInterface
        public void openUnifiedAuth(final boolean syncTimetableToo) {
            launchUnifiedLoginActivity();
        }

        @JavascriptInterface
        public void openExamPortal(final String term) {
            launchUnifiedLoginActivity();
        }

        /** 后台静默同步课表（优先走已保活的 WebVPN 融合门户，若返回空数据则自动无缝回退强智教务一手课表） */
        @JavascriptInterface
        public void silentSyncPortal() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    startSilentPortalSync();
                }
            });
        }

        /** 后台静默同步教务考试信息 */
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
                        CheckinStore.setLast(MainActivity.this, r.ok, r.msg, null, r.dist, r.errCode, r.errMsg);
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
                        CheckinCore.ErrInfo ei = CheckinCore.humanizeException(e);
                        CheckinStore.setLast(MainActivity.this, false, ei.shortMsg, null, -1, ei.code, ei.detailMsg);
                        CheckinStore.addRecord(MainActivity.this, false, ei.shortMsg, ei.code, ei.detailMsg);
                        CheckinStore.addLog(MainActivity.this, "手动打卡：" + ei.shortMsg);
                        try {
                            out.put("ok", false);
                            out.put("errCode", ei.code);
                            out.put("errMsg", ei.detailMsg);
                            out.put("msg", ei.shortMsg);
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
        public String setCheckinMaster(final boolean val) {
            CheckinStore.setAuto(MainActivity.this, val);
            CheckinStore.setRecheck(MainActivity.this, val);
            CheckinStore.setKeepalive(MainActivity.this, val);
            CheckinStore.addLog(MainActivity.this, "自动打卡总开关 → " + (val ? "全部开启" : "全部关闭"));
            CheckinScheduler.scheduleAll(MainActivity.this);
            if (val) {
                CheckinAuth.touchAndProactiveRenewAsync(MainActivity.this);
                if (!CheckinStore.firstPermPrompted(MainActivity.this)) {
                    CheckinStore.setFirstPermPrompted(MainActivity.this, true);
                    startFirstTimeCheckinPermChain();
                }
            }
            return CheckinStore.toStateJson(MainActivity.this);
        }

        @JavascriptInterface
        public String setCheckinPref(final String key, final boolean val) {
            if ("auto".equals(key)) {
                CheckinStore.setAuto(MainActivity.this, val);
                CheckinStore.addLog(MainActivity.this, "每晚自动打卡 → " + (val ? "开启" : "关闭"));
            } else if ("recheck".equals(key)) {
                CheckinStore.setRecheck(MainActivity.this, val);
                CheckinStore.addLog(MainActivity.this, "22:35 打卡结果通知 → " + (val ? "开启" : "关闭"));
            } else if ("keepalive".equals(key)) {
                CheckinStore.setKeepalive(MainActivity.this, val);
                CheckinStore.addLog(MainActivity.this, "自动延长登录有效期 → " + (val ? "开启" : "关闭"));
                if (val) CheckinAuth.touchAndProactiveRenewAsync(MainActivity.this);
            }
            CheckinScheduler.scheduleAll(MainActivity.this);
            if (val && ("auto".equals(key) || "recheck".equals(key))
                    && !CheckinStore.firstPermPrompted(MainActivity.this)) {
                CheckinStore.setFirstPermPrompted(MainActivity.this, true);
                startFirstTimeCheckinPermChain();
            }
            return CheckinStore.toStateJson(MainActivity.this);
        }

        @JavascriptInterface
        public String resetCheckinSwitches() {
            CheckinStore.resetSwitchesToDefaultOff(MainActivity.this);
            CheckinScheduler.scheduleAll(MainActivity.this);
            return CheckinStore.toStateJson(MainActivity.this);
        }

        @JavascriptInterface
        public void requestCheckinNotificationPerm() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (CheckinStore.isNotificationGranted(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "打卡通知权限已开启", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF_PERM);
                        return;
                    }
                    openAppNotificationSettings(0);
                }
            });
        }

        @JavascriptInterface
        public void requestExactAlarmPerm() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (CheckinStore.canExactAlarm(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "准点闹钟权限已开启", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!openExactAlarmSettings(0)) {
                        openAppDetailsSettings();
                    }
                }
            });
        }

        @JavascriptInterface
        public void openAutoStartSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    openOemAutoStartOrAppDetails();
                }
            });
        }

        @JavascriptInterface
        public void requestBatteryWhitelist() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (CheckinStore.isBatteryWhitelisted(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "已开启锁屏后台联网权限，无需重复设置", Toast.LENGTH_SHORT).show();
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
                            Toast.makeText(MainActivity.this, "请在手机「系统设置 → 电池」中将绘课表设为「无限制」", Toast.LENGTH_LONG).show();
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
                    openAppDetailsSettings();
                }
            });
        }

        @JavascriptInterface
        public String clearCheckinLogs() {
            CheckinStore.clearLogs(MainActivity.this);
            return CheckinStore.toStateJson(MainActivity.this);
        }

        // ---------- 课表、小组件与系统文件桥接 ----------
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
                        Toast.makeText(MainActivity.this, "无法打开手机文件保存窗口，请检查系统文件管理是否正常", Toast.LENGTH_SHORT).show();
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

        // ---------- GitHub Release 应用自更新桥接 ----------
        @JavascriptInterface
        public String getUpdateSnapshot() {
            return AppUpdater.getSnapshotJson(MainActivity.this);
        }

        @JavascriptInterface
        public void checkAppUpdate(final boolean manual) {
            if (!manual) {
                if (startupUpdateChecked) return;
                startupUpdateChecked = true;
            }
            AppUpdater.checkUpdateAsync(getApplicationContext(), manual, new AppUpdater.Callback() {
                @Override
                public void onEvent(JSONObject payload) {
                    dispatchUpdaterEventToActiveWeb(payload);
                }
            });
        }

        @JavascriptInterface
        public void startAppUpdateDownload(
                final String remoteVer,
                final String downloadUrl,
                final String htmlUrl,
                final String notes) {
            AppUpdater.startDownloadAsync(
                    getApplicationContext(),
                    remoteVer,
                    downloadUrl,
                    htmlUrl,
                    notes,
                    new AppUpdater.Callback() {
                        @Override
                        public void onEvent(JSONObject payload) {
                            dispatchUpdaterEventToActiveWeb(payload);
                        }
                    });
        }

        @JavascriptInterface
        public void setUpdateBackgroundMode(final boolean bg) {
            AppUpdater.setBackgroundMode(getApplicationContext(), bg);
        }

        @JavascriptInterface
        public void cancelAppUpdateDownload() {
            AppUpdater.cancelDownload(getApplicationContext());
        }

        @JavascriptInterface
        public void installReadyUpdate() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    launchReadyApkInstaller();
                }
            });
        }

        @JavascriptInterface
        public void openExternalUrl(final String url) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (url == null || url.isEmpty()) return;
                    try {
                        Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(it);
                    } catch (Throwable e) {
                        Toast.makeText(MainActivity.this, "无法打开手机浏览器", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }
    }

    private void launchReadyApkInstaller() {
        java.io.File apkFile = AppUpdater.getReadyApkFile(this);
        if (apkFile == null) {
            Toast.makeText(this, "未找到已下载的安装包，请重新点击下载更新", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallAfterUnknownPerm = true;
            launchingInternalChild = true;
            Toast.makeText(this, "请先开启「允许安装未知应用」开关，返回后将自动弹出安装", Toast.LENGTH_LONG).show();
            try {
                Intent it = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                startActivityForResult(it, REQ_INSTALL_UNKNOWN_APP);
                return;
            } catch (Throwable e) {
                try {
                    Intent it2 = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                    startActivityForResult(it2, REQ_INSTALL_UNKNOWN_APP);
                    return;
                } catch (Throwable ignored) {}
            }
        }
        pendingInstallAfterUnknownPerm = false;
        try {
            Uri apkUri = (Build.VERSION.SDK_INT >= 24)
                    ? ApkFileProvider.uriForFile(this, apkFile)
                    : Uri.fromFile(apkFile);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(apkUri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            launchingInternalChild = true;
            startActivity(install);
        } catch (Throwable e) {
            Diag.addErr("updater", "launchReadyApkInstaller", e);
            Toast.makeText(this, "调起系统安装器失败，请检查系统安装权限或改用浏览器下载", Toast.LENGTH_LONG).show();
        }
    }

    private void prepareSilentWebViewCookies(WebView wv) {
        try {
            // 先把 WebView 当前已有的最新 WebVPN / TGC 会话同步落盘，再反向补齐以防进程重启后丢失
            CheckinAuth.syncSessionsFromWebView(this);
            CheckinAuth.syncWebvpnCookiesToWebView(CheckinStore.webvpnCookies(this));
            CheckinAuth.syncTgcToWebView(CheckinStore.casTgc(this));
            CookieManager cm = CookieManager.getInstance();
            if (cm != null) {
                cm.setAcceptCookie(true);
                if (Build.VERSION.SDK_INT >= 21) {
                    cm.setAcceptThirdPartyCookies(wv, true);
                }
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 后台静默同步课表（双源自动兜底）：
     * 先走已保活的 WebVPN 融合门户；若门户返回空课表（courseDateCount=0），自动无缝跳进强智教务拉取一手 20 周课表。
     */
    private void startSilentPortalSync() {
        Diag.add("silent", "开始静默双源课表同步");
        destroySilentWeb();
        silentDone = false;

        silentWeb = new WebView(this);
        WebSettings s = silentWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        prepareSilentWebViewCookies(silentWeb);

        final String[] cachedPortalRaw = new String[]{null};
        final boolean[] inJwxtFallback = new boolean[]{false};
        final Runnable silentTimeoutTask = new Runnable() {
            @Override public void run() {
                if (!silentDone) {
                    finishSilentSync("{\"fatal\":\"学校服务器响应超时，请稍后再试\"}");
                }
            }
        };

        silentWeb.setWebViewClient(new WebViewClient() {
            private boolean portalGrabFired = false;
            private boolean pollingActive = false;
            private int tokenTries = 0;
            private boolean jwxtGrabbed = false;

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, final String url) {
                if (silentDone || silentWeb == null || url == null) return;
                Diag.add("silent", "onPageFinished " + url);
                if (url.indexOf("/cas/login") >= 0
                        || url.indexOf("/auth/login") >= 0
                        || url.indexOf("/jsxsd/xk/Login") >= 0) {
                    finishSilentSync("{\"needLogin\":true,\"reason\":\"redirected_to_login\"}");
                    return;
                }

                if (!inJwxtFallback[0] && (url.indexOf("portal-csuft-edu-cn") >= 0 || url.indexOf("portal.csuft.edu.cn") >= 0)) {
                    if (url.indexOf("ticket=") >= 0 || url.indexOf("redirect=true") >= 0 || url.indexOf("path=") >= 0) {
                        return;
                    }
                    view.evaluateJavascript(PortalScripts.HOOK_JS, null);
                    if (!portalGrabFired && !pollingActive) {
                        pollingActive = true;
                        pollToken();
                    }
                    return;
                }

                if (inJwxtFallback[0] && !jwxtGrabbed
                        && url.indexOf("/jsxsd/") >= 0 && url.indexOf("sso.jsp") < 0) {
                    jwxtGrabbed = true;
                    handler.removeCallbacks(silentTimeoutTask);
                    handler.postDelayed(silentTimeoutTask, 20000);
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (!silentDone && silentWeb != null) {
                                silentWeb.evaluateJavascript(
                                        PortalScripts.buildJwxtSyncJs("SilentPortalBridge", "", true), null);
                            }
                        }
                    }, 250);
                }
            }

            private void pollToken() {
                if (silentDone || silentWeb == null || inJwxtFallback[0] || portalGrabFired) {
                    pollingActive = false;
                    return;
                }
                silentWeb.evaluateJavascript(
                    PortalScripts.CHECK_PORTAL_TOKEN_JS,
                    new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String v) {
                            if (silentDone || silentWeb == null || inJwxtFallback[0] || portalGrabFired) {
                                pollingActive = false;
                                return;
                            }
                            if (v != null && v.indexOf("REFRESH") >= 0) {
                                Diag.add("silent", "门户旧 JWT 已到期，触发 CAS 免密重签");
                                tokenTries = 0;
                                pollingActive = false;
                            } else if (v != null && v.indexOf("1") >= 0) {
                                portalGrabFired = true;
                                pollingActive = false;
                                silentWeb.evaluateJavascript(PortalScripts.buildGrabJs("SilentPortalBridge"), null);
                            } else if (++tokenTries < 24) {
                                handler.postDelayed(new Runnable() {
                                    @Override public void run() { pollToken(); }
                                }, 400);
                            } else {
                                pollingActive = false;
                                inJwxtFallback[0] = true;
                                handler.removeCallbacks(silentTimeoutTask);
                                handler.postDelayed(silentTimeoutTask, 22000);
                                silentWeb.loadUrl(PortalScripts.WEBVPN_JWXT_SSO);
                            }
                        }
                    });
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (silentDone || failingUrl == null) return;
                if (errorCode == WebViewClient.ERROR_HOST_LOOKUP || errorCode == WebViewClient.ERROR_CONNECT) {
                    finishSilentSync("{\"fatal\":\"手机当前未连接网络或无法访问学校网站，请检查 Wi-Fi 或移动数据\"}");
                } else if (errorCode == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE) {
                    finishSilentSync("{\"fatal\":\"网络安全校验未通过（若连着校园 Wi-Fi，请先打开浏览器完成校园网认证）\"}");
                } else if (!inJwxtFallback[0] && failingUrl.indexOf("portal") >= 0) {
                    inJwxtFallback[0] = true;
                    handler.removeCallbacks(silentTimeoutTask);
                    handler.postDelayed(silentTimeoutTask, 22000);
                    view.loadUrl(PortalScripts.WEBVPN_JWXT_SSO);
                } else if (inJwxtFallback[0] && (failingUrl.indexOf("webvpn.csuft.edu.cn") >= 0 || failingUrl.indexOf("jwxt.csuft.edu.cn") >= 0)) {
                    finishSilentSync("{\"fatal\":\"连接学校教务系统超时，请稍后再试\"}");
                }
            }
        });

        silentWeb.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void donePortal(final String payload) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (silentDone || silentWeb == null || inJwxtFallback[0]) return;
                        // 注意：replay 内嵌 JSON 字符串中 startDateStr 带转义斜杠，切勿匹配未转义双引号！
                        boolean emptyCourses = payload == null
                                || payload.indexOf("\"courseDateCount\":0") >= 0
                                || payload.indexOf("startDateStr") < 0;
                        if (payload != null && payload.indexOf("\"needLogin\":true") >= 0) {
                            finishSilentSync(payload);
                            return;
                        }
                        if (emptyCourses) {
                            Diag.add("silent", "门户返回空课表，自动无缝回退强智教务拉取一手课表");
                            cachedPortalRaw[0] = payload;
                            inJwxtFallback[0] = true;
                            handler.removeCallbacks(silentTimeoutTask);
                            handler.postDelayed(silentTimeoutTask, 22000);
                            silentWeb.loadUrl(PortalScripts.WEBVPN_JWXT_SSO);
                            return;
                        }
                        finishSilentSync(payload);
                    }
                });
            }

            @JavascriptInterface
            public void doneJwxt(final String payload) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (silentDone || silentWeb == null || !inJwxtFallback[0]) return;
                        try {
                            JSONObject bundle = new JSONObject();
                            bundle.put("fromJwxtFallback", true);
                            bundle.put("portalRaw", cachedPortalRaw[0] != null ? cachedPortalRaw[0] : "");
                            bundle.put("jwxtRaw", payload != null ? payload : "");
                            finishSilentSync(bundle.toString());
                        } catch (Exception e) {
                            finishSilentSync(payload);
                        }
                    }
                });
            }
        }, "SilentPortalBridge");

        handler.postDelayed(silentTimeoutTask, 22000);

        silentWeb.loadUrl(PortalScripts.WEBVPN_PORTAL_SCHEDULE);
    }

    private void finishSilentSync(String payload) {
        if (silentDone) return;
        silentDone = true;
        destroySilentWeb();
        String safe = (payload != null && payload.length() > 0) ? payload : "{\"needLogin\":true}";
        try {
            java.io.File f = new java.io.File(getCacheDir(), "silent-last.json");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
            fos.write(safe.getBytes("UTF-8"));
            fos.close();
        } catch (Throwable ignored) {}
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
        prepareSilentWebViewCookies(silentWeb);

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
                if (!grabTriggered && url.indexOf("/jsxsd/") >= 0 && url.indexOf("sso.jsp") < 0) {
                    grabTriggered = true;
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (!silentDone && silentWeb != null) {
                                silentWeb.evaluateJavascript(
                                        PortalScripts.buildJwxtSyncJs("SilentExamBridge", term, false), null);
                            }
                        }
                    }, 250);
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (!silentDone && failingUrl != null
                        && (failingUrl.indexOf("webvpn.csuft.edu.cn") >= 0 || failingUrl.indexOf("jwxt.csuft.edu.cn") >= 0)) {
                    if (errorCode == WebViewClient.ERROR_HOST_LOOKUP || errorCode == WebViewClient.ERROR_CONNECT) {
                        finishSilentExamSync("{\"fatal\":\"手机当前未连接网络或无法访问学校教务系统，请检查网络\"}");
                    } else if (errorCode == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE) {
                        finishSilentExamSync("{\"fatal\":\"网络安全校验未通过（若连着校园 Wi-Fi，请先完成校园网登录认证）\"}");
                    } else {
                        finishSilentExamSync("{\"fatal\":\"连接学校教务系统失败或超时，请稍后再试\"}");
                    }
                }
            }
        });
        silentWeb.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void doneJwxt(final String payload) {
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
                    finishSilentExamSync("{\"fatal\":\"教务服务器响应超时，请稍后再试\"}");
                }
            }
        }, 18000);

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

    /**
     * 首次开启自动打卡总开关时，按顺序逐项申请所需手机权限（避免多系统弹窗并发互相取消）：
     * 1) 通知权限（POST_NOTIFICATIONS / 系统通知开关）
     * 2) 锁屏后台联网权限（忽略电池优化白名单）
     * 3) 准点定时闹钟权限（Android 12+ SCHEDULE_EXACT_ALARM，如未自动获授）
     * 4) 国产系统（小米/华为/荣耀/OPPO/vivo 等）完成后弹出自启动一键跳转引导
     */
    private void startFirstTimeCheckinPermChain() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                ckPermChainStep = 1;
                advanceCheckinPermChain();
            }
        });
    }

    private void advanceCheckinPermChain() {
        if (isFinishing()) {
            ckPermChainStep = 0;
            return;
        }
        if (ckPermChainStep == 1) {
            ckPermChainStep = 2;
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_CK_CHAIN_NOTIF_PERM);
                return;
            }
            if (!CheckinStore.isNotificationGranted(this)) {
                if (openAppNotificationSettings(REQ_CK_CHAIN_NOTIF_SETTINGS)) {
                    return;
                }
            }
        }
        if (ckPermChainStep == 2) {
            ckPermChainStep = 3;
            if (Build.VERSION.SDK_INT >= 23 && !CheckinStore.isBatteryWhitelisted(this)) {
                try {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivityForResult(i, REQ_CK_CHAIN_BATTERY);
                    return;
                } catch (Throwable e) {
                    try {
                        Intent i2 = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                        startActivityForResult(i2, REQ_CK_CHAIN_BATTERY);
                        return;
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (ckPermChainStep == 3) {
            ckPermChainStep = 4;
            if (Build.VERSION.SDK_INT >= 31 && !CheckinStore.canExactAlarm(this)) {
                if (openExactAlarmSettings(REQ_CK_CHAIN_EXACT_ALARM)) {
                    return;
                }
            }
        }
        ckPermChainStep = 0;
        CheckinScheduler.scheduleAll(this);
        pushCheckinStateToWeb(false);
        if (isChineseOemRom() && webView != null) {
            webView.evaluateJavascript("try{window.__onPromptOemAutostart&&window.__onPromptOemAutostart();}catch(e){}", null);
        }
    }

    private boolean openAppNotificationSettings(int reqCode) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 26) {
                i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            } else {
                i = new Intent("android.settings.APP_NOTIFICATION_SETTINGS");
                i.putExtra("app_package", getPackageName());
                i.putExtra("app_uid", getApplicationInfo().uid);
            }
            if (reqCode > 0) startActivityForResult(i, reqCode);
            else startActivity(i);
            return true;
        } catch (Throwable e) {
            if (reqCode == 0) openAppDetailsSettings();
            return false;
        }
    }

    private boolean openExactAlarmSettings(int reqCode) {
        if (Build.VERSION.SDK_INT < 31) return false;
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
            i.setData(Uri.parse("package:" + getPackageName()));
            if (reqCode > 0) startActivityForResult(i, reqCode);
            else startActivity(i);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private void openAppDetailsSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable e) {
            Toast.makeText(this, "无法打开手机系统设置页", Toast.LENGTH_SHORT).show();
        }
    }

    private static boolean isChineseOemRom() {
        String m = ((Build.MANUFACTURER != null ? Build.MANUFACTURER : "") + " "
                + (Build.BRAND != null ? Build.BRAND : "")).toLowerCase(java.util.Locale.US);
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") || m.contains("blackshark")
                || m.contains("huawei") || m.contains("honor")
                || m.contains("oppo") || m.contains("realme") || m.contains("oneplus")
                || m.contains("vivo") || m.contains("iqoo") || m.contains("meizu");
    }

    private void openOemAutoStartOrAppDetails() {
        String m = ((Build.MANUFACTURER != null ? Build.MANUFACTURER : "") + " "
                + (Build.BRAND != null ? Build.BRAND : "")).toLowerCase(java.util.Locale.US);
        String[][] candidates = null;
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") || m.contains("blackshark")) {
            candidates = new String[][]{
                    {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"}
            };
        } else if (m.contains("huawei") || m.contains("honor")) {
            candidates = new String[][]{
                    {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                    {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"}
            };
        } else if (m.contains("oppo") || m.contains("realme") || m.contains("oneplus")) {
            candidates = new String[][]{
                    {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                    {"com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"}
            };
        } else if (m.contains("vivo") || m.contains("iqoo")) {
            candidates = new String[][]{
                    {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                    {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"}
            };
        }
        if (candidates != null) {
            for (String[] pair : candidates) {
                try {
                    Intent it = new Intent();
                    it.setComponent(new android.content.ComponentName(pair[0], pair[1]));
                    startActivity(it);
                    return;
                } catch (Throwable ignored) {}
            }
        }
        openAppDetailsSettings();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CK_CHAIN_NOTIF_PERM) {
            pushCheckinStateToWeb(false);
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    advanceCheckinPermChain();
                }
            }, 180);
            return;
        }
        if (requestCode == REQ_NOTIF_PERM && webView != null) {
            boolean ok = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            pushCheckinStateToWeb(false);
            if (!ok && Build.VERSION.SDK_INT >= 33
                    && !shouldShowRequestPermissionRationale("android.permission.POST_NOTIFICATIONS")) {
                openAppNotificationSettings(0);
                return;
            }
            webView.evaluateJavascript("window.__onNotifPermResult && window.__onNotifPermResult(" + ok + ");", null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CK_CHAIN_NOTIF_SETTINGS
                || requestCode == REQ_CK_CHAIN_BATTERY
                || requestCode == REQ_CK_CHAIN_EXACT_ALARM) {
            pushCheckinStateToWeb(false);
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    advanceCheckinPermChain();
                }
            }, 180);
            return;
        }
        if (requestCode == REQ_INSTALL_UNKNOWN_APP) {
            launchingInternalChild = false;
            if (pendingInstallAfterUnknownPerm
                    && (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls())) {
                pendingInstallAfterUnknownPerm = false;
                handler.postDelayed(new Runnable() {
                    @Override public void run() { launchReadyApkInstaller(); }
                }, 150);
            }
            return;
        }
        if (requestCode == REQ_PORTAL && resultCode == RESULT_OK && data != null) {
            boolean bound = data.getBooleanExtra("checkinBound", false);
            String portalRaw = "";
            String jwxtRaw = "";
            String path = data.getStringExtra("payloadPath");
            if (path != null) {
                try {
                    String p = readFile(path);
                    if (p != null) portalRaw = p;
                } catch (Throwable ignored) {}
            }
            String examPath = data.getStringExtra("examPayloadPath");
            if (examPath != null) {
                try {
                    String ep = readFile(examPath);
                    if (ep != null) jwxtRaw = ep;
                } catch (Throwable ignored) {}
            }
            try {
                JSONObject bundle = new JSONObject();
                bundle.put("unified", true);
                bundle.put("checkinBound", bound || CheckinStore.isLoggedIn(this));
                bundle.put("portalRaw", portalRaw);
                bundle.put("jwxtRaw", jwxtRaw);
                Diag.add("main", "统一认证返回 portal=" + portalRaw.length() + "B jwxt=" + jwxtRaw.length() + "B");
                injectJsonCallback("__onUnifiedLoginComplete", bundle.toString());
            } catch (Throwable t) {
                Diag.addErr("main", "bundle unified result", t);
            }
            pushCheckinStateToWeb(true);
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
    protected void onPause() {
        activityResumed = false;
        if (!launchingInternalChild) {
            lastBackgroundAtMs = System.currentTimeMillis();
        }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        final boolean wasInternalChild = launchingInternalChild;
        launchingInternalChild = false;
        applyInsetsFromWindow(0);
        CheckinScheduler.scheduleAll(this);
        CheckinAuth.touchAndProactiveRenewAsync(this);
        TodayWidget.refreshAll(this);
        AppUpdater.cleanObsoleteCache(this);
        if (pendingInstallAfterUnknownPerm
                && (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls())) {
            pendingInstallAfterUnknownPerm = false;
            handler.postDelayed(new Runnable() {
                @Override public void run() { launchReadyApkInstaller(); }
            }, 180);
        }
        if (pageReady && webView != null) {
            pushCheckinStateToWeb(false);
            if (AppUpdater.consumePendingResumePrompt(this)) {
                JSONObject ready = AppUpdater.buildReadyPromptPayload(this, true);
                if (ready != null) {
                    injectJsonCallback("__onAppUpdateEvent", ready.toString());
                }
            } else if (!wasInternalChild && lastBackgroundAtMs > 0
                    && (System.currentTimeMillis() - lastBackgroundAtMs) >= 15 * 60 * 1000L) {
                // 用户从桌面时隔较久重新手动点开应用时（若之前点了「暂不更新」），重新检测并提醒一次
                AppUpdater.checkUpdateAsync(getApplicationContext(), false, new AppUpdater.Callback() {
                    @Override
                    public void onEvent(JSONObject payload) {
                        dispatchUpdaterEventToActiveWeb(payload);
                    }
                });
            }
        }
    }

    @Override
    protected void onDestroy() {
        Diag.add("main", "onDestroy");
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
