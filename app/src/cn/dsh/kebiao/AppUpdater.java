package cn.dsh.kebiao;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * GitHub Release 自更新管理器：
 * 1) 仅在用户手动打开界面时触发检测（与后台打卡广播天然隔离）；
 * 2) 三级容错版本探测（GitHub API → GitHub 302 Location → gh-proxy API 兜底）；
 * 3) 双链路下载（GitHub 官方直连超时/过慢自动无缝切换 gh-proxy 加速镜像）；
 * 4) 强制本地 JAR 全量摘要 + 签名证书 SHA-256 严格一致性校验，防篡改防残包；
 * 5) 支持转入后台下载、状态栏完成提醒，以及下次启动直接弹出「已下载完成可直接安装」与升级后旧包自清理。
 */
public final class AppUpdater {

    private static final String PREFS = "hkb_updater";
    private static final String KEY_READY_VER = "ready_ver";
    private static final String KEY_READY_FILE = "ready_file";
    private static final String KEY_READY_NOTES = "ready_notes";
    private static final String KEY_READY_HTML = "ready_html";
    private static final String KEY_READY_PENDING_PROMPT = "ready_pending_prompt";

    private static final String REPO_OWNER = "pixelpiano0";
    private static final String REPO_NAME = "huikebiao";
    private static final String API_LATEST = "https://api.github.com/repos/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";
    private static final String WEB_LATEST = "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases/latest";
    private static final String MIRROR_PREFIX = "https://gh-proxy.com/";

    private static final String CH_UPDATE = "app_update";
    private static final int NOTIF_ID_PROGRESS = 7201;
    private static final int NOTIF_ID_DONE = 7202;
    private static final int REQ_OPEN_UPDATE = 7210;

    private static final AtomicInteger DOWNLOAD_SEQ = new AtomicInteger(0);
    private static volatile boolean downloading = false;
    private static volatile boolean backgroundMode = false;
    private static volatile int currentPercent = 0;
    private static volatile String downloadingVer = "";
    private static volatile String downloadingUrl = "";
    private static volatile String downloadingNotes = "";
    private static volatile String downloadingHtmlUrl = "";
    private static volatile HttpURLConnection activeConn = null;

    public interface Callback {
        void onEvent(JSONObject payload);
    }

    private AppUpdater() {}

