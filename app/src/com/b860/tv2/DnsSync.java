package com.b860.tv2;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 让核心用的 /etc/resolv.conf 跟着当前网络走。
 *
 * 为什么需要它：Go 编译成纯静态二进制（没有 cgo），解析域名只认 /etc/resolv.conf。
 * 而这台盒子的 DHCP 只更新 net.dns1 / dhcp.*.dns1，不重写 resolv.conf，
 * 于是换网络后文件里还是上一个网络的 DNS，核心所有请求都变成
 *   dial tcp: lookup xxx on 10.0.0.21:53: i/o timeout
 * 表现为"App 能打开，但一个平台都刷不出来"。
 */
public final class DnsSync {

    private static final String TAG = "TV2DNS";
    private static final String RESOLV = "/system/etc/resolv.conf";

    /** 兜底公共 DNS：换到任何有外网的环境都能解析（网关 DNS 不通时的保险） */
    private static final String[] FALLBACK = {"223.5.5.5", "119.29.29.29"};

    /** 最近一次同步结果，给界面提示用 */
    public static volatile String lastState = "未检查";
    public static volatile boolean lastOk = false;

    private DnsSync() {
    }

    public static synchronized boolean sync(Context ctx) {
        String d1 = prop("net.dns1");
        String d2 = prop("net.dns2");
        if (d1.length() == 0) {
            // 部分 ROM 只在 DHCP 属性里留一份
            String ifc = iface();
            d1 = prop("dhcp." + ifc + ".dns1");
            d2 = prop("dhcp." + ifc + ".dns2");
        }
        d1 = d1.trim();
        d2 = d2.trim();
        if (d1.length() == 0) {
            lastState = "系统还没拿到 DNS（可能没连上网）";
            lastOk = false;
            Log.d(TAG, lastState);
            return false;
        }

        StringBuilder want = new StringBuilder();
        want.append("nameserver ").append(d1).append('\n');
        if (d2.length() > 0 && !d2.equals(d1)) {
            want.append("nameserver ").append(d2).append('\n');
        }
        for (int i = 0; i < FALLBACK.length; i++) {
            String f = FALLBACK[i];
            if (!f.equals(d1) && !f.equals(d2)) {
                want.append("nameserver ").append(f).append('\n');
            }
        }

        String cur = read();
        if (cur != null && cur.indexOf("nameserver " + d1) >= 0) {
            lastState = "已同步 " + d1;
            lastOk = true;
            return true;
        }

        boolean ok = write(want.toString());
        String after = read();
        if (!ok) ok = after != null && after.indexOf("nameserver " + d1) >= 0;
        if (ok) {
            lastState = "已更新为 " + d1;
            lastOk = true;
            return true;
        }

        // /system 平时是只读挂载，普通权限写不进去属正常；
        // 只要文件里还留着公共 DNS 兜底，换网络照样能解析，不算故障。
        for (int i = 0; i < FALLBACK.length; i++) {
            if (after != null && after.indexOf("nameserver " + FALLBACK[i]) >= 0) {
                lastState = "用公共 DNS " + FALLBACK[i];
                lastOk = true;
                return true;
            }
        }
        lastState = "写不进 /system/etc/resolv.conf，里面也没有公共 DNS";
        lastOk = false;
        Log.d(TAG, lastState + " old=" + (cur == null ? "null" : cur.trim().replace('\n', '|')));
        return false;
    }

    /** 给界面用的一句话：失败时告诉用户到底卡在哪 */
    public static String hint() {
        return lastOk ? lastState : "DNS 未同步（" + lastState + "）";
    }

    private static String iface() {
        String s = sh("ls /sys/class/net");
        if (s != null && s.contains("eth0")) return "eth0";
        if (s != null && s.contains("wlan0")) return "wlan0";
        return "eth0";
    }

    private static String prop(String key) {
        String s = sh("getprop " + key);
        return s == null ? "" : s.trim();
    }

    private static String read() {
        FileInputStream in = null;
        try {
            in = new FileInputStream(RESOLV);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignore) { }
        }
    }

    private static boolean write(String content) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(RESOLV, false);
            out.write(content.getBytes("UTF-8"));
            out.flush();
            return true;
        } catch (Throwable t) {
            Log.d(TAG, "直接写失败：" + t);
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignore) { }
        }
        // 再试一次 shell 重定向（有的 ROM 只放行 sh）
        sh("printf '" + content.replace("'", "") + "' > " + RESOLV);
        String now = read();
        return now != null && now.indexOf("nameserver ") >= 0;
    }

    private static String sh(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
            InputStream in = p.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[512];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            p.waitFor();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignore) { }
        }
    }
}
