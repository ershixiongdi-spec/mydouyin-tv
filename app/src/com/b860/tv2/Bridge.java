package com.b860.tv2;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * 启动随 APK 打包的 tvbridged（新版 MyDouyin 核心，Linux/ARM 静态二进制），
 * 它会打印一行 "BRIDGE {apiBaseUrl,token}"，之后所有数据都走本地 HTTP 接口。
 */
public final class Bridge {
    private static final String TAG = "TV2";
    private static final int CORE_VER = 2;

    private static String base;
    private static String token;
    private static Process proc;
    private static Context appCtx;

    public static synchronized String base() { return base; }
    public static synchronized String token() { return token; }

    /** 确保核心已启动；可重复调用 */
    public static synchronized void ensure(Context ctx) throws Exception {
        if (appCtx == null) appCtx = ctx.getApplicationContext();
        if (base != null) return;
        File bin = extract(appCtx);
        File data = new File(appCtx.getFilesDir(), "core");
        File cache = new File(appCtx.getCacheDir(), "core");
        if (!data.exists()) data.mkdirs();
        if (!cache.exists()) cache.mkdirs();

        ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(), data.getAbsolutePath(), cache.getAbsolutePath());
        Map<String, String> env = pb.environment();
        env.put("HOME", data.getAbsolutePath());
        env.put("TMPDIR", cache.getAbsolutePath());
        // 4.4 自带根证书库太旧（Let's Encrypt 之类直接校验不过），
        // 影视的片源站点几乎全是 https，这里把 APK 里的 Mozilla 根证书喂给 Go 核心。
        // Go 的 x509 会优先读 SSL_CERT_FILE，不认 Android 那套 cacerts 目录。
        File ca = caFile(appCtx);
        if (ca != null) {
            env.put("SSL_CERT_FILE", ca.getAbsolutePath());
            Log.i(TAG, "core CA " + ca.getAbsolutePath());
        }
        // 注意：不要设 GODEBUG=http2client=0。以前为了绕开 haiwaiKan 的
        // "stream error: PROTOCOL_ERROR" 关过 HTTP/2，结果非凡(ffzy)的视频 CDN
        // https://super.ffzy-online6.com/... 在 HTTP/1.1 下直接回 h2 帧
        // （malformed HTTP response "\x00\x00\x1e\x04..."），影视里就报
        // "视频流打不开"。这条网络能正常走 h2，保持 Go 默认即可。
        pb.redirectErrorStream(true);
        proc = pb.start();
        final BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"));
        long deadline = System.currentTimeMillis() + 90000;
        while (System.currentTimeMillis() < deadline) {
            String line = reader.readLine();
            if (line == null) break;
            if (line.startsWith("BRIDGE ")) {
                JSONObject o = new JSONObject(line.substring(7));
                base = o.getString("apiBaseUrl");
                token = o.getString("token");
                Log.i(TAG, "core ready " + base + " token=" + token);
                break;
            }
            Log.i(TAG, "core: " + line);
        }
        // 继续抽干 stdout/stderr，避免核心写满管道阻塞
        Thread drain = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String l;
                    while ((l = reader.readLine()) != null) Log.i(TAG, "core: " + l);
                } catch (Throwable ignored) {
                }
            }
        }, "core-drain");
        drain.setDaemon(true);
        drain.start();
        if (base == null) throw new Exception("核心没有启动起来");
    }

    private static File extract(Context ctx) throws Exception {
        File bin = new File(ctx.getFilesDir(), "tvbridged");
        File ver = new File(ctx.getFilesDir(), "core.ver");
        String have = ver.exists() ? new String(readAll(ver), "UTF-8").trim() : "";
        if (!bin.exists() || !have.equals(String.valueOf(CORE_VER))) {
            InputStream is = ctx.getAssets().open("tvbridged");
            FileOutputStream fos = new FileOutputStream(bin);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.close();
            is.close();
            bin.setExecutable(true, false);
            FileOutputStream vf = new FileOutputStream(ver);
            vf.write(String.valueOf(CORE_VER).getBytes("UTF-8"));
            vf.close();
            Log.i(TAG, "core extracted " + CORE_VER);
        }
        return bin;
    }

    /** 把 assets/cacert.pem 落到私有目录，返回给核心用的路径；失败返回 null */
    private static File caFile(Context ctx) {
        File ca = new File(ctx.getFilesDir(), "cacert.pem");
        try {
            if (ca.exists() && ca.length() > 64 * 1024) return ca;
            InputStream is = ctx.getAssets().open("cacert.pem");
            FileOutputStream fos = new FileOutputStream(ca);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.close();
            is.close();
            return ca;
        } catch (Throwable t) {
            Log.w(TAG, "ca extract failed: " + t);
            return ca.exists() ? ca : null;
        }
    }

    private static byte[] readAll(File f) throws Exception {
        InputStream is = new java.io.FileInputStream(f);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        return bos.toByteArray();
    }

    public static String get(String path) throws Exception {
        ensureIfNeeded();
        String url = base + path + (path.contains("?") ? "&" : "?") + "token=" + token;
        return request("GET", url, null);
    }

    public static String post(String path, String body) throws Exception {
        ensureIfNeeded();
        String url = base + path + (path.contains("?") ? "&" : "?") + "token=" + token;
        return request("POST", url, body);
    }

    public static String delete(String path) throws Exception {
        ensureIfNeeded();
        String url = base + path + (path.contains("?") ? "&" : "?") + "token=" + token;
        return request("DELETE", url, null);
    }

    private static void ensureIfNeeded() throws Exception {
        if (base == null && appCtx != null) ensure(appCtx);
        if (base == null) throw new Exception("核心未就绪");
    }

    private static String request(String method, String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(45000);
        c.setRequestProperty("Accept", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.close();
        }
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = readStream(is);
        c.disconnect();
        if (code >= 400 && (text == null || text.length() == 0)) throw new Exception("HTTP " + code);
        return text;
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        BufferedReader r = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192];
        int n;
        while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        r.close();
        return sb.toString();
    }
}