    public static File updatesDir(Context c) {
        File d = new File(c.getCacheDir(), "updates");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String localVersionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "1.0.0";
        } catch (Exception e) {
            return "1.0.0";
        }
    }

    public static String normalizeVersion(String v) {
        if (v == null) return "0.0.0";
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1).trim();
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        int plus = s.indexOf('+');
        if (plus > 0) s = s.substring(0, plus);
        return s.isEmpty() ? "0.0.0" : s;
    }

    /** 返回 >0 表示 a > b，0 表示相等，<0 表示 a < b */
    public static int compareVersions(String a, String b) {
        String[] pa = normalizeVersion(a).split("\\.");
        String[] pb = normalizeVersion(b).split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int na = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int nb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (na != nb) return na > nb ? 1 : -1;
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        if (s == null || s.isEmpty()) return 0;
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') n = n * 10 + (ch - '0');
            else break;
        }
        return n;
    }

    /** 启动时自动清理已安装过的旧更新包与残留临时文件 */
    public static synchronized void cleanObsoleteCache(Context c) {
        if (downloading) return;
        String curVer = localVersionName(c);
        SharedPreferences p = sp(c);
        String readyVer = p.getString(KEY_READY_VER, "");
        String readyName = p.getString(KEY_READY_FILE, "");
        File dir = updatesDir(c);

        boolean keepReady = false;
        if (readyVer != null && !readyVer.isEmpty() && readyName != null && !readyName.isEmpty()) {
            File rf = new File(dir, readyName);
            if (compareVersions(readyVer, curVer) > 0 && rf.isFile() && rf.length() > 80000) {
                keepReady = true;
            }
        }
        if (!keepReady) {
            p.edit().remove(KEY_READY_VER)
                    .remove(KEY_READY_FILE)
                    .remove(KEY_READY_NOTES)
                    .remove(KEY_READY_HTML)
                    .remove(KEY_READY_PENDING_PROMPT)
                    .apply();
        }
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (keepReady && f.getName().equals(readyName)) continue;
                try { f.delete(); } catch (Throwable ignored) {}
            }
        }
    }

    public static synchronized File getReadyApkFile(Context c) {
        cleanObsoleteCache(c);
        SharedPreferences p = sp(c);
        String readyVer = p.getString(KEY_READY_VER, "");
        String readyName = p.getString(KEY_READY_FILE, "");
        if (readyVer == null || readyVer.isEmpty() || readyName == null || readyName.isEmpty()) return null;
        if (compareVersions(readyVer, localVersionName(c)) <= 0) return null;
        File f = new File(updatesDir(c), readyName);
        return (f.isFile() && f.length() > 80000) ? f : null;
    }

    public static boolean consumePendingResumePrompt(Context c) {
        SharedPreferences p = sp(c);
        if (!p.getBoolean(KEY_READY_PENDING_PROMPT, false)) return false;
        p.edit().putBoolean(KEY_READY_PENDING_PROMPT, false).apply();
        return getReadyApkFile(c) != null;
    }

    public static String getSnapshotJson(Context c) {
        cleanObsoleteCache(c);
        JSONObject o = new JSONObject();
        try {
            String localVer = localVersionName(c);
            o.put("localVersion", normalizeVersion(localVer));
            o.put("downloading", downloading);
            o.put("backgroundMode", backgroundMode);
            o.put("percent", currentPercent);
            o.put("downloadingVersion", downloadingVer);
            File rf = getReadyApkFile(c);
            if (rf != null) {
                SharedPreferences p = sp(c);
                o.put("readyVersion", normalizeVersion(p.getString(KEY_READY_VER, "")));
                o.put("readyNotes", p.getString(KEY_READY_NOTES, ""));
                o.put("readyHtmlUrl", p.getString(KEY_READY_HTML, ""));
                o.put("readySize", rf.length());
            } else {
                o.put("readyVersion", "");
            }
        } catch (Exception ignored) {}
        return o.toString();
    }

    public static JSONObject buildReadyPromptPayload(Context c, boolean fromBgNotice) {
        File rf = getReadyApkFile(c);
        if (rf == null) return null;
        SharedPreferences p = sp(c);
        JSONObject out = new JSONObject();
        try {
            out.put("event", "check_result");
            out.put("status", "ready_to_install");
            out.put("fromCache", true);
            out.put("fromBgNotice", fromBgNotice);
            out.put("localVersion", normalizeVersion(localVersionName(c)));
            out.put("remoteVersion", normalizeVersion(p.getString(KEY_READY_VER, "")));
            out.put("notes", p.getString(KEY_READY_NOTES, ""));
            out.put("htmlUrl", p.getString(KEY_READY_HTML, WEB_LATEST));
            out.put("sizeBytes", rf.length());
        } catch (Exception ignored) {}
        return out;
    }

    /** 异步检查更新（manual=false 为启动自动检测，manual=true 为设置页手动点击检查） */
    public static void checkUpdateAsync(final Context appCtx, final boolean manual, final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                cleanObsoleteCache(appCtx);
                String localVer = normalizeVersion(localVersionName(appCtx));

                if (downloading) {
                    JSONObject o = new JSONObject();
                    try {
                        o.put("event", "check_result");
                        o.put("status", "downloading");
                        o.put("manual", manual);
                        o.put("localVersion", localVer);
                        o.put("remoteVersion", downloadingVer);
                        o.put("percent", currentPercent);
                        o.put("notes", downloadingNotes);
                        o.put("htmlUrl", downloadingHtmlUrl);
                        o.put("downloadUrl", downloadingUrl);
                    } catch (Exception ignored) {}
                    if (cb != null) cb.onEvent(o);
                    return;
                }

                // 启动自动检测时：若上次后台已下载完更高版本的合法安装包，无需联网直接弹窗提示安装
                File cachedApk = getReadyApkFile(appCtx);
                if (!manual && cachedApk != null) {
                    sp(appCtx).edit().putBoolean(KEY_READY_PENDING_PROMPT, false).apply();
                    JSONObject ready = buildReadyPromptPayload(appCtx, true);
                    if (ready != null && cb != null) {
                        cb.onEvent(ready);
                        return;
                    }
                }

                ReleaseMeta meta = fetchLatestReleaseMeta();
                if (meta == null) {
                    // 若手动检查时离线，但本地其实已有未安装的新版缓存包，照样可以直接弹出安装
                    if (cachedApk != null) {
                        JSONObject ready = buildReadyPromptPayload(appCtx, true);
                        if (ready != null && cb != null) {
                            cb.onEvent(ready);
                            return;
                        }
                    }
                    if (manual && cb != null) {
                        JSONObject err = new JSONObject();
                        try {
                            err.put("event", "check_result");
                            err.put("status", "check_error");
                            err.put("manual", true);
                            err.put("localVersion", localVer);
                            err.put("msg", "无法连接 GitHub 更新服务器，请检查网络后重试");
                        } catch (Exception ignored) {}
                        cb.onEvent(err);
                    }
                    return;
                }

                String remoteVer = normalizeVersion(meta.tagName);
                if (compareVersions(remoteVer, localVer) <= 0) {
                    if (manual && cb != null) {
                        JSONObject up = new JSONObject();
                        try {
                            up.put("event", "check_result");
                            up.put("status", "up_to_date");
                            up.put("manual", true);
                            up.put("localVersion", localVer);
                            up.put("remoteVersion", remoteVer);
                        } catch (Exception ignored) {}
                        cb.onEvent(up);
                    }
                    return;
                }

                // 若本地已下载好的版本正好等于或高于最新远端版本，直接进入免下载安装弹窗
                if (cachedApk != null) {
                    String readyVer = normalizeVersion(sp(appCtx).getString(KEY_READY_VER, ""));
                    if (compareVersions(readyVer, remoteVer) >= 0) {
                        sp(appCtx).edit().putBoolean(KEY_READY_PENDING_PROMPT, false).apply();
                        JSONObject ready = buildReadyPromptPayload(appCtx, false);
                        if (ready != null && cb != null) {
                            cb.onEvent(ready);
                            return;
                        }
                    }
                }

                JSONObject avail = new JSONObject();
                try {
                    avail.put("event", "check_result");
                    avail.put("status", "available");
                    avail.put("manual", manual);
                    avail.put("localVersion", localVer);
                    avail.put("remoteVersion", remoteVer);
                    avail.put("downloadUrl", meta.downloadUrl);
                    avail.put("htmlUrl", meta.htmlUrl);
                    avail.put("notes", meta.notes);
                    avail.put("sizeBytes", meta.sizeBytes);
                } catch (Exception ignored) {}
                if (cb != null) cb.onEvent(avail);
            }
        }).start();
    }

    public static void setBackgroundMode(Context appCtx, boolean bg) {
        backgroundMode = bg;
        if (bg && downloading) {
            postProgressNotification(appCtx, downloadingVer, currentPercent);
        }
    }

    public static void cancelDownload(Context appCtx) {
        DOWNLOAD_SEQ.incrementAndGet();
        downloading = false;
        backgroundMode = false;
        currentPercent = 0;
        HttpURLConnection c = activeConn;
        activeConn = null;
        if (c != null) {
            try { c.disconnect(); } catch (Throwable ignored) {}
        }
        cancelProgressNotification(appCtx);
    }

    /** 启动双通道（直连 → 镜像自动回退）APK 下载与本地签名校验 */
    public static void startDownloadAsync(
            final Context appCtx,
            final String remoteVersion,
            final String downloadUrl,
            final String htmlUrl,
            final String notes,
            final Callback cb) {
        if (downloading) return;
        final String cleanVer = normalizeVersion(remoteVersion);
        final String rawUrl = (downloadUrl != null && !downloadUrl.isEmpty())
                ? downloadUrl
                : ("https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases/download/v"
                    + cleanVer + "/huikebiao-v" + cleanVer + ".apk");
        final String pageUrl = (htmlUrl != null && !htmlUrl.isEmpty()) ? htmlUrl : WEB_LATEST;
        final int seq = DOWNLOAD_SEQ.incrementAndGet();

        downloading = true;
        backgroundMode = false;
        currentPercent = 0;
        downloadingVer = cleanVer;
        downloadingUrl = rawUrl;
        downloadingHtmlUrl = pageUrl;
        downloadingNotes = notes != null ? notes : "";

        new Thread(new Runnable() {
            @Override
            public void run() {
                File dir = updatesDir(appCtx);
                File tmpFile = new File(dir, "dl-" + seq + ".apk.tmp");
                File finalFile = new File(dir, "huikebiao-v" + cleanVer + ".apk");

                String[] candidates = rawUrl.startsWith("https://github.com/")
                        ? new String[]{rawUrl, MIRROR_PREFIX + rawUrl}
                        : new String[]{rawUrl};
                String[] channelNames = new String[]{"GitHub 官方直连", "国内加速通道"};

                boolean downloadedOk = false;
                String lastErrMsg = "网络连接中断，未能完成安装包下载";

                for (int i = 0; i < candidates.length; i++) {
                    if (seq != DOWNLOAD_SEQ.get()) {
                        try { tmpFile.delete(); } catch (Throwable ignored) {}
                        return;
                    }
                    String targetUrl = candidates[i];
                    String channelLabel = channelNames[Math.min(i, channelNames.length - 1)];
                    if (i > 0) {
                        emitProgress(appCtx, cb, seq, 0, 0, 0, "GitHub 直连响应较慢，已自动切换加速通道…");
                    } else {
                        emitProgress(appCtx, cb, seq, 0, 0, 0, "正在连接 " + channelLabel + "…");
                    }

                    try {
                        downloadFileWithRedirects(appCtx, targetUrl, tmpFile, seq, i == 0 ? 4500 : 6500, cb, channelLabel);
                        if (seq != DOWNLOAD_SEQ.get()) {
                            try { tmpFile.delete(); } catch (Throwable ignored) {}
                            return;
                        }
                        emitProgress(appCtx, cb, seq, 99, tmpFile.length(), tmpFile.length(), "正在校验安装包完整性与签名证书…");
                        String verifyErr = verifyDownloadedApk(appCtx, tmpFile);
                        if (verifyErr == null) {
                            downloadedOk = true;
                            break;
                        } else {
                            Diag.add("updater", channelLabel + " 校验未通过: " + verifyErr);
                            lastErrMsg = verifyErr;
                            try { tmpFile.delete(); } catch (Throwable ignored) {}
                        }
                    } catch (Exception e) {
                        Diag.add("updater", channelLabel + " 下载异常: " + e.getClass().getSimpleName() + " " + e.getMessage());
                        try { tmpFile.delete(); } catch (Throwable ignored) {}
                        lastErrMsg = "网络不稳定或连接 GitHub 超时，请重试或改用浏览器下载";
                    }
                }

                if (seq != DOWNLOAD_SEQ.get()) {
                    try { tmpFile.delete(); } catch (Throwable ignored) {}
                    return;
                }

                cancelProgressNotification(appCtx);

                if (!downloadedOk) {
                    downloading = false;
                    backgroundMode = false;
                    JSONObject err = new JSONObject();
                    try {
                        err.put("event", "download_error");
                        err.put("remoteVersion", cleanVer);
                        err.put("htmlUrl", pageUrl);
                        err.put("downloadUrl", rawUrl);
                        err.put("notes", downloadingNotes);
                        err.put("msg", lastErrMsg);
                    } catch (Exception ignored) {}
                    if (cb != null) cb.onEvent(err);
                    return;
                }

                if (finalFile.exists()) {
                    try { finalFile.delete(); } catch (Throwable ignored) {}
                }
                if (!tmpFile.renameTo(finalFile)) {
                    try {
                        copyFile(tmpFile, finalFile);
                        tmpFile.delete();
                    } catch (Exception e) {
                        downloading = false;
                        backgroundMode = false;
                        JSONObject err = new JSONObject();
                        try {
                            err.put("event", "download_error");
                            err.put("remoteVersion", cleanVer);
                            err.put("htmlUrl", pageUrl);
                            err.put("downloadUrl", rawUrl);
                            err.put("notes", downloadingNotes);
                            err.put("msg", "保存更新安装包失败，请检查手机剩余存储空间");
                        } catch (Exception ignored) {}
                        if (cb != null) cb.onEvent(err);
                        return;
                    }
                }

                boolean wasBg = backgroundMode;
                downloading = false;
                backgroundMode = false;
                currentPercent = 100;

                MainActivity active = MainActivity.getVisibleResumedInstance();
                boolean needNextOpenPrompt = (wasBg || active == null);

                sp(appCtx).edit()
                        .putString(KEY_READY_VER, cleanVer)
                        .putString(KEY_READY_FILE, finalFile.getName())
                        .putString(KEY_READY_NOTES, downloadingNotes)
                        .putString(KEY_READY_HTML, pageUrl)
                        .putBoolean(KEY_READY_PENDING_PROMPT, needNextOpenPrompt)
                        .apply();

                if (wasBg || active == null) {
                    postDoneNotification(appCtx, cleanVer);
                }

                JSONObject done = new JSONObject();
                try {
                    done.put("event", "download_done");
                    done.put("localVersion", normalizeVersion(localVersionName(appCtx)));
                    done.put("remoteVersion", cleanVer);
                    done.put("htmlUrl", pageUrl);
                    done.put("notes", downloadingNotes);
                    done.put("sizeBytes", finalFile.length());
                    done.put("wasBackground", wasBg);
                } catch (Exception ignored) {}
                if (cb != null) cb.onEvent(done);
            }
        }).start();
    }

    private static void emitProgress(
            Context appCtx, Callback cb, int seq, int pct, long readBytes, long totalBytes, String stage) {
        if (seq != DOWNLOAD_SEQ.get()) return;
        currentPercent = pct;
        if (backgroundMode) {
            postProgressNotification(appCtx, downloadingVer, pct);
        }
        if (cb != null) {
            JSONObject p = new JSONObject();
            try {
                p.put("event", "download_progress");
                p.put("remoteVersion", downloadingVer);
                p.put("percent", pct);
                p.put("readBytes", readBytes);
                p.put("totalBytes", totalBytes);
                p.put("stage", stage);
                p.put("backgroundMode", backgroundMode);
            } catch (Exception ignored) {}
            cb.onEvent(p);
        }
    }

    private static void downloadFileWithRedirects(
            Context appCtx,
            String startUrl,
            File destFile,
            int seq,
            int connectTimeoutMs,
            Callback cb,
            String channelLabel) throws Exception {
        String curUrl = startUrl;
        HttpURLConnection conn = null;
        for (int hop = 0; hop < 6; hop++) {
            if (seq != DOWNLOAD_SEQ.get()) throw new InterruptedException("cancelled");
            URL u = new URL(curUrl);
            conn = (HttpURLConnection) u.openConnection();
            activeConn = conn;
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "HuiKeBiao-Android-Updater");
            conn.setRequestProperty("Accept", "application/octet-stream,*/*");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("Empty redirect");
                curUrl = new URL(u, loc).toString();
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new Exception("HTTP " + code);
            }

            long total = conn.getContentLengthLong();
            InputStream in = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(destFile, false);
            try {
                byte[] buf = new byte[16384];
                long read = 0;
                long lastEmitTs = 0;
                int lastPct = -1;
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (seq != DOWNLOAD_SEQ.get()) throw new InterruptedException("cancelled");
                    fos.write(buf, 0, n);
                    read += n;
                    int pct = total > 0 ? (int) Math.min(98, (read * 100L) / total)
                            : (int) Math.min(95, (read * 100L) / 420000L);
                    long now = System.currentTimeMillis();
                    if (pct != lastPct && (now - lastEmitTs >= 120 || pct >= 98)) {
                        lastPct = pct;
                        lastEmitTs = now;
                        emitProgress(appCtx, cb, seq, pct, read, total, "正在通过" + channelLabel + "下载安装包…");
                    }
                }
                fos.flush();
            } finally {
                try { fos.close(); } catch (Throwable ignored) {}
                try { in.close(); } catch (Throwable ignored) {}
                try { conn.disconnect(); } catch (Throwable ignored) {}
                if (activeConn == conn) activeConn = null;
            }
            return;
        }
        throw new Exception("Too many redirects");
    }

    /**
     * 校验下载的 APK：
     * 1) 包结构完整且包名严格等于当前应用包名；
     * 2) JarFile(verify=true) 全量条目哈希校验通过；
     * 3) classes.dex 签名证书 SHA-256 与当前已安装应用完全一致（严防公共代理篡改或错包）。
     * 返回 null 表示校验通过，否则返回直白中文错误原因。
     */
    public static String verifyDownloadedApk(Context c, File apkFile) {
        if (apkFile == null || !apkFile.isFile() || apkFile.length() < 80000) {
            return "下载到的安装包不完整，请重试";
        }
        try {
            PackageManager pm = c.getPackageManager();
            PackageInfo arch = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
            if (arch == null || !c.getPackageName().equals(arch.packageName)) {
                return "安装包格式异常或包名不匹配，已拦截安装";
            }

            Set<String> trustedSha256 = getInstalledCertSha256Set(c);
            if (trustedSha256.isEmpty()) {
                return "无法读取本机应用签名信息";
            }

            JarFile jar = new JarFile(apkFile, true);
            boolean sawDexCert = false;
            boolean certMatched = false;
            try {
                byte[] drain = new byte[16384];
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry je = entries.nextElement();
                    if (je.isDirectory()) continue;
                    String name = je.getName();
                    if (name.startsWith("META-INF/")) continue;
                    InputStream is = jar.getInputStream(je);
                    try {
                        while (is.read(drain) != -1) {
                            // 读取全流触发 JarVerifier 校验摘要
                        }
                    } finally {
                        is.close();
                    }
                    if ("classes.dex".equals(name)) {
                        Certificate[] certs = je.getCertificates();
                        if (certs != null && certs.length > 0) {
                            sawDexCert = true;
                            for (Certificate cert : certs) {
                                String sha = sha256Hex(cert.getEncoded());
                                if (trustedSha256.contains(sha)) {
                                    certMatched = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            } finally {
                jar.close();
            }

            if (!sawDexCert || !certMatched) {
                return "下载包签名与本机版本不一致，出于安全保护已拦截安装";
            }
            return null;
        } catch (SecurityException se) {
            return "安装包签名完整性校验失败，可能下载损坏，请重试";
        } catch (Exception e) {
            return "安装包校验失败，请重新下载";
        }
    }

    private static Set<String> getInstalledCertSha256Set(Context c) {
        Set<String> set = new HashSet<String>();
        try {
            PackageManager pm = c.getPackageManager();
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                if (pi != null && pi.signingInfo != null) {
                    Signature[] sigs = pi.signingInfo.hasMultipleSigners()
                            ? pi.signingInfo.getApkContentsSigners()
                            : pi.signingInfo.getSigningCertificateHistory();
                    if (sigs != null) {
                        for (Signature s : sigs) {
                            if (s != null) set.add(sha256Hex(s.toByteArray()));
                        }
                    }
                }
            }
            if (set.isEmpty()) {
                PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
                if (pi != null && pi.signatures != null) {
                    for (Signature s : pi.signatures) {
                        if (s != null) set.add(sha256Hex(s.toByteArray()));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return set;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static void copyFile(File src, File dst) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst, false);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { out.close(); } catch (Throwable ignored) {}
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static final class ReleaseMeta {
        String tagName;
        String downloadUrl;
        String htmlUrl;
        String notes;
        long sizeBytes;
    }

    private static ReleaseMeta fetchLatestReleaseMeta() {
        // 1) 官方 GitHub API
        ReleaseMeta m = fetchFromApiUrl(API_LATEST, 4500);
        if (m != null) return m;
        // 2) 官方 GitHub 网页 302 Location（免 API 匿名限流）
        m = fetchFromWebRedirect(WEB_LATEST, 4500);
        if (m != null) return m;
        // 3) 校园网/移动网 DNS 污染兜底：通过加速代理拉取官方 Release JSON
        return fetchFromApiUrl(MIRROR_PREFIX + API_LATEST, 5500);
    }

    private static ReleaseMeta fetchFromApiUrl(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs + 1000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "HuiKeBiao-Android-Updater");
            if (conn.getResponseCode() != 200) return null;
            String body = readUtf8(conn.getInputStream(), 256 * 1024);
            JSONObject obj = new JSONObject(body);
            String tag = obj.optString("tag_name", "").trim();
            if (tag.isEmpty()) return null;

            String norm = normalizeVersion(tag);
            String dlUrl = "";
            long size = 0;
            JSONArray assets = obj.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    String u = a.optString("browser_download_url", "");
                    if (name.toLowerCase(Locale.US).endsWith(".apk") && !u.isEmpty()) {
                        dlUrl = u;
                        size = a.optLong("size", 0);
                        break;
                    }
                }
            }
            if (dlUrl.isEmpty()) {
                dlUrl = "https://github.com/" + REPO_OWNER + "/" + REPO_NAME
                        + "/releases/download/" + tag + "/huikebiao-v" + norm + ".apk";
            }
            ReleaseMeta meta = new ReleaseMeta();
            meta.tagName = tag;
            meta.downloadUrl = dlUrl;
            meta.htmlUrl = obj.optString("html_url", "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases/tag/" + tag);
            meta.notes = obj.optString("body", "");
            meta.sizeBytes = size;
            return meta;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static ReleaseMeta fetchFromWebRedirect(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("User-Agent", "HuiKeBiao-Android-Updater");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307) {
                String loc = conn.getHeaderField("Location");
                if (loc != null) {
                    int idx = loc.indexOf("/releases/tag/");
                    if (idx >= 0) {
                        String tag = loc.substring(idx + "/releases/tag/".length()).trim();
                        int q = tag.indexOf('?');
                        if (q > 0) tag = tag.substring(0, q);
                        int sl = tag.indexOf('/');
                        if (sl > 0) tag = tag.substring(0, sl);
                        if (!tag.isEmpty()) {
                            String norm = normalizeVersion(tag);
                            ReleaseMeta meta = new ReleaseMeta();
                            meta.tagName = tag;
                            meta.downloadUrl = "https://github.com/" + REPO_OWNER + "/" + REPO_NAME
                                    + "/releases/download/" + tag + "/huikebiao-v" + norm + ".apk";
                            meta.htmlUrl = "https://github.com/" + REPO_OWNER + "/" + REPO_NAME + "/releases/tag/" + tag;
                            meta.notes = "";
                            meta.sizeBytes = 0;
                            return meta;
                        }
                    }
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static String readUtf8(InputStream in, int maxBytes) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
                if (bos.size() >= maxBytes) break;
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static void ensureUpdateChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = nm.getNotificationChannel(CH_UPDATE);
            if (ch == null) {
                ch = new NotificationChannel(CH_UPDATE, "应用版本更新", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("绘课表新版本后台下载进度与完成提醒");
                nm.createNotificationChannel(ch);
            }
        }
    }

    private static int smallIcon(Context c) {
        int id = c.getResources().getIdentifier("ic_launcher", "drawable", c.getPackageName());
        return id != 0 ? id : android.R.drawable.stat_sys_download_done;
    }

    private static PendingIntent openAppUpdatePi(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.putExtra("autoAction", "promptReadyUpdate");
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, REQ_OPEN_UPDATE, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void postProgressNotification(Context c, String ver, int pct) {
        try {
            ensureUpdateChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(c, CH_UPDATE)
                    : new Notification.Builder(c);
            b.setSmallIcon(smallIcon(c))
                    .setContentTitle("正在后台下载绘课表 v" + ver)
                    .setContentText("下载进度 " + pct + "%")
                    .setProgress(100, Math.max(0, Math.min(100, pct)), pct <= 0)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true);
            nm.notify(NOTIF_ID_PROGRESS, b.build());
        } catch (Throwable ignored) {}
    }

    private static void cancelProgressNotification(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID_PROGRESS);
        } catch (Throwable ignored) {}
    }

    private static void postDoneNotification(Context c, String ver) {
        try {
            ensureUpdateChannel(c);
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String text = "新版本 v" + ver + " 已下载完成，点此或下次打开绘课表即可直接安装";
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(c, CH_UPDATE)
                    : new Notification.Builder(c);
            b.setSmallIcon(smallIcon(c))
                    .setContentTitle("绘课表更新已下载就绪")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(openAppUpdatePi(c))
                    .setAutoCancel(true);
            nm.notify(NOTIF_ID_DONE, b.build());
        } catch (Throwable ignored) {}
    }
}
