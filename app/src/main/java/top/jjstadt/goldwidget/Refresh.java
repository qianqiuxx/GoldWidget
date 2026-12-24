package top.jjstadt.goldwidget;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;
import android.os.SystemClock;




import java.util.ArrayList;
import java.util.List;

public class Quote {

    /** 数据源（均为公开行情接口，返回人民币/克）： */
    /** 1) 东方财富：现货黄金 XAU 人民币计价 */
    public static final String EASTMONEY = "EM";
    /** 2) 新浪：上海黄金交易所 Au9999 */
    public static final String SINA_SGE = "SINA_SGE";
    /** 3) 新浪：伦敦金（美元/盎司）× 美元人民币汇率 ÷ 31.1035 */
    public static final String SINA_LONDON = "SINA_LONDON";

    public static final String[] ENDPOINTS = {EASTMONEY, SINA_SGE, SINA_LONDON};

    public static class Result {
        public double price;
        public String source;
    }

    static String get(String url) throws Exception {
        return Net.get(url);
    }

    static List<String> nums(String s) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (int k = 0; k < s.length(); k++) {
            char ch = s.charAt(k);
            if ((ch >= '0' && ch <= '9') || ch == '.' || ch == '-') cur.append(ch);
            else if (cur.length() > 0) {
                out.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    static double d(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable t) {
            return Double.NaN;
        }
    }

    public static Result fetch(String ep) throws Exception {
        Result r = new Result();
        if (EASTMONEY.equals(ep)) {
            String j = get("https://push2.eastmoney.com/api/qt/clist/get?pn=1&pz=20&po=1&np=1&fltt=2&invt=2&fid=f3&fs=m:120&fields=f1,f2,f3,f4,f12,f13,f14,f152");
            JSONObject o = new JSONObject(j);
            JSONArray arr = o.getJSONObject("data").getJSONArray("diff");
            for (int k = 0; k < arr.length(); k++) {
                JSONObject it = arr.getJSONObject(k);
                String name = it.optString("f14", "");
                if (name.contains("现货黄金") || name.contains("黄金")) {
                    double p = it.optDouble("f2", Double.NaN);
                    if (!Double.isNaN(p) && p > 100) {
                        r.price = p;
                        r.source = "东方财富·" + name;
                        return r;
                    }
                }
            }
            throw new Exception("无黄金行情");
        }
        if (SINA_SGE.equals(ep)) {
            String txt = get("https://hq.sinajs.cn/list=gds_AU9999");
            List<String> v = nums(txt);
            double p = Double.NaN;
            for (String s : v) {
                double x = d(s);
                if (!Double.isNaN(x) && x > 100) {
                    p = x;
                    break;
                }
            }
            if (Double.isNaN(p)) throw new Exception("Au9999 无数据");
            r.price = p;
            r.source = "上金所 Au9999";
            return r;
        }
        if (SINA_LONDON.equals(ep)) {
            String txt = get("https://hq.sinajs.cn/list=hf_XAU,fx_susdcny");
            String[] parts = txt.split("\n");
            double xau = Double.NaN, fx = Double.NaN;
            for (String line : parts) {
                List<String> v = nums(line);
                if (line.contains("hf_XAU")) {
                    for (String s : v) {
                        double x = d(s);
                        if (!Double.isNaN(x) && x > 500) {
                            xau = x;
                            break;
                        }
                    }
                } else if (line.contains("fx_susdcny")) {
                    for (String s : v) {
                        double x = d(s);
                        if (!Double.isNaN(x) && x > 1 && x < 20) {
                            fx = x;
                            break;
                        }
                    }
                }
            }
            if (Double.isNaN(xau) || Double.isNaN(fx)) throw new Exception("伦敦金/汇率无数据");
            r.price = xau * fx / 31.1034768d;
            r.source = "伦敦金换算";
            return r;
        }
        throw new Exception("未知数据源");
    }

    // ---------- 后台周期刷新 ----------

    public static class RefreshJob extends JobService {
        public static final int JOB_ID = 0x6F01;

        public static void schedule(Context c) {
            try {
                JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
                if (js == null) return;
                PersistableBundle pb = new PersistableBundle();
                pb.putBoolean("exact", false);
                JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, RefreshJob.class))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .setExtras(pb);
                b.setPeriodic(15 * 60_000L, 10 * 60_000L);
                int rc = js.schedule(b.build());
                if (rc != JobScheduler.RESULT_SUCCESS) {
                    b = new JobInfo.Builder(JOB_ID, new ComponentName(c, RefreshJob.class))
                            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
                    if (android.os.Build.VERSION.SDK_INT >= 24) b.setMinimumLatency(30 * 1000L);
                    js.schedule(b.build());
                }
            } catch (Throwable t) {
            }
        }

        public static void cancel(Context c) {
            try {
                JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
                if (js != null) js.cancel(JOB_ID);
            } catch (Throwable t) {
            }
        }

        public boolean onStartJob(JobParameters p) {
            final JobParameters fp = p;
            final Context c = getApplicationContext();
            new Thread(new Runnable() {
                public void run() {
                    GoldWidget.maybeAutoRefresh(c, true);
                    SystemClock.sleep(4000);
                    boolean more = p.isExtrasLoaded() ? true : false;
                    jobFinished(fp, false);
                }
            }).start();
            return true;
        }

        public boolean onStopJob(JobParameters p) {
            return false;
        }
    }

    public static class Boot extends BroadcastReceiver {
        public void onReceive(Context c, Intent i) {
            RefreshJob.schedule(c);
            try {
                GoldWidget.maybeAutoRefresh(c, true);
            } catch (Throwable t) {
            }
        }
    }
}
