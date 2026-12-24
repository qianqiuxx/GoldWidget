package top.jjstadt.goldwidget;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

public class Net {

    static final String UA = "Mozilla/5.0 (Linux; Android 12; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36";

    public static String get(String url) throws Exception {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("GET");
            con.setConnectTimeout(8000);
            con.setReadTimeout(10000);
            con.setRequestProperty("User-Agent", UA);
            con.setRequestProperty("Accept", "*/*");
            con.setRequestProperty("Accept-Encoding", "gzip");
            con.setRequestProperty("Referer", "https://finance.sina.com.cn/");
            int code = con.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? con.getInputStream() : con.getErrorStream();
            if (in == null) throw new Exception("HTTP " + code);
            String enc = con.getContentEncoding();
            if (enc != null && enc.toLowerCase().contains("gzip")) in = new GZIPInputStream(in);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            byte[] raw = bo.toByteArray();
            String cs = "UTF-8";
            String ct = con.getContentType();
            if (ct != null) {
                String u = ct.toUpperCase();
                if (u.contains("GBK") || u.contains("GB2312")) cs = "GBK";
            }
            String s = new String(raw, cs);
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code + " " + s.substring(0, Math.min(s.length(), 120)));
            return s;
        } finally {
            if (con != null) con.disconnect();
        }
    }
}
