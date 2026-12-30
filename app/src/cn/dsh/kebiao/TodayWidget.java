package cn.dsh.kebiao;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.SizeF;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 桌面小组件（全尺寸自适应整周高清课表）：
 * 1. 满幅对齐卡片（去除旧版 0.91 宽度内缩），在 MIUI/HyperOS、ColorOS、OriginOS、OneUI、原生 Android 上与桌面 2×2 文件夹及系统组件等宽对齐；
 * 2. 支持 Android 12+ RemoteViews(Map<SizeF, RemoteViews>) 精确响应式多尺寸映射，并兼容旧版横竖屏 MIN/MAX 宽高解析；
 * 3. 等比高清位图 + 真实 dp 自适应字号排版，任意拉伸（2×2、4×2、3×4、4×4）与缩回 2×3 均无变形且 100% 还原初始比例。
 */
public class TodayWidget extends AppWidgetProvider {

    private static final String PREFS = "kebiao_widget";
    private static final String[] WD = {"一", "二", "三", "四", "五", "六", "日"};
    static final String ACTION_TICK = "cn.dsh.kebiao.WIDGET_TICK";
    private static final String ACTION_MIUI_OPTIONS = "miui.appwidget.action.APPWIDGET_UPDATE_OPTIONS";

    public static void saveData(Context c, String json) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("json", json).apply();
        refreshAll(c);
        ReminderReceiver.scheduleNext(c);
    }

    public static void refreshAll(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            if (m == null) return;
            int[] ids = m.getAppWidgetIds(new ComponentName(c, TodayWidget.class));
            if (ids == null || ids.length == 0) return;
            for (int id : ids) {
                Bundle opts = safeGetOptions(m, id);
                m.updateAppWidget(id, build(c, id, opts));
            }
            scheduleMidnight(c);
        } catch (Throwable t) {
            Diag.init(c);
            Diag.addErr("widget", "refreshAll", t);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        if (ids != null) {
            for (int id : ids) {
                Bundle opts = safeGetOptions(mgr, id);
                mgr.updateAppWidget(id, build(context, id, opts));
            }
        }
        scheduleMidnight(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager mgr, int id, Bundle newOptions) {
        Bundle opts = (newOptions != null && !newOptions.isEmpty()) ? newOptions : safeGetOptions(mgr, id);
        mgr.updateAppWidget(id, build(c, id, opts));
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent == null ? "" : String.valueOf(intent.getAction());
        // MIUI 专属尺寸变更广播与标准尺寸变更广播统一直接携带最新 Bundle 重绘，避免二次旧参数覆盖
        if (AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED.equals(a) || ACTION_MIUI_OPTIONS.equals(a)) {
            int id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
            Bundle opts = intent.getBundleExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS);
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            if (mgr != null && id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                onAppWidgetOptionsChanged(context, mgr, id, opts);
            } else {
                refreshAll(context);
            }
            return;
        }

        super.onReceive(context, intent);

        if (ACTION_TICK.equals(a)
                || Intent.ACTION_BOOT_COMPLETED.equals(a)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)
                || Intent.ACTION_TIME_CHANGED.equals(a)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(a)
                || Intent.ACTION_CONFIGURATION_CHANGED.equals(a)) {
            scheduleMidnight(context);
            refreshAll(context);
        }
    }

    private static Bundle safeGetOptions(AppWidgetManager mgr, int id) {
        try {
            return mgr != null ? mgr.getAppWidgetOptions(id) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 每天 00:05 自动重绘一次，让「今天」的高亮跟着日期走 */
    static void scheduleMidnight(Context c) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(c, TodayWidget.class);
            i.setAction(ACTION_TICK);
            PendingIntent pi = PendingIntent.getBroadcast(c, 12, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1);
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
            cal.set(java.util.Calendar.MINUTE, 5);
            cal.set(java.util.Calendar.SECOND, 0);
            am.setAndAllowWhileIdle(android.app.AlarmManager.RTC, cal.getTimeInMillis(), pi);
        } catch (Throwable ignored) {}
    }

    private static int resId(Context c, String name, String type) {
        return c.getResources().getIdentifier(name, type, c.getPackageName());
    }

    /**
     * 构建小组件视图：
     * - Android 12+ (API 31+)：若桌面传入 OPTION_APPWIDGET_SIZES 精确尺寸列表，直接返回原生响应式 RemoteViews(Map<SizeF, RemoteViews>)，
     *   由系统桌面在缩放或横竖屏切换时零延迟无缝匹配对应比例位图；
     * - 其他系统/桌面：按屏幕方向精准提取竖屏 (MIN_WIDTH, MAX_HEIGHT) 或横屏 (MAX_WIDTH, MIN_HEIGHT) 渲染单张等比高清位图。
     */
    static RemoteViews build(Context c, int widgetId, Bundle opts) {
        String json = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("json", "");

        if (Build.VERSION.SDK_INT >= 31 && opts != null) {
            try {
                ArrayList<SizeF> sizes = opts.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
                if (sizes != null && !sizes.isEmpty()) {
                    Map<SizeF, RemoteViews> sizeMap = new LinkedHashMap<SizeF, RemoteViews>();
                    // 过滤非法尺寸并限制最多 4 个典型状态，控制共享内存总量安全
                    List<SizeF> valid = new ArrayList<SizeF>();
                    for (SizeF sz : sizes) {
                        if (sz != null && sz.getWidth() > 40f && sz.getHeight() > 40f) {
                            boolean dup = false;
                            for (SizeF ex : valid) {
                                if (Math.abs(ex.getWidth() - sz.getWidth()) < 2f
                                        && Math.abs(ex.getHeight() - sz.getHeight()) < 2f) {
                                    dup = true;
                                    break;
                                }
                            }
                            if (!dup) valid.add(sz);
                        }
                        if (valid.size() >= 4) break;
                    }
                    if (!valid.isEmpty()) {
                        int maxPxPerBmp = valid.size() == 1 ? 850000 : (900000 / valid.size());
                        for (SizeF sz : valid) {
                            RemoteViews itemRv = buildSingleSize(c, widgetId, sz.getWidth(), sz.getHeight(), json, maxPxPerBmp);
                            sizeMap.put(sz, itemRv);
                        }
                        return new RemoteViews(sizeMap);
                    }
                }
            } catch (Throwable ignored) {}
        }

        float[] whDp = resolveFallbackDp(c, opts);
        int maxPx = (Build.VERSION.SDK_INT >= 26) ? 850000 : 225000;
        return buildSingleSize(c, widgetId, whDp[0], whDp[1], json, maxPx);
    }

    private static float[] resolveFallbackDp(Context c, Bundle opts) {
        Configuration cfg = c.getResources().getConfiguration();
        boolean landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE;
        int screenW = cfg.screenWidthDp > 0 ? cfg.screenWidthDp : 380;

        // 默认 2×3 初始估算值：与 4 列手机桌面半屏卡片（2×2 文件夹同宽）比例一致
        float defW = Math.max(140f, (screenW - 36f) / 2f);
        float defH = defW * 1.60f;

        if (opts == null) {
            return new float[]{defW, defH};
        }

        int minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
        int maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0);
        int minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
        int maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);

        float wDp, hDp;
        if (landscape) {
            wDp = maxW > 0 ? maxW : minW;
            hDp = minH > 0 ? minH : maxH;
        } else {
            // Android 官方规范：竖屏下真实宽度为 MIN_WIDTH，真实高度为 MAX_HEIGHT（旧代码误取 MIN_HEIGHT 导致比例失真）
            wDp = minW > 0 ? minW : maxW;
            hDp = maxH > 0 ? maxH : minH;
        }

        if (wDp <= 40f) wDp = defW;
        if (hDp <= 40f) hDp = defH;
        return new float[]{wDp, hDp};
    }

    private static RemoteViews buildSingleSize(Context c, int widgetId, float wDp, float hDp,
                                               String json, int maxPixels) {
        String pkg = c.getPackageName();
        RemoteViews rv = new RemoteViews(pkg, resId(c, "widget_today", "layout"));
        int imgId = resId(c, "w_img", "id");
        int fbId = resId(c, "w_fallback", "id");

        try {
            Intent it = new Intent(c, MainActivity.class);
            it.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, widgetId, it,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            rv.setOnClickPendingIntent(imgId, pi);
        } catch (Throwable ignored) {}

        try {
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            float density = dm.density > 0 ? dm.density : 2.75f;
            float rawW = Math.max(120f, wDp * density);
            float rawH = Math.max(120f, hDp * density);
            if (rawW * rawH > maxPixels) {
                float scale = (float) Math.sqrt(maxPixels / (double) (rawW * rawH));
                rawW *= scale;
                rawH *= scale;
            }
            int w = Math.max(120, Math.round(rawW));
            int h = Math.max(120, Math.round(rawH));
            Bitmap bmp = render(c, w, h, wDp, hDp, json);
            rv.setImageViewBitmap(imgId, bmp);
            rv.setViewVisibility(fbId, android.view.View.GONE);
        } catch (Throwable t) {
            Diag.init(c);
            Diag.addErr("widget", "render", t);
            rv.setViewVisibility(fbId, android.view.View.VISIBLE);
        }
        return rv;
    }

    /**
     * 满幅等比高清绘制：
     * 卡片直接铺满宿主分配的 W×H（0..W, 0..H），不再二次内缩 0.91，从而与桌面 2×2 文件夹及系统组件完全等宽对齐。
     */
    static Bitmap render(Context c, int W, int H, float wDp, float hDp, String json) throws Exception {
        JSONObject root = (json != null && json.length() >= 10) ? new JSONObject(json) : null;
        JSONObject prefs = root != null ? root.optJSONObject("prefs") : null;
        String themeMode = prefs != null ? prefs.optString("widgetTheme", "light") : "light";
        int alphaPct = prefs != null ? prefs.optInt("widgetAlpha", 100) : 100;
        alphaPct = Math.max(45, Math.min(100, alphaPct));

        boolean dark = "dark".equals(themeMode);
        if ("follow".equals(themeMode)) {
            int night = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            dark = (night == Configuration.UI_MODE_NIGHT_YES);
        }

        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);

        float dp = W / Math.max(80f, wDp);
        Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int bgRgb = dark ? Color.rgb(24, 28, 36) : Color.rgb(250, 250, 251);
        cardPaint.setColor(Color.argb(Math.round(alphaPct * 2.55f), Color.red(bgRgb), Color.green(bgRgb), Color.blue(bgRgb)));

        // 对齐 MIUI/HyperOS、ColorOS、OriginOS、OneUI 桌面大文件夹圆角（约 20dp，小尺寸自动收敛防胶囊化）
        float r = Math.min(20f * dp, Math.min(W, H) * 0.135f);
        cv.drawRoundRect(new RectF(0, 0, W, H), r, r, cardPaint);

        drawCardContent(cv, W, H, wDp, hDp, dp, root, dark);
        return out;
    }

    static class BlockItem {
        String name = "";
        String room = "";
        String exactStart = "";
        String exactEnd = "";
        boolean hideEndLabel = false;
        int day, start, span, endPeriod, hue;
        boolean custom;
        boolean isExam;
        boolean isAgenda;
        boolean done;
        float yTop;
        float yBot;
        float textYTop;
        float textYBot;
        boolean hidden = false;
        int badgeExtra = 0;
        boolean splitSub = false;
    }

    static class YSlice {
        float a, b;
        List<BlockItem> active = new ArrayList<BlockItem>();
        BlockItem claimedBy = null;
        YSlice(float a, float b) { this.a = a; this.b = b; }
        float h() { return b - a; }
    }

    private static int blockPriority(BlockItem b) {
        if (b == null) return 0;
        if (b.isExam) return 40;
        if (b.custom && !b.isAgenda) return 30;
        if (b.isAgenda) return 20;
        return 10;
    }

    private static List<YSlice> buildWidgetDaySlices(List<BlockItem> cluster) {
        List<Float> raw = new ArrayList<Float>(cluster.size() * 2);
        for (BlockItem c : cluster) {
            raw.add(c.yTop);
            raw.add(c.yBot);
        }
        Collections.sort(raw);
        List<YSlice> out = new ArrayList<YSlice>();
        if (raw.isEmpty()) return out;
        List<Float> pts = new ArrayList<Float>();
        pts.add(raw.get(0));
        for (int i = 1; i < raw.size(); i++) {
            float v = raw.get(i);
            if (v - pts.get(pts.size() - 1) >= 1.2f) {
                pts.add(v);
            }
        }
        float maxB = raw.get(raw.size() - 1);
        if (maxB > pts.get(pts.size() - 1)) {
            pts.set(pts.size() - 1, maxB);
        }
        for (int i = 0; i < pts.size() - 1; i++) {
            float a = pts.get(i), b = pts.get(i + 1);
            if (b - a < 0.8f) continue;
            YSlice sl = new YSlice(a, b);
            float mid = (a + b) * 0.5f;
            for (BlockItem c : cluster) {
                if (c.yTop <= mid + 0.5f && mid - 0.5f <= c.yBot) {
                    sl.active.add(c);
                }
            }
            out.add(sl);
        }
        return out;
    }

    /**
     * 与应用主课表完全同构的连续纵轴像素区间 [yTop .. yBot] 文字净空分配算法：
     * 底层色块铺满真实时间比例 [yTop .. yBot] 自然叠色混色；
     * 顶层文字严格退守各自独占净空带 [textYTop .. textYBot]，同时支持整节课程、跨节考试与分钟级日程零叠字。
     */
    private static void allocateWidgetClusterZones(List<BlockItem> cluster, float minTextH) {
        if (cluster == null || cluster.isEmpty()) return;
        if (cluster.size() == 1) {
            BlockItem only = cluster.get(0);
            only.textYTop = only.yTop;
            only.textYBot = only.yBot;
            only.hidden = false;
            only.badgeExtra = 0;
            only.splitSub = false;
            return;
        }

        for (BlockItem c : cluster) {
            c.hidden = false;
            c.badgeExtra = 0;
            c.splitSub = false;
        }

        List<YSlice> slices = buildWidgetDaySlices(cluster);
        if (slices.isEmpty()) return;
        List<BlockItem> unplaced = new ArrayList<BlockItem>();

        for (BlockItem c : cluster) {
            List<int[]> runs = new ArrayList<int[]>();
            int rs = -1;
            for (int i = 0; i < slices.size(); i++) {
                YSlice sl = slices.get(i);
                boolean mine = (sl.active.size() == 1 && sl.active.get(0) == c);
                if (mine) {
                    if (rs < 0) rs = i;
                } else if (rs >= 0) {
                    runs.add(new int[]{rs, i - 1});
                    rs = -1;
                }
            }
            if (rs >= 0) runs.add(new int[]{rs, slices.size() - 1});

            int[] best = null;
            float bestH = -1f;
            for (int[] r : runs) {
                float rh = slices.get(r[1]).b - slices.get(r[0]).a;
                if (rh >= minTextH && rh > bestH) {
                    bestH = rh;
                    best = r;
                }
            }
            if (best != null) {
                c.textYTop = slices.get(best[0]).a;
                c.textYBot = slices.get(best[1]).b;
                for (int i = best[0]; i <= best[1]; i++) slices.get(i).claimedBy = c;
            } else {
                unplaced.add(c);
            }
        }

        if (unplaced.isEmpty()) return;

        Collections.sort(unplaced, new Comparator<BlockItem>() {
            @Override public int compare(BlockItem a, BlockItem b) {
                if (Math.abs(a.yTop - b.yTop) > 1f) return a.yTop < b.yTop ? -1 : 1;
                return (a.yBot - a.yTop) < (b.yBot - b.yTop) ? -1 : 1;
            }
        });
        List<List<BlockItem>> groups = new ArrayList<List<BlockItem>>();
        for (BlockItem c : unplaced) {
            List<BlockItem> hit = null;
            for (List<BlockItem> g : groups) {
                BlockItem g0 = g.get(0);
                if (Math.abs(g0.yTop - c.yTop) <= 3f && Math.abs(g0.yBot - c.yBot) <= 3f) {
                    hit = g;
                    break;
                }
            }
            if (hit != null) hit.add(c);
            else {
                List<BlockItem> ng = new ArrayList<BlockItem>();
                ng.add(c);
                groups.add(ng);
            }
        }
        Collections.sort(groups, new Comparator<List<BlockItem>>() {
            @Override public int compare(List<BlockItem> ga, List<BlockItem> gb) {
                float sa = ga.get(0).yBot - ga.get(0).yTop;
                float sb = gb.get(0).yBot - gb.get(0).yTop;
                if (Math.abs(sa - sb) > 1f) return sa < sb ? -1 : 1;
                return ga.get(0).yTop < gb.get(0).yTop ? -1 : 1;
            }
        });

        for (List<BlockItem> grp : groups) {
            Collections.sort(grp, new Comparator<BlockItem>() {
                @Override public int compare(BlockItem a, BlockItem b) {
                    return blockPriority(b) - blockPriority(a);
                }
            });
            float gTop = Float.MAX_VALUE, gBot = -Float.MAX_VALUE;
            for (BlockItem x : grp) {
                if (x.yTop < gTop) gTop = x.yTop;
                if (x.yBot > gBot) gBot = x.yBot;
            }

            List<float[]> freeRuns = findFreeWidgetYRuns(slices, gTop, gBot, minTextH * 0.78f);
            if (freeRuns.isEmpty()) {
                for (int i = 0; i < slices.size(); i++) {
                    YSlice sl = slices.get(i);
                    if (sl.b <= gTop + 1f || sl.a >= gBot - 1f) continue;
                    BlockItem host = sl.claimedBy;
                    if (host != null && (host.textYBot - host.textYTop) >= minTextH * 1.95f) {
                        float hTop = host.textYTop, hBot = host.textYBot;
                        float need = Math.min(gBot - gTop, Math.max(minTextH, (hBot - hTop) * 0.45f));
                        if (Math.abs(gTop - hTop) <= Math.abs(hBot - gBot)) {
                            float cut = Math.min(hBot - minTextH, Math.max(hTop + minTextH * 0.85f, hTop + need));
                            host.textYTop = cut;
                            for (YSlice s2 : slices) {
                                if (s2.claimedBy == host && s2.b <= cut + 0.5f) s2.claimedBy = null;
                            }
                        } else {
                            float cut = Math.max(hTop + minTextH, Math.min(hBot - minTextH * 0.85f, hBot - need));
                            host.textYBot = cut;
                            for (YSlice s2 : slices) {
                                if (s2.claimedBy == host && s2.a >= cut - 0.5f) s2.claimedBy = null;
                            }
                        }
                        freeRuns = findFreeWidgetYRuns(slices, gTop, gBot, minTextH * 0.78f);
                        if (!freeRuns.isEmpty()) break;
                    }
                }
            }

            if (freeRuns.isEmpty()) {
                BlockItem host = null;
                for (YSlice sl : slices) {
                    if (sl.b > gTop + 1f && sl.a < gBot - 1f && sl.claimedBy != null) {
                        if (host == null || blockPriority(sl.claimedBy) >= blockPriority(host)) {
                            host = sl.claimedBy;
                        }
                    }
                }
                if (host != null) {
                    BlockItem topItem = grp.get(0);
                    if ((host.textYBot - host.textYTop) < minTextH * 1.85f
                            && host.textYTop >= gTop - 2.5f && host.textYBot <= gBot + 2.5f
                            && blockPriority(topItem) > blockPriority(host)) {
                        topItem.textYTop = host.textYTop;
                        topItem.textYBot = host.textYBot;
                        topItem.badgeExtra = host.badgeExtra + grp.size();
                        for (YSlice s2 : slices) {
                            if (s2.claimedBy == host) s2.claimedBy = topItem;
                        }
                        host.hidden = true;
                        host.badgeExtra = 0;
                        for (int i = 1; i < grp.size(); i++) grp.get(i).hidden = true;
                    } else {
                        for (BlockItem item : grp) item.hidden = true;
                        host.badgeExtra += grp.size();
                    }
                } else {
                    grp.get(0).textYTop = gTop;
                    grp.get(0).textYBot = gBot;
                    grp.get(0).badgeExtra = grp.size() - 1;
                    for (int i = 1; i < grp.size(); i++) grp.get(i).hidden = true;
                }
                continue;
            }

            int totalCap = 0;
            for (float[] r : freeRuns) {
                totalCap += Math.max(1, (int) Math.floor((r[1] - r[0]) / (minTextH * 0.88f)));
            }
            int k = Math.min(grp.size(), Math.max(1, totalCap));
            List<float[]> boxes = new ArrayList<float[]>(freeRuns);
            while (boxes.size() < k) {
                int bestIdx = 0;
                float bestH = 0f;
                for (int idx = 0; idx < boxes.size(); idx++) {
                    float bh = boxes.get(idx)[1] - boxes.get(idx)[0];
                    if (bh > bestH) { bestH = bh; bestIdx = idx; }
                }
                if (bestH < minTextH * 1.7f) break;
                float[] target = boxes.remove(bestIdx);
                float mid = (target[0] + target[1]) * 0.5f;
                boxes.add(bestIdx, new float[]{mid, target[1]});
                boxes.add(bestIdx, new float[]{target[0], mid});
            }
            if (boxes.size() > k) {
                Collections.sort(boxes, new Comparator<float[]>() {
                    @Override public int compare(float[] a, float[] b) {
                        float ha = a[1] - a[0], hb = b[1] - b[0];
                        return Math.abs(ha - hb) > 0.5f ? (hb > ha ? 1 : -1) : (a[0] < b[0] ? -1 : 1);
                    }
                });
                boxes = new ArrayList<float[]>(boxes.subList(0, k));
            }
            Collections.sort(boxes, new Comparator<float[]>() {
                @Override public int compare(float[] a, float[] b) {
                    return a[0] < b[0] ? -1 : (a[0] > b[0] ? 1 : 0);
                }
            });

            int usedK = Math.min(k, boxes.size());
            for (int i = 0; i < usedK; i++) {
                BlockItem item = grp.get(i);
                float[] bx = boxes.get(i);
                item.textYTop = bx[0];
                item.textYBot = bx[1];
                if (usedK > 1 && i > 0 && Math.abs(bx[0] - boxes.get(i - 1)[1]) <= 2.5f) {
                    item.splitSub = true;
                }
                for (YSlice s2 : slices) {
                    float sm = (s2.a + s2.b) * 0.5f;
                    if (sm >= bx[0] && sm <= bx[1]) s2.claimedBy = item;
                }
            }
            if (grp.size() > usedK) {
                for (int i = usedK; i < grp.size(); i++) grp.get(i).hidden = true;
                grp.get(usedK - 1).badgeExtra += (grp.size() - usedK);
            }
        }
    }

    private static List<float[]> findFreeWidgetYRuns(List<YSlice> slices, float gTop, float gBot, float minH) {
        List<float[]> fr = new ArrayList<float[]>();
        int rs = -1;
        for (int i = 0; i < slices.size(); i++) {
            YSlice sl = slices.get(i);
            boolean inRange = sl.b > gTop + 1f && sl.a < gBot - 1f;
            if (inRange && sl.claimedBy == null) {
                if (rs < 0) rs = i;
            } else if (rs >= 0) {
                float a = Math.max(gTop, slices.get(rs).a);
                float b = Math.min(gBot, slices.get(i - 1).b);
                if (b - a >= minH) fr.add(new float[]{a, b});
                rs = -1;
            }
        }
        if (rs >= 0) {
            float a = Math.max(gTop, slices.get(rs).a);
            float b = Math.min(gBot, slices.get(slices.size() - 1).b);
            if (b - a >= minH) fr.add(new float[]{a, b});
        }
        return fr;
    }

    private static float widgetTimeToY(int min, int[] anchorMin, float[] anchorY, int count, float minTop) {
        if (count <= 0) return minTop;
        if (min <= anchorMin[0]) return minTop;
        if (min >= anchorMin[count - 1]) return anchorY[count - 1];
        for (int i = 0; i < count - 1; i++) {
            int m0 = anchorMin[i], m1 = anchorMin[i + 1];
            if (min >= m0 && min <= m1) {
                if (m1 <= m0) return anchorY[i];
                return anchorY[i] + ((min - m0) / (float) (m1 - m0)) * (anchorY[i + 1] - anchorY[i]);
            }
        }
        return anchorY[count - 1];
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static void drawCardContent(Canvas cv, int W, int H, float wDp, float hDp, float dp,
                                        JSONObject root, boolean dark) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTypeface(Typeface.DEFAULT);

        // 综合宽高自适应字号比例：缩小到 2×2 时自动紧凑，放大到 3×4 / 4×4 时适度增大但绝不夸张发虚
        float uiScale = clamp(Math.min(wDp / 172f, hDp / 255f), 0.76f, 1.36f);
        float u = dp * uiScale;
        boolean isCompactH = hDp < 200f;

        int colText = dark ? Color.parseColor("#E4E8F0") : Color.parseColor("#28303A");
        int colSub = dark ? Color.parseColor("#8F9AA8") : Color.parseColor("#687280");
        int colMuted = dark ? Color.parseColor("#6C7686") : Color.parseColor("#949CA8");
        int colLine = dark ? Color.parseColor("#2B3240") : Color.parseColor("#DFE3EA");
        int colAccent = dark ? Color.parseColor("#4B82FF") : Color.parseColor("#2F6BFF");

        if (root == null) {
            p.setColor(colSub);
            p.setTextSize(11.5f * u);
            drawCenter(cv, "打开 App 导入课表", W / 2f, H / 2f - 7f * u, p);
            p.setTextSize(8.5f * u);
            drawCenter(cv, "绘课表", W / 2f, H / 2f + 10f * u, p);
            return;
        }

        JSONArray periods = root.optJSONArray("periods");
        if (periods == null) periods = new JSONArray();
        JSONArray courses = root.optJSONArray("courses");
        if (courses == null) courses = new JSONArray();
        JSONArray events = root.optJSONArray("events");
        JSONArray exams = root.optJSONArray("exams");
        JSONObject prefs = root.optJSONObject("prefs");
        boolean agendaInGrid = true;
        boolean examInGrid = true;

        Date now = new Date();
        int todayDow = isoDow(now);
        Date mon = mondayOf(now);
        String monStr = ymd(mon), sunStr = ymd(addDays(mon, 6));

        float padL = 3.6f * dp;
        float padR = 3.6f * dp;
        float padT = (isCompactH ? 4.5f : 6.5f) * dp;
        float padB = (isCompactH ? 4.5f : 6.5f) * dp;

        // 精简左侧时间列宽度，确保 2×3 模式下每一列都能舒适容纳每行 2 个汉字
        float timeW = 17.8f * u;
        float gridL = padL + timeW;
        float gridR = W - padR;
        float colW = (gridR - gridL) / 7f;

        float headTop = padT;
        float headH = (isCompactH ? 13.5f : 19.0f) * u;
        float headGap = (isCompactH ? 3.0f : 4.8f) * u;
        float gridTop = headTop + headH + headGap;

        // ---- 星期表头 ----
        for (int i = 0; i < 7; i++) {
            float cx = gridL + colW * i + colW / 2f;
            Date d = addDays(mon, i);
            boolean isToday = (i + 1) == todayDow;
            if (isToday) {
                Paint hl = new Paint(Paint.ANTI_ALIAS_FLAG);
                hl.setColor(colAccent);
                float pillHalfW = Math.min(colW / 2f - 0.6f * dp, 13.5f * u);
                RectF rr = new RectF(cx - pillHalfW, headTop + 0.5f * dp,
                        cx + pillHalfW, headTop + headH + 0.5f * dp);
                cv.drawRoundRect(rr, 5.2f * u, 5.2f * u, hl);
            }
            p.setColor(isToday ? Color.WHITE : colSub);
            p.setFakeBoldText(isToday);
            if (isCompactH) {
                p.setTextSize(6.8f * u);
                drawCenter(cv, WD[i], cx, headTop + headH / 2f, p);
            } else {
                p.setTextSize(6.8f * u);
                drawCenter(cv, WD[i], cx, headTop + headH * 0.34f, p);
                p.setFakeBoldText(false);
                p.setTextSize(5.2f * u);
                p.setColor(isToday ? Color.WHITE : colMuted);
                drawCenter(cv, (d.getMonth() + 1) + "/" + d.getDate(), cx, headTop + headH * 0.78f, p);
            }
            p.setFakeBoldText(false);
        }

        // ---- 行：节次 + 午休/晚间分隔 ----
        List<Row> rows = new ArrayList<Row>();
        for (int i = 0; i < periods.length(); i++) {
            JSONObject pr = periods.optJSONObject(i);
            if (pr == null) continue;
            if (i > 0) {
                JSONObject prev = periods.optJSONObject(i - 1);
                if (prev != null) {
                    int gap = mins(pr.optString("s")) - mins(prev.optString("e"));
                    if (gap >= 60) rows.add(Row.gap(gap));
                }
            }
            rows.add(Row.period(pr.optInt("n"), pr.optString("s"), pr.optString("e")));
        }

        int lastPeriod = 10;
        int lastPeriodEndMin = 22 * 60 + 30;
        if (periods.length() > 0 && periods.optJSONObject(periods.length() - 1) != null) {
            JSONObject lp = periods.optJSONObject(periods.length() - 1);
            lastPeriod = lp.optInt("n", 10);
            int lpe = mins(lp.optString("e", ""));
            if (lpe > 0) lastPeriodEndMin = lpe;
        }
        lastPeriod = Math.max(4, Math.min(12, lastPeriod));

        // ---- 先收集本周课程、自建任务、考试与日程（以便统计是否存在晚于末节的日程如 22:40） ----
        List<BlockItem> rawItems = new ArrayList<BlockItem>();
        int maxLateEndMin = 0;
        for (int i = 0; i < courses.length(); i++) {
            JSONObject o = courses.optJSONObject(i);
            if (o == null) continue;
            int day = o.optInt("day");
            if (day < 1 || day > 7) continue;
            JSONArray dates = o.optJSONArray("dates");
            if (dates != null && dates.length() > 0) {
                boolean hit = false;
                for (int k = 0; k < dates.length(); k++) {
                    String ds = dates.optString(k);
                    if (ds.compareTo(monStr) >= 0 && ds.compareTo(sunStr) <= 0) { hit = true; break; }
                }
                if (!hit) continue;
            }
            String dayDate = ymd(addDays(mon, day - 1));
            BlockItem bi = new BlockItem();
            bi.name = o.optString("name", "");
            bi.room = o.optString("room", "");
            bi.exactStart = o.optString("exactStart", "");
            bi.exactEnd = o.optString("exactEnd", "");
            if (bi.exactEnd.indexOf(':') > 0) {
                int em = mins(bi.exactEnd);
                if (em > maxLateEndMin) maxLateEndMin = em;
            }
            bi.day = day;
            bi.start = Math.max(1, Math.min(lastPeriod, o.optInt("start", 1)));
            bi.span = Math.max(1, o.optInt("span", 1));
            bi.endPeriod = Math.min(lastPeriod, bi.start + bi.span - 1);
            bi.custom = o.optBoolean("custom", false);
            bi.isExam = o.optString("examTaskId", "").length() > 0;
            bi.hue = o.has("hue") ? o.optInt("hue", 220) : nameHue(bi.name);
            bi.done = bi.custom && hasString(o.optJSONArray("doneDates"), dayDate);
            rawItems.add(bi);
        }

        if (agendaInGrid && events != null && periods.length() > 0) {
            for (int dIdx = 0; dIdx < 7; dIdx++) {
                Date d = addDays(mon, dIdx);
                String ds = ymd(d);
                for (int j = 0; j < events.length(); j++) {
                    JSONObject ev = events.optJSONObject(j);
                    if (ev == null) continue;
                    String st = ev.optString("start", "");
                    if (st.length() < 4 || st.indexOf(':') < 0) continue;
                    String evDate = ev.optString("date", "");
                    String rep = ev.optString("repeat", "none");
                    boolean match = ds.equals(evDate);
                    if (!match && "weekly".equals(rep) && evDate.length() == 10 && ds.compareTo(evDate) >= 0) {
                        int evDow = parseIsoDow(evDate);
                        match = (evDow == dIdx + 1);
                    }
                    if (!match) continue;
                    int sMin = mins(st);
                    String et = ev.optString("end", "");
                    boolean hasValidEnd = (et.indexOf(':') > 0 && mins(et) > sMin);
                    int eMin = hasValidEnd ? mins(et) : (sMin + 45);
                    if (eMin > maxLateEndMin) maxLateEndMin = eMin;
                    int sp0 = nearestPeriodStart(periods, sMin);
                    int ep0 = Math.max(sp0, periodEndFor(periods, eMin));
                    BlockItem bi = new BlockItem();
                    bi.name = ev.optString("title", "");
                    bi.room = ev.optString("note", "");
                    bi.exactStart = st;
                    bi.exactEnd = hasValidEnd ? et : String.format(Locale.US, "%02d:%02d", (eMin / 60) % 24, eMin % 60);
                    bi.hideEndLabel = !hasValidEnd;
                    bi.day = dIdx + 1;
                    bi.start = Math.max(1, Math.min(lastPeriod, sp0));
                    bi.span = Math.max(1, ep0 - sp0 + 1);
                    bi.endPeriod = Math.min(lastPeriod, bi.start + bi.span - 1);
                    bi.custom = true;
                    bi.isAgenda = true;
                    bi.hue = 35;
                    bi.done = hasString(ev.optJSONArray("doneDates"), ds);
                    rawItems.add(bi);
                }
            }
        }

        if (examInGrid && exams != null && periods.length() > 0) {
            java.util.HashSet<String> courseExamIds = new java.util.HashSet<String>();
            for (int ci = 0; ci < courses.length(); ci++) {
                JSONObject co = courses.optJSONObject(ci);
                if (co != null) {
                    String eid = co.optString("examTaskId", "");
                    if (eid.length() > 0) courseExamIds.add(eid);
                }
            }
            for (int dIdx = 0; dIdx < 7; dIdx++) {
                String ds = ymd(addDays(mon, dIdx));
                for (int j = 0; j < exams.length(); j++) {
                    JSONObject ex = exams.optJSONObject(j);
                    if (ex == null || !ds.equals(ex.optString("date", ""))) continue;
                    if (courseExamIds.contains(ex.optString("id", ""))) continue;
                    String st = ex.optString("start", "");
                    if (st.length() < 4 || st.indexOf(':') < 0) continue;
                    int sMin = mins(st);
                    String et = ex.optString("end", "");
                    boolean hasValidEnd = (et.indexOf(':') > 0 && mins(et) > sMin);
                    int eMin = hasValidEnd ? mins(et) : (sMin + 120);
                    if (eMin > maxLateEndMin) maxLateEndMin = eMin;
                    int sp0 = nearestPeriodStart(periods, sMin);
                    int ep0 = Math.max(sp0, periodEndFor(periods, eMin));
                    String camp = ex.optString("examCampus", "");
                    String rm = ex.optString("room", "");
                    BlockItem bi = new BlockItem();
                    bi.name = ex.optString("name", "");
                    bi.room = (camp.length() > 0 && rm.length() > 0) ? (camp + " " + rm) : (camp + rm);
                    bi.exactStart = st;
                    bi.exactEnd = hasValidEnd ? et : String.format(Locale.US, "%02d:%02d", (eMin / 60) % 24, eMin % 60);
                    bi.day = dIdx + 1;
                    bi.start = Math.max(1, Math.min(lastPeriod, sp0));
                    bi.span = Math.max(1, ep0 - sp0 + 1);
                    bi.endPeriod = Math.min(lastPeriod, bi.start + bi.span - 1);
                    bi.custom = true;
                    bi.isExam = true;
                    bi.hue = 4;
                    bi.done = false;
                    rawItems.add(bi);
                }
            }
        }

        float gapWeight = isCompactH ? 0.20f : 0.28f;
        float tailUnit = (maxLateEndMin > lastPeriodEndMin)
                ? clamp((maxLateEndMin - lastPeriodEndMin) / 45f, 0.08f, 0.65f) : 0f;
        float drawnUnit = tailUnit;
        for (Row r : rows) {
            if (!r.gapRow && r.n > lastPeriod) break;
            drawnUnit += r.gapRow ? gapWeight : 1f;
        }
        if (drawnUnit <= 0f) drawnUnit = 10f;

        float availH = Math.max(40f, H - padB - gridTop);
        float rowH = availH / drawnUnit;

        float y = gridTop;
        Map<Integer, float[]> pos = new LinkedHashMap<Integer, float[]>();
        int[] anchorMin = new int[rows.size() * 2 + 2];
        float[] anchorY = new float[rows.size() * 2 + 2];
        int anchorCount = 0;

        for (Row r : rows) {
            if (!r.gapRow && r.n > lastPeriod) break;
            float h = r.gapRow ? rowH * gapWeight : rowH;
            if (!r.gapRow) {
                pos.put(r.n, new float[]{y, h});
                anchorMin[anchorCount] = mins(r.start);
                anchorY[anchorCount] = y;
                anchorCount++;
                anchorMin[anchorCount] = mins(r.end);
                anchorY[anchorCount] = y + h;
                anchorCount++;
            } else {
                p.setColor(colLine);
                p.setStrokeWidth(Math.max(1f, 0.65f * dp));
                cv.drawLine(padL, y + h / 2f, gridR, y + h / 2f, p);
                if (!isCompactH) {
                    p.setColor(colMuted);
                    p.setTextSize(4.9f * u);
                    drawCenter(cv, r.label, (gridL + gridR) / 2f, y + h / 2f, p);
                }
            }
            y += h;
        }
        if (tailUnit > 0f && anchorCount > 0) {
            anchorMin[anchorCount] = Math.max(maxLateEndMin, anchorMin[anchorCount - 1] + 1);
            anchorY[anchorCount] = y + rowH * tailUnit;
            anchorCount++;
        }
        float maxGridY = gridTop + availH;
        float minBlockH = Math.max(4.5f * dp, rowH * 0.42f);

        // 时间列（左对齐绘制，字体紧凑清晰）
        for (Row r : rows) {
            if (r.gapRow) continue;
            float[] pr = pos.get(r.n);
            if (pr == null) continue;
            p.setColor(colMuted);
            p.setTextSize(4.8f * u);
            cv.drawText(r.start, padL, pr[0] + Math.min(pr[1] * 0.58f, 5.6f * u), p);
        }

        // 计算所有项的精确纵轴像素区间 [yTop .. yBot]
        List<BlockItem> items = new ArrayList<BlockItem>(rawItems.size());
        for (BlockItem bi : rawItems) {
            if (bi.exactStart != null && bi.exactStart.indexOf(':') > 0) {
                int sM = mins(bi.exactStart);
                int eM = (bi.exactEnd != null && bi.exactEnd.indexOf(':') > 0 && mins(bi.exactEnd) > sM)
                        ? mins(bi.exactEnd) : (sM + 45);
                bi.yTop = widgetTimeToY(sM, anchorMin, anchorY, anchorCount, gridTop);
                bi.yBot = Math.max(bi.yTop + minBlockH, widgetTimeToY(eM, anchorMin, anchorY, anchorCount, gridTop));
                if (bi.yBot > maxGridY) {
                    bi.yBot = maxGridY;
                    bi.yTop = Math.max(gridTop, Math.min(bi.yTop, bi.yBot - minBlockH));
                }
            } else {
                float[] r0 = pos.get(bi.start);
                if (r0 == null) continue;
                float[] rEnd = pos.get(bi.endPeriod);
                bi.yTop = r0[0];
                bi.yBot = (rEnd != null) ? (rEnd[0] + rEnd[1]) : (bi.yTop + r0[1] * bi.span);
            }
            bi.textYTop = bi.yTop;
            bi.textYBot = bi.yBot;
            items.add(bi);
        }

        // 按天连续纵轴聚类分配互不重叠的文字净空区间 [textYTop .. textYBot]
        float minWidgetTextH = rowH * 0.70f;
        for (int d = 1; d <= 7; d++) {
            List<BlockItem> dayList = new ArrayList<BlockItem>();
            for (BlockItem bi : items) {
                if (bi.day == d) dayList.add(bi);
            }
            if (dayList.isEmpty()) continue;
            Collections.sort(dayList, new Comparator<BlockItem>() {
                @Override public int compare(BlockItem a, BlockItem b) {
                    if (Math.abs(a.yTop - b.yTop) > 0.5f) return a.yTop < b.yTop ? -1 : 1;
                    return (b.yBot - b.yTop) > (a.yBot - a.yTop) ? 1 : -1;
                }
            });
            List<BlockItem> cluster = new ArrayList<BlockItem>();
            float clusterMaxY = -1f;
            for (BlockItem bi : dayList) {
                if (!cluster.isEmpty() && bi.yTop >= clusterMaxY - 1.2f) {
                    allocateWidgetClusterZones(cluster, minWidgetTextH);
                    cluster.clear();
                }
                if (cluster.isEmpty()) clusterMaxY = -1f;
                if (bi.yBot > clusterMaxY) clusterMaxY = bi.yBot;
                cluster.add(bi);
            }
            if (!cluster.isEmpty()) allocateWidgetClusterZones(cluster, minWidgetTextH);
        }

        Collections.sort(items, new Comparator<BlockItem>() {
            @Override public int compare(BlockItem a, BlockItem b) {
                if (a.custom != b.custom) return a.custom ? 1 : -1;
                return a.yTop < b.yTop ? -1 : (a.yTop > b.yTop ? 1 : 0);
            }
        });

        float colWdp = colW / dp;
        boolean showRoomOnWide = colWdp >= 30f && !isCompactH;
        // 2×3（含 MIUI 标称 140dp 网格，colWdp≈16dp）及所有常规双列宽度统一启用每行 2 字横向排版；仅极端 1 列宽 (<10dp) 才退回单字竖排
        boolean singleColVertical = colWdp < 10.0f;
        float hGap = Math.max(1f, 0.58f * dp);
        float vGap = Math.max(1f, 0.62f * dp);
        float barW = Math.max(1.5f, 1.2f * u);

        // 第一遍：先绘制全部项的真实比例时间跨度色块与左色条，使重叠区自然叠色混色且绝不半透明遮盖后画的文字
        Paint pf = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (BlockItem bi : items) {
            float top = bi.yTop;
            float bottom = bi.yBot;
            if (bottom - top < 2f * vGap + 2f) continue;
            float left = gridL + colW * (bi.day - 1) + hGap;
            float right = gridL + colW * bi.day - hGap;

            float sat = bi.isExam ? 0.76f : 0.62f;
            float fillAlpha = bi.done ? 0.14f : (dark ? 0.30f : 0.27f);
            float lightVal = dark ? 0.65f : 0.54f;
            int fill = hsl(bi.hue, sat, lightVal, fillAlpha);
            int line = hsl(bi.hue, sat, dark ? 0.62f : 0.49f, bi.done ? 0.42f : 0.74f);

            pf.setColor(fill);
            RectF rect = new RectF(left, top + vGap, right, bottom - vGap);
            float br = Math.min(3.4f * u, (right - left) * 0.22f);
            cv.drawRoundRect(rect, br, br, pf);
            pf.setColor(line);
            cv.drawRoundRect(new RectF(left, top + vGap, left + barW, bottom - vGap), barW / 2f, barW / 2f, pf);
        }

        // 第二遍：在每项专属的像素净空区 [textYTop .. textYBot] 内独立裁剪排字，彻底杜绝叠字
        for (BlockItem bi : items) {
            if (bi.hidden) continue;
            float top = bi.textYTop;
            float bottom = bi.textYBot;
            if (bottom - top < 2f * vGap + 3f) continue;
            float left = gridL + colW * (bi.day - 1) + hGap;
            float right = gridL + colW * bi.day - hGap;

            int saveCnt = cv.save();
            cv.clipRect(left, top + vGap, right, bottom - vGap);

            if (bi.splitSub) {
                pf.setColor(colLine);
                pf.setStrokeWidth(Math.max(1f, 0.55f * dp));
                cv.drawLine(left + barW + 1.2f * dp, top + vGap + 0.5f, right - 1.2f * dp, top + vGap + 0.5f, pf);
            }

            p.setColor(bi.done ? colMuted : colText);
            float titleSize = clamp(6.9f * u, 3.6f * dp, 11.5f * dp);
            float innerPadL = barW + 1.0f * dp;
            float innerPadR = 0.85f * dp;
            float innerPadT = ((bottom - top) <= rowH * 1.15f ? 1.5f : 2.0f) * dp;
            float maxW = Math.max(8f, right - left - innerPadL - innerPadR);

            p.setTextSize(titleSize);
            if (!singleColVertical) {
                // 动态实测系统字体宽度，严格保证 2×3 模式下每行稳稳容纳 2 个完整汉字（如 大学/英语/精读/Ⅰ、高等/数学/2）
                float twoCjkW = p.measureText("国国");
                if (twoCjkW > maxW - 0.5f && twoCjkW > 0f) {
                    titleSize = Math.max(3.4f * dp, titleSize * ((maxW - 0.6f) / twoCjkW));
                    p.setTextSize(titleSize);
                }
            }

            String shown = (bi.done ? "✓" : "") + bi.name + (bi.badgeExtra > 0 ? " +" + bi.badgeExtra : "");
            List<String> lines = wrapSmart(shown, p, maxW, singleColVertical);
            Paint.FontMetrics fm = p.getFontMetrics();
            float step = titleSize * 1.15f;
            int maxLines = (int) Math.floor((bottom - top - innerPadT * 2f) / step);
            if (maxLines < 1) maxLines = 1;
            if (maxLines > 10) maxLines = 10;

            int limit = Math.min(lines.size(), maxLines);
            List<String> finalLines = new ArrayList<String>(limit);
            float blockW = 0f;
            for (int li = 0; li < limit; li++) {
                String ln = lines.get(li);
                if (li == maxLines - 1 && lines.size() > maxLines && !singleColVertical) {
                    ln = ellipsizeLine(ln, p, maxW);
                }
                finalLines.add(ln);
                float lw = p.measureText(ln);
                if (lw > blockW) blockW = lw;
            }

            // 多字模式下：保持各行左边缘整齐对齐的同时，将整个文字块在色块内水平居中，消除右侧留白偏斜
            float textLeftX = left + barW + Math.max(1.1f * dp, (right - left - barW - blockW) / 2f);
            float centerX = (left + barW + right) / 2f;
            float ty = top + innerPadT - fm.ascent;
            int drawn = 0;
            for (int li = 0; li < finalLines.size(); li++) {
                String ln = finalLines.get(li);
                if (singleColVertical) {
                    cv.drawText(ln, centerX - p.measureText(ln) / 2f, ty, p);
                } else {
                    cv.drawText(ln, textLeftX, ty, p);
                }
                ty += step;
                drawn++;
            }
            if (drawn > 0) ty -= step;
            float lastTextBottom = ty + fm.descent;

            // 大尺寸横向拉伸（如 3×4 / 4×4）有富余空间时，自适应展示上课教室
            if (showRoomOnWide && bi.room != null && !bi.room.isEmpty() && bottom - lastTextBottom > 15f * u) {
                p.setColor(colSub);
                float rmSize = clamp(5.4f * u, 4.5f * dp, 9.0f * dp);
                p.setTextSize(rmSize);
                List<String> rmLines = wrapSmart(bi.room, p, maxW, false);
                if (!rmLines.isEmpty()) {
                    Paint.FontMetrics rfm = p.getFontMetrics();
                    float rty = lastTextBottom + 1.6f * dp - rfm.ascent;
                    cv.drawText(rmLines.get(0), left + innerPadL, rty, p);
                    lastTextBottom = rty + rfm.descent;
                }
            }

            if (!bi.hideEndLabel && !isCompactH && bi.badgeExtra == 0 && bottom - lastTextBottom > 5.4f * u) {
                p.setColor(colSub);
                p.setTextSize(clamp(4.7f * u, 3.8f * dp, 8.2f * dp));
                String rawEt = (bi.exactEnd != null && bi.exactEnd.length() > 0)
                        ? bi.exactEnd : endTime(periods, bi.endPeriod);
                String et = (bottom < bi.yBot - 2.5f && rawEt.length() > 0) ? ("~" + rawEt) : rawEt;
                if (!et.isEmpty() && p.measureText(et) <= maxW + innerPadL) {
                    cv.drawText(et, right - p.measureText(et) - 1.3f * dp, bottom - 1.8f * dp, p);
                }
            }
            cv.restoreToCount(saveCnt);
        }
    }

    // ---------- 小工具 ----------
    static class Row {
        boolean gapRow;
        int n;
        String start = "", end = "", label = "";
        static Row gap(int g) { Row r = new Row(); r.gapRow = true; r.label = g >= 100 ? "午" : "晚"; return r; }
        static Row period(int n, String s, String e) { Row r = new Row(); r.n = n; r.start = s; r.end = e; return r; }
    }

    private static boolean hasString(JSONArray arr, String target) {
        if (arr == null || target == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            if (target.equals(arr.optString(i))) return true;
        }
        return false;
    }

    private static int parseIsoDow(String ymdStr) {
        try {
            String[] p = ymdStr.split("-");
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]));
            int dw = c.get(java.util.Calendar.DAY_OF_WEEK);
            return dw == java.util.Calendar.SUNDAY ? 7 : (dw - 1);
        } catch (Exception e) {
            return 1;
        }
    }

    private static int nearestPeriodStart(JSONArray periods, int min) {
        int fallback = 1;
        for (int i = 0; i < periods.length(); i++) {
            JSONObject pr = periods.optJSONObject(i);
            if (pr == null) continue;
            int n = pr.optInt("n", i + 1);
            fallback = n;
            if (mins(pr.optString("e")) > min) return n;
        }
        return fallback;
    }

    private static int periodEndFor(JSONArray periods, int min) {
        int best = 1;
        for (int i = 0; i < periods.length(); i++) {
            JSONObject pr = periods.optJSONObject(i);
            if (pr != null && mins(pr.optString("s")) < min) best = pr.optInt("n", i + 1);
        }
        return best;
    }

    private static void drawCenter(Canvas cv, String t, float cx, float cy, Paint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        float base = cy - (fm.ascent + fm.descent) / 2f;
        cv.drawText(t, cx - p.measureText(t) / 2f, base, p);
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                || c == '+' || c == '#' || c == '.' || c == '-';
    }

    private static boolean isOpenPunct(char c) {
        return c == '(' || c == '（' || c == '[' || c == '【' || c == '《' || c == '「';
    }

    private static boolean isClosePunct(char c) {
        return c == ')' || c == '）' || c == ']' || c == '】' || c == '》' || c == '」'
                || c == '、' || c == '，' || c == '：' || c == '·';
    }

    /**
     * 智能排版折行：
     * 1. 将连续英文/数字视为紧凑词元（如 "II"、"101"、"C++" 不在中间硬拆）；
     * 2. 极端窄列（singleColVertical=true）强制每行一个汉字或一个短数字词组，彻底消除 "高/等/数/学2" 底部 L 型突兀折行；
     * 3. 多字列遵循中文避头尾规则（左括号不留行末、右括号/顿号不居行首）。
     */
    private static List<String> wrapSmart(String text, Paint p, float maxW, boolean singleColVertical) {
        List<String> out = new ArrayList<String>();
        if (text == null || text.isEmpty()) return out;

        // 切分为词元：连续 ASCII 字母数字合并为一个 token，其余字符（汉字、罗马数字、括号）单字为一个 token
        List<String> tokens = new ArrayList<String>();
        int n = text.length();
        int idx = 0;
        while (idx < n) {
            char c = text.charAt(idx);
            if (isAsciiWordChar(c)) {
                int j = idx + 1;
                while (j < n && isAsciiWordChar(text.charAt(j)) && (j - idx) < 4) {
                    j++;
                }
                tokens.add(text.substring(idx, j));
                idx = j;
            } else {
                tokens.add(String.valueOf(c));
                idx++;
            }
        }

        if (singleColVertical) {
            for (String tk : tokens) {
                if (!tk.trim().isEmpty()) out.add(tk);
            }
            return out;
        }

        StringBuilder line = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++) {
            String tk = tokens.get(i);
            if (line.length() == 0) {
                line.append(tk);
                continue;
            }
            String cand = line.toString() + tk;
            if (p.measureText(cand) <= maxW) {
                // 若当前加入的是左括号，且下一个词元放不下同一行，则把左括号提前换到下一行避免行尾孤立左括号
                if (tk.length() == 1 && isOpenPunct(tk.charAt(0)) && i + 1 < tokens.size()) {
                    String withNext = cand + tokens.get(i + 1);
                    if (p.measureText(withNext) > maxW) {
                        out.add(line.toString());
                        line.setLength(0);
                        line.append(tk);
                        continue;
                    }
                }
                line.append(tk);
            } else {
                // 若溢出词元是右括号等避头符号，允许轻微紧凑附着在上一行末尾；否则正常换行
                if (tk.length() == 1 && isClosePunct(tk.charAt(0)) && p.measureText(cand) <= maxW * 1.14f) {
                    line.append(tk);
                } else {
                    out.add(line.toString());
                    line.setLength(0);
                    // 若单个英文长词超过 maxW，按字符安全切分
                    if (p.measureText(tk) > maxW && tk.length() > 1) {
                        for (int k = 0; k < tk.length(); k++) {
                            String ch = String.valueOf(tk.charAt(k));
                            if (line.length() > 0 && p.measureText(line.toString() + ch) > maxW) {
                                out.add(line.toString());
                                line.setLength(0);
                            }
                            line.append(ch);
                        }
                    } else {
                        line.append(tk);
                    }
                }
            }
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    private static String ellipsizeLine(String line, Paint p, float maxW) {
        if (line == null || line.isEmpty()) return "";
        String ell = "…";
        if (p.measureText(line + ell) <= maxW) return line + ell;
        String s = line;
        while (s.length() > 1 && p.measureText(s + ell) > maxW) {
            s = s.substring(0, s.length() - 1);
        }
        return s + ell;
    }

    private static String endTime(JSONArray periods, int n) {
        for (int i = 0; i < periods.length(); i++) {
            JSONObject pr = periods.optJSONObject(i);
            if (pr != null && pr.optInt("n") == n) return pr.optString("e", "");
        }
        return "";
    }

    private static int mins(String hm) {
        try {
            String[] a = hm.split(":");
            return Integer.parseInt(a[0]) * 60 + Integer.parseInt(a[1]);
        } catch (Exception e) {
            return 0;
        }
    }

    static int nameHue(String name) {
        int h = 0;
        for (int i = 0; i < name.length(); i++) h = (h * 31 + name.charAt(i)) % 360;
        return 190 + (h % 150);
    }

    static int hsl(int hue, float sat, float light, float alpha) {
        float c = (1 - Math.abs(2 * light - 1)) * sat;
        float hp = ((hue % 360) + 360) % 360 / 60f;
        float x = c * (1 - Math.abs(hp % 2 - 1));
        float r = 0, g = 0, b = 0;
        if (hp < 1) { r = c; g = x; }
        else if (hp < 2) { r = x; g = c; }
        else if (hp < 3) { g = c; b = x; }
        else if (hp < 4) { g = x; b = c; }
        else if (hp < 5) { r = x; b = c; }
        else { r = c; b = x; }
        float m = light - c / 2;
        return Color.argb((int) (alpha * 255), (int) ((r + m) * 255), (int) ((g + m) * 255), (int) ((b + m) * 255));
    }

    private static int isoDow(Date d) {
        int d0 = d.getDay();
        return d0 == 0 ? 7 : d0;
    }

    private static Date mondayOf(Date d) {
        Date x = new Date(d.getYear(), d.getMonth(), d.getDate());
        return new Date(x.getTime() - (isoDow(x) - 1) * 86400000L);
    }

    private static Date addDays(Date d, int n) {
        return new Date(d.getTime() + n * 86400000L);
    }

    private static String ymd(Date d) {
        return String.format(Locale.US, "%04d-%02d-%02d", d.getYear() + 1900, d.getMonth() + 1, d.getDate());
    }
}
