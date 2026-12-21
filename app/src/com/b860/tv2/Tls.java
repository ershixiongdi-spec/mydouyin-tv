package com.b860.tv2;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/**
 * Android 4.4 的系统根证书库太旧，抖音 CDN 的证书链校验不过。
 * 这里用内置的 cacert.pem（Mozilla 全量根证书）自建 TrustManager，
 * 并在 4.4 的 Conscrypt 上显式开启 TLS 1.2。
 */
public final class Tls {
    private static SSLSocketFactory factory;
    private static boolean tried;

    public static synchronized SSLSocketFactory factory(Context ctx) {
        if (tried) return factory;
        tried = true;
        try {
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            List<byte[]> pems = readPem(ctx.getAssets().open("cacert.pem"));
            int i = 0;
            for (byte[] der : pems) {
                X509Certificate cert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der));
                ks.setCertificateEntry("ca" + (i++), cert);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance("X509");
            tmf.init(ks);
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, tmf.getTrustManagers(), null);
            final SSLSocketFactory inner = sc.getSocketFactory();
            factory = new SSLSocketFactory() {
                @Override
                public String[] getDefaultCipherSuites() {
                    return inner.getDefaultCipherSuites();
                }

                @Override
                public String[] getSupportedCipherSuites() {
                    return inner.getSupportedCipherSuites();
                }

                @Override
                public java.net.Socket createSocket(java.net.Socket s, String host, int port, boolean autoClose)
                        throws java.io.IOException {
                    return enable(inner.createSocket(s, host, port, autoClose));
                }

                @Override
                public java.net.Socket createSocket(String host, int port) throws java.io.IOException {
                    return enable(inner.createSocket(host, port));
                }

                @Override
                public java.net.Socket createSocket(String host, int port, java.net.InetAddress localHost, int localPort)
                        throws java.io.IOException {
                    return enable(inner.createSocket(host, port, localHost, localPort));
                }

                @Override
                public java.net.Socket createSocket(java.net.InetAddress host, int port) throws java.io.IOException {
                    return enable(inner.createSocket(host, port));
                }

                @Override
                public java.net.Socket createSocket(java.net.InetAddress address, int port,
                                                    java.net.InetAddress localAddress, int localPort)
                        throws java.io.IOException {
                    return enable(inner.createSocket(address, port, localAddress, localPort));
                }
            };
        } catch (Throwable t) {
            factory = null;
        }
        return factory;
    }

    /** 在 4.4 上把 TLS 1.2 打开（默认只开 1.0/1.1） */
    private static java.net.Socket enable(java.net.Socket s) {
        if (s instanceof SSLSocket) {
            SSLSocket ssl = (SSLSocket) s;
            try {
                List<String> want = new ArrayList<String>();
                List<String> supported = new ArrayList<String>();
                for (String p : ssl.getSupportedProtocols()) supported.add(p);
                for (String p : new String[]{"TLSv1.2", "TLSv1.1", "TLSv1"}) {
                    if (supported.contains(p)) want.add(p);
                }
                if (!want.isEmpty()) {
                    ssl.setEnabledProtocols(want.toArray(new String[0]));
                }
            } catch (Throwable ignored) {
            }
        }
        return s;
    }

    public static HttpURLConnection open(Context ctx, String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (c instanceof HttpsURLConnection) {
            SSLSocketFactory f = factory(ctx);
            if (f != null) ((HttpsURLConnection) c).setSSLSocketFactory(f);
        }
        return c;
    }

    public static HttpURLConnection open(Context ctx, String url, Map<String, String> headers) throws Exception {
        HttpURLConnection c = open(ctx, url);
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        return c;
    }

    /** 把 PEM 文本拆成一个个 DER 证书 */
    private static List<byte[]> readPem(InputStream is) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        is.close();
        String text = new String(bos.toByteArray(), "UTF-8");
        List<byte[]> out = new ArrayList<byte[]>();
        String begin = "-----BEGIN CERTIFICATE-----";
        String end = "-----END CERTIFICATE-----";
        int from = 0;
        while (true) {
            int b = text.indexOf(begin, from);
            if (b < 0) break;
            int e = text.indexOf(end, b);
            if (e < 0) break;
            String body = text.substring(b + begin.length(), e).replaceAll("\\s", "");
            out.add(Base64.decode(body, Base64.DEFAULT));
            from = e + end.length();
        }
        return out;
    }
}

