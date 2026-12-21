package com.b860.tv2;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本地转发代理。
 *
 * 4.4 的 MediaPlayer 既处理不好 https，也没法带 Referer/Cookie。
 * 这里在 127.0.0.1 上开一个极简 HTTP 服务：播放器只跟它说明文 HTTP，
 * 由它用内置根证书去连真实的 https 地址、带上各平台要求的请求头、跟随 302，
 * 并把 Range 原样透传（这样拖动/边下边播都正常）。
 */
public final class LocalProxy {
    private static LocalProxy inst;

    public static synchronized LocalProxy get(Context ctx) {
        if (inst == null) inst = new LocalProxy(ctx.getApplicationContext());
        return inst;
    }

    private final Context ctx;
    private final Map<String, Entry> entries = new ConcurrentHashMap<String, Entry>();
    private final AtomicInteger seq = new AtomicInteger(1);
    private ServerSocket server;
    private int port = -1;

    private static final class Entry {
        final String url;
        final Map<String, String> headers;

        Entry(String url, Map<String, String> headers) {
            this.url = url;
            this.headers = headers == null ? new HashMap<String, String>() : headers;
        }
    }

    private LocalProxy(Context c) {
        this.ctx = c;
    }

    /** 把远端地址登记成一条本地可播地址 */
    public synchronized String register(String url, Map<String, String> headers) {
        if (port < 0) start();
        String token = Integer.toHexString(seq.getAndIncrement());
        Map<String, String> h = new HashMap<String, String>();
        if (headers != null) h.putAll(headers);
        // 各平台 CDN 都要自己的 Referer，缺了直接 403（播放器会拿到一段 HTML 变成绿屏）
        boolean hasReferer = false;
        for (String k : h.keySet()) {
            if ("referer".equalsIgnoreCase(k)) hasReferer = true;
        }
        if (!hasReferer) {
            String ref = refererFor(url);
            if (ref != null) h.put("Referer", ref);
        }
        if (!containsKey(h, "User-Agent")) {
            h.put("User-Agent", "Mozilla/5.0 (Linux; Android 4.4.2) AppleWebKit/537.36 Chrome/120.0 Safari/537.36");
        }
        entries.put(token, new Entry(url, h));
        return "http://127.0.0.1:" + port + "/v/" + token;
    }

    private static boolean containsKey(Map<String, String> m, String key) {
        for (String k : m.keySet()) {
            if (k.equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    static String refererFor(String url) {
        if (url.contains("hdslb.com") || url.contains("bilivideo.com") || url.contains("bilibili.com")) {
            return "https://www.bilibili.com/";
        }
        if (url.contains("googlevideo") || url.contains("youtube") || url.contains("ytimg")) {
            return "https://www.youtube.com/";
        }
        if (url.contains("bwcgee.cn") || url.contains("yichengwlkj")) {
            return "https://mh.yichengwlkj.com/";
        }
        // 抖音 CDN 不带 Referer 反而正常，保持原样
        return null;
    }

    private void start() {
        try {
            server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            port = server.getLocalPort();
            drainErr();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    accept();
                }
            }, "proxy-accept");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            android.util.Log.e("B860Dy", "proxy start fail " + t);
            port = -1;
        }
    }

    private void drainErr() {
        try {
            final ServerSocket s = server;
        } catch (Throwable ignored) {
        }
    }

    private void accept() {
        while (true) {
            try {
                final Socket socket = server.accept();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        serve(socket);
                    }
                }, "proxy-conn");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        InputStream rawIn = null;
        OutputStream out = null;
        HttpURLConnection conn = null;
        try {
            socket.setSoTimeout(15000);
            rawIn = new BufferedInputStream(socket.getInputStream());
            out = socket.getOutputStream();

            // 请求行 + 头部（只需要 Range）
            String line = readLine(rawIn);
            if (line == null) return;
            String range = null;
            while (true) {
                String h = readLine(rawIn);
                if (h == null || h.length() == 0) break;
                int c = h.indexOf(':');
                if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("Range")) {
                    range = h.substring(c + 1).trim();
                }
            }

            String path = line.split(" ").length > 1 ? line.split(" ")[1] : "/";
            boolean head = line.startsWith("HEAD");
            String token = path.startsWith("/v/") ? path.substring(3) : "";
            Entry e = entries.get(token);
            if (e == null) {
                writeHead(out, 404, "text/plain", 0, null);
                return;
            }

            conn = Tls.open(ctx, e.url, e.headers);
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (range != null) conn.setRequestProperty("Range", range);
            if (head) conn.setRequestMethod("HEAD");

            int code = conn.getResponseCode();
            String type = conn.getContentType();
            if (type == null || type.length() == 0) type = "video/mp4";
            long len = conn.getContentLength();
            String contentRange = conn.getHeaderField("Content-Range");

            if (code != 200 && code != 206) {
                android.util.Log.w("B860Dy", "upstream " + code + " for " + e.url.substring(0, Math.min(60, e.url.length())));
                writeHead(out, 404, "text/plain", 0, null);
                return;
            }

            android.util.Log.i("B860Dy", "req " + token + " range=" + range + " head=" + head
                    + " -> up " + code + " len=" + len + " cr=" + contentRange);
            writeHead(out, code, type, len, contentRange);
            if (head) return;
            InputStream is = conn.getInputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            long sent = 0;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
                sent += n;
            }
            android.util.Log.i("B860Dy", "done " + token + " sent=" + sent);
        } catch (Throwable t) {
            android.util.Log.w("B860Dy", "proxy serve: " + t);
        } finally {
            try {
                if (conn != null) conn.disconnect();
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
            try {
                socket.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void writeHead(OutputStream out, int code, String type, long len, String contentRange) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(code == 206 ? " Partial Content" : " OK").append("\r\n");
        sb.append("Content-Type: ").append(type).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        if (len >= 0) sb.append("Content-Length: ").append(len).append("\r\n");
        if (contentRange != null) sb.append("Content-Range: ").append(contentRange).append("\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.flush();
    }

    private String readLine(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 4096) break;
        }
        if (c < 0 && sb.length() == 0) return null;
        return sb.toString();
    }

    /** 下载到本地文件（备用路径，代理不通时兜底） */
    public static boolean download(Context ctx, String url, Map<String, String> headers, java.io.File to) {
        InputStream is = null;
        FileOutputStream fos = null;
        HttpURLConnection c = null;
        try {
            c = Tls.open(ctx, url, headers);
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (c.getResponseCode() / 100 != 2) return false;
            is = c.getInputStream();
            fos = new FileOutputStream(to);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.flush();
            return to.length() > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (fos != null) fos.close();
            } catch (Throwable ignored) {
            }
            try {
                if (is != null) is.close();
            } catch (Throwable ignored) {
            }
            try {
                if (c != null) c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }
}

