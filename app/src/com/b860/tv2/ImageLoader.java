package com.b860.tv2;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 极简图片加载：内存缓存 + 线程池 + 按目标尺寸降采样 */
public final class ImageLoader {
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 4.4.2) AppleWebKit/537.36 Chrome/120.0 Safari/537.36";
    private static ImageLoader inst;
    private android.content.Context ctx;

    public static synchronized ImageLoader get(android.content.Context c) {
        if (inst == null) inst = new ImageLoader();
        if (inst.ctx == null && c != null) inst.ctx = c.getApplicationContext();
        return inst;
    }

    private final LruCache<String, Bitmap> cache;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HashMap<String, List<ImageView>> waiting = new HashMap<String, List<ImageView>>();

    private ImageLoader() {
        int max = (int) (Runtime.getRuntime().maxMemory() / 6);
        cache = new LruCache<String, Bitmap>(max) {
            @Override
            protected int sizeOf(String k, Bitmap v) {
                return v.getByteCount();
            }
        };
    }

    /** 同一张图在同一个 View 上的唯一键，调用方必须把同样的值设成 View 的 tag */
    public static String key(String url, int w, int h) {
        return url + "@" + w + "x" + h;
    }

    public void load(final String url, final ImageView view, final int w, final int h) {
        if (url == null || url.length() == 0) return;
        final String key = key(url, w, h);
        Bitmap hit = cache.get(key);
        if (hit != null) {
            view.setImageBitmap(hit);
            return;
        }
        view.setImageBitmap(null);
        List<ImageView> list = waiting.get(key);
        if (list == null) {
            list = new ArrayList<ImageView>();
            waiting.put(key, list);
        }
        list.add(view);
        if (list.size() > 1) return; // 已有相同请求在路上

        pool.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = fetch(url, w, h);
                if (bmp != null) cache.put(key, bmp);
                final List<ImageView> targets = waiting.remove(key);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (targets == null) return;
                        for (ImageView iv : targets) {
                            if (iv.getTag() != null && iv.getTag().equals(key)) iv.setImageBitmap(bmp);
                        }
                    }
                });
            }
        });
    }

    /** 各平台 CDN 认自己的 Referer，带错就给 403；这里给一组候选，逐个试 */
    static String[] referersFor(String url) {
        if (url.contains("hdslb.com") || url.contains("bilibili.com")) {
            return new String[]{"https://www.bilibili.com/"};
        }
        if (url.contains("ytimg") || url.contains("ggpht") || url.contains("youtube")) {
            return new String[]{"https://www.youtube.com/"};
        }
        if (url.contains("bwcgee.cn") || url.contains("yichengwlkj")) {
            return new String[]{"https://mh.yichengwlkj.com/", null};
        }
        if (url.contains("douyinpic") || url.contains("douyinstatic") || url.contains("iesdouyin")) {
            return new String[]{"https://www.douyin.com/"};
        }
        return new String[]{"https://www.douyin.com/", "https://mh.yichengwlkj.com/", "https://www.bilibili.com/", null};
    }

    private Bitmap fetch(String url, int w, int h) {
        for (String referer : referersFor(url)) {
            Bitmap bmp = fetchOnce(url, w, h, referer);
            if (bmp != null) return bmp;
        }
        android.util.Log.w("B860Dy", "cover fail all referers :: " + url);
        return null;
    }

    private Bitmap fetchOnce(String url, int w, int h, String referer) {
        HttpURLConnection c = null;
        try {
            c = Tls.open(ctx, url);
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", UA);
            if (referer != null) c.setRequestProperty("Referer", referer);
            c.setInstanceFollowRedirects(true);
            InputStream is = c.getInputStream();
            byte[] data = readAll(is);
            is.close();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            d.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, d);
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readAll(InputStream is) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}

