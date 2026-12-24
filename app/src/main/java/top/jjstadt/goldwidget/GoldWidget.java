package top.jjstadt.goldwidget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;


public class GoldWidget extends AppWidgetProvider {

    public static final String ACTION_REFRESH = "top.jjstadt.goldwidget.ACTION_REFRESH";
    public static final String ACTION_CB = "top.jjstadt.goldwidget.ACTION_CB";
    public static final String ACTION_AUTO = "top.jjstadt.goldwidget.ACTION_AUTO";

    static final String PREF = "goldwidget";
    static final String K_DAY = "day";        // yyyyMMdd
    static final String K_BASE = "base";      // 开盘/首笔基准价（元/克）
    static final String K_POINTS = "points";  // 当日采样 "v@v@v"
    static final String K_LAST = "last";      // 最近一次价格
    static final String K_TS = "ts";
    static final String K_OK = "ok";          // 1 上次成功；0 失败 → 显示缓存
    static final String K_RAN = "ran";        // 上次自动拉取时间

    static final int UP = 0xFF4FB877, DOWN = 0xFFE26D7D, FLAT = 0xFFAEB4BE;
    static final int GOLD = 0xFFE3B25A, WHITE = 0xFFFFFFFF, SUB = 0xFFAEB4BE, LINE = 0x33FFFFFF;

    static final Object LOCK = new Object();

    // ---------- 生命周期 ----------

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) render(c, m, id);
        maybeAutoRefresh(c, false);
    }

    @Override
    public void onEnabled(Context c) {
        super.onEnabled(c);
        RefreshJob.schedule(c);
    }

    @Override
    public void onDisabled(Context c) {
        super.onDisabled(c);
        RefreshJob.cancel(c);
    }

    @Override
    public void onReceive(final Context ctx, Intent i) {
        super.onReceive(ctx, i);
        if (i == null || i.getAction() == null) return;
        final Context c = ctx.getApplicationContext();
        String a = i.getAction();
        final int[] ids = idsOf(c, i);
        if (ACTION_REFRESH.equals(a) || ACTION_AUTO.equals(a)) {
            final boolean manual = ACTION_REFRESH.equals(a);
            synchronized (LOCK) {
                store(c).edit().putInt("loading", manual ? 2 : 1).commit();
            }
            for (int id : (ids.length > 0 ? ids : allIds(c))) render(c, AppWidgetManager.getInstance(c), id);
            new Thread(new Runnable() {
                public void run() {
                    doRefresh(c, manual);
                }
            }, "gold-refresh").start();
        } else if (ACTION_CB.equals(a)) {
            // 后台线程：若期间已有新一次刷新开始，忽略本次结果
            boolean stale = i.getBooleanExtra("stale", false);
            synchronized (LOCK) {
                if (store(c).getLong("loading", 0) == 0 && !stale) return;
                store(c).edit().putLong("loading", 0).commit();
            }
            double price = i.getDoubleExtra("price", 0);
            String err = i.getStringExtra("err");
            applyResult(c, price, err);
            int[] target = ids;
            if (target.length == 0) target = allIds(c);
            for (int id : target) render(c, AppWidgetManager.getInstance(c), id);
        }
    }

    // ---------- 刷新逻辑 ----------

    /** 自动刷新：30 分钟内最多一次，失败时不打扰（等系统下次周期）。 */
    static void maybeAutoRefresh(Context c, boolean force) {
        SharedPreferences sp = store(c);
        if (!force && System.currentTimeMillis() - sp.getLong(K_RAN, 0) < 30 * 60_000L) return;
        synchronized (LOCK) {
            if (sp.getLong("loading", 0) != 0) return;
            sp.edit().putLong("loading", 0).putLong(K_RAN, System.currentTimeMillis()).commit();
        }
        Intent in = new Intent(c, GoldWidget.class).setAction(ACTION_AUTO);
        try {
            c.sendBroadcast(in);
        } catch (Throwable t) {
            synchronized (LOCK) {
                store(c).edit().putLong("loading", 0).commit();
            }
        }
    }

    static void doRefresh(Context c, boolean manual) {
        int[] ids = allIds(c);
        long seq = store(c).getLong("loading", 0);
        Quote.Result r = null;
        String err = null;
        for (String ep : Quote.ENDPOINTS) {
            try {
                r = Quote.fetch(ep);
                if (r != null && r.price > 0) break;
                r = null;
            } catch (Throwable t) {
                err = t.getMessage();
            }
        }
        boolean still = store(c).getLong("loading", 0) == seq;
        if (!still && !manual) return; // 已有更新的一次接管
        Intent cb = new Intent(c, GoldWidget.class).setAction(ACTION_CB);
        if (r != null) {
            cb.putExtra("price", r.price);
            cb.putExtra("manual", manual);
        } else {
            cb.putExtra("err", err == null ? "获取失败" : err);
        }
        cb.putExtra("stale", !still);
        c.sendBroadcast(cb);
    }

    static void applyResult(Context c, double price, String err) {
        long now = System.currentTimeMillis();
        SharedPreferences sp = store(c);
        SharedPreferences.Editor ed = sp.edit();
        String day = ymd(now);
        double base = sp.getFloat(K_BASE, 0f);
        String pts = sp.getString(K_POINTS, "");
        String pday = sp.getString(K_DAY, "");
        StringBuilder sb = new StringBuilder();
        if (!pday.equals(day) || base <= 0 || pts.length() == 0) {
            base = price;
            pts = "";
        } else sb.append(pts);
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '@') sb.append('@');
        sb.append(String.format(Locale.US, "%.4f", price));
        // 最多保留 400 个点
        String all = sb.toString();
        if (all.length() > 400 * 8) {
            List<Double> keep = splitPoints(all);
            all = join(keep.subList(Math.max(0, keep.size() - 240), keep.size()));
        }
        ed.putString(K_DAY, day);
        ed.putFloat(K_BASE, (float) base);
        ed.putString(K_POINTS, all);
        ed.putFloat(K_LAST, (float) price);
        ed.putLong(K_TS, now);
        ed.putInt(K_OK, 1);
        ed.putString("err", "");
        ed.apply();
    }

    // ---------- 渲染 ----------

    static void render(Context c, AppWidgetManager m, int id) {
        SharedPreferences sp = store(c);
                double price = sp.getFloat(K_LAST, 0f);
        double base = sp.getFloat(K_BASE, 0f);
        long ts = sp.getLong(K_TS, 0);
        boolean ok = sp.getInt(K_OK, 0) == 1;
        int loading = sp.getInt("loading", 0);
        String err = sp.getString("err", "");

        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget_gold);

        boolean has = price > 0;
        boolean cache = !loading && (!ok || lastIsFail(sp));
        if (has) {
            rv.setTextViewText(R.id.tvPrice, String.format(Locale.US, "%.2f", price));
            rv.setViewVisibility(R.id.tvUnit, View.VISIBLE);
            double diff = price - (base > 0 ? base : price);
            double pct = base > 0 ? diff / base * 100 : 0;
            int col = colorOf(diff);
            rv.setTextViewText(R.id.tvChange, String.format(Locale.US, "%s%.2f  %s%.2f%%", diff >= 0 ? "+" : "", diff, diff >= 0 ? "+" : "", pct));
            rv.setTextColor(R.id.tvChange, col);
            rv.setTextViewText(R.id.tvCalc, String.format(Locale.US, "10克 ¥%,.0f    50克 ¥%,.0f    100克 ¥%,.0f", price * 10, price * 50, price * 100));
        } else {
            rv.setTextViewText(R.id.tvPrice, loading != 0 ? "获取中" : "--");
            rv.setViewVisibility(R.id.tvUnit, View.GONE);
            rv.setTextViewText(R.id.tvChange, "");
            rv.setTextViewText(R.id.tvCalc, "");
        }

        String time;
        if (loading != 0) time = "刷新中…";
        else if (ts > 0) time = "更新 " + DateFormat.format("MM-dd HH:mm", new Date(ts));
        else time = "尚未获取";
        rv.setTextViewText(R.id.tvUpdated, time);

        boolean showCache = cache;
        rv.setViewVisibility(R.id.tvNotice, showCache ? View.VISIBLE : View.GONE);
        if (showCache) rv.setTextViewText(R.id.tvNotice, "显示缓存 · " + (err.length() > 0 ? err : "获取失败，以建行为准"));

        rv.setImageViewBitmap(R.id.imgTrend, chart(c, sp, price, loading != 0));
        rv.setImageViewResource(R.id.btnRefresh, loading != 0 ? R.drawable.ic_refresh_busy : R.drawable.ic_refresh);

        Intent re = new Intent(c, GoldWidget.class).setAction(ACTION_REFRESH).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, new int[]{id});
        rv.setOnClickPendingIntent(R.id.btnRefresh, PendingIntent.getBroadcast(c, 100 + id, re, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse("https://m.ccb.com/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        rv.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, 9000 + id, open, PendingIntent.FLAG_IMMUTABLE));

        try {
            m.updateAppWidget(id, rv);
        } catch (Throwable t) {
        }
    }


    static boolean lastIsFail(SharedPreferences sp) {
        // 从无成功记录，或上次失败时间晚于最近成功 → 当前显示的不是有效新数据
        long good = sp.getLong("goodTs", 0), bad = sp.getLong("badTs", 0);
        return good == 0 || bad > good;
    }

    static boolean unused(SharedPreferences sp) {
        return System.currentTimeMillis() - sp.getLong(K_TS, 0) > 36 * 3600_000L;
    }

    static int colorOf(double d) {
        if (d > 0.0001) return UP;
        if (d < -0.0001) return DOWN;
        return FLAT;
    }

    // ---------- 走势图 ----------

    static Bitmap chart(Context c, SharedPreferences sp, double price, boolean loading) {
        int w = Math.max(80, dp(c, 316)), h = Math.max(40, dp(c, 76));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(Color.TRANSPARENT);
        List<Double> pts = splitPoints(sp.getString(K_POINTS, ""));
        if (loading && price > 0) pts.add(price);
        double base = sp.getFloat(K_BASE, 0f);
        if (pts.isEmpty()) {
            return b;
        }
        if (!(base > 0)) base = pts.get(0);
        double lo = base, hi = base;
        for (double p : pts) {
            lo = Math.min(lo, p);
            hi = Math.max(hi, p);
        }
        double span = hi - lo;
        if (span < hi * 0.0008) {
            double mid = (hi + lo) / 2;
            hi = mid + hi * 0.0008 / 2 + 1e-6;
            lo = mid - (hi - mid);
        } else {
            hi += span * 0.15;
            lo -= span * 0.15;
        }
        float pad = dp(c, 6);
        float pw = w - 2 * pad, ph = h - 2 * pad;
        int col = colorOf(pts.get(pts.size() - 1) - base);
        Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
        dash.setColor(LINE);
        dash.setStrokeWidth(1);
        for (float x = pad; x < w - pad; x += dp(c, 9)) {
            float yBase = pad + ph * (float) (1 - (base - lo) / (hi - lo));
            cv.drawLine(x, yBase, Math.min(x + dp(c, 4), w - pad), yBase, dash);
        }
        int n = pts.size();
        float[] xs = new float[n], ys = new float[n];
        for (int k = 0; k < n; k++) {
            xs[k] = n == 1 ? pad + pw / 2 : pad + pw * k / (n - 1);
            ys[k] = pad + ph * (float) (1 - (pts.get(k) - lo) / (hi - lo));
        }
        Path line = new Path(), area = new Path();
        line.moveTo(xs[0], ys[0]);
        area.moveTo(xs[0], h);
        area.lineTo(xs[0], ys[0]);
        for (int k = 1; k < n; k++) {
            float xm = (xs[k - 1] + xs[k]) / 2;
            line.cubicTo(xm, ys[k - 1], xm, ys[k], xs[k], ys[k]);
            area.cubicTo(xm, ys[k - 1], xm, ys[k], xs[k], ys[k]);
        }
        area.lineTo(xs[n - 1], h);
        area.close();
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(new android.graphics.LinearGradient(0, 0, 0, h, col & 0x66FFFFFF, col & 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
        cv.drawPath(area, fill);
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setColor(col);
        stroke.setStrokeWidth(dp(c, 2));
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        if (n == 1) cv.drawPoint(xs[0], ys[0]);
        cv.drawPath(line, stroke);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(col);
        cv.drawCircle(xs[n - 1], ys[n - 1], dp(c, 3), dot);
        return b;
    }

    // ---------- 工具 ----------

    static List<Double> splitPoints(String s) {
        List<Double> out = new ArrayList<Double>();
        if (s == null) return out;
        for (String p : s.split("@")) {
            if (p.length() == 0) continue;
            try {
                out.add(Double.parseDouble(p));
            } catch (Throwable t) {
            }
        }
        return out;
    }

    static String join(List<Double> l) {
        StringBuilder sb = new StringBuilder();
        for (double d : l) {
            sb.append(String.format(Locale.US, "%.4f", d)).append('@');
        }
        return sb.toString();
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static String ymd(long t) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(t);
        return String.format(Locale.US, "%04d%02d%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    static SharedPreferences store(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static int[] allIds(Context c) {
        try {
            return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, GoldWidget.class));
        } catch (Throwable t) {
            return new int[0];
        }
    }

    static int[] idsOf(Context c, Intent i) {
        int[] ex = i.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS);
        if (ex != null && ex.length > 0) return ex;
        int self = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (self != AppWidgetManager.INVALID_APPWIDGET_ID) return new int[]{self};
        return allIds(c);
    }
}
