package com.b860.tv2;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 播放页：MediaPlayer + 本地代理（负责 https / Referer / Range）。
 * 遥控器：左右 快退/快进 10 秒，上下 快退/快进 60 秒，确定 暂停/继续，返回 退出。
 * 底部常驻一条自绘进度条（4.4 的 SeekBar 在电视上几乎看不见，干脆自己画）。
 */
public class PlayerActivity extends Activity implements SurfaceHolder.Callback,
        MediaPlayer.OnPreparedListener, MediaPlayer.OnErrorListener, MediaPlayer.OnCompletionListener {

    private static final int STEP_SMALL = 10 * 1000;
    private static final int STEP_LARGE = 60 * 1000;
    private static final long OSD_HIDE_MS = 4000;

    private FrameLayout root;
    private SurfaceView surface;
    private TextView hint;
    private LinearLayout osd;
    private TextView time;
    private TextView tip;
    private Bar bar;
    private MediaPlayer player;
    private String url;
    private String title;
    private boolean prepared;
    private boolean live;
    /** 暂停时给"继续播放"提示用，不弹大字 */
    private Runnable hideOsd;
    private Runnable tick;
    private int pendingSeekMs = -1;
    private long pendingSeekAt;
    private int lastPosMs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        url = getIntent().getStringExtra("url");
        title = getIntent().getStringExtra("title");
        live = getIntent().getBooleanExtra("live", false);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        surface.getHolder().addCallback(this);

        hint = new TextView(this);
        hint.setTextColor(0xFFFF8888);
        hint.setTextSize(18);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(48), 0, dp(48), 0);
        hint.setText("准备中…");
        root.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        buildOsd();
        setContentView(root);

        // 标题浮层，5 秒后淡出
        if (title != null && title.length() > 0) {
            final TextView t = new TextView(this);
            t.setText(title);
            t.setTextColor(Color.WHITE);
            t.setTextSize(22);
            t.setBackgroundColor(0x99000000);
            t.setPadding(dp(32), dp(12), dp(32), dp(12));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = dp(40);
            lp.topMargin = dp(24);
            root.addView(t, lp);
            new Handler().postDelayed(new Runnable() {
                @Override
                public void run() {
                    t.animate().alpha(0f).setDuration(600).start();
                }
            }, 5000);
        }

        Tls.factory(this); // 预热内置根证书，代理连 https 时才会用到
    }

    private void buildOsd() {
        osd = new LinearLayout(this);
        osd.setOrientation(LinearLayout.VERTICAL);
        osd.setPadding(dp(40), dp(10), dp(40), dp(18));
        osd.setBackgroundColor(0x88000000);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        time = new TextView(this);
        time.setTextColor(Color.WHITE);
        time.setTextSize(16);
        time.setText("00:00 / 00:00");
        row.addView(time, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        tip = new TextView(this);
        tip.setTextColor(0xFFFFD54F);
        tip.setTextSize(16);
        tip.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(16);
        row.addView(tip, tlp);

        osd.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        bar = new Bar(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(18));
        blp.topMargin = dp(6);
        osd.addView(bar, blp);

        if (live) bar.setVisibility(View.GONE);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        root.addView(osd, lp);
        osd.setVisibility(View.INVISIBLE);
    }

    /** 底部进度条：4.4 的 SeekBar 主题太暗，自己画一条更清楚 */
    private class Bar extends View {
        float frac = 0f;

        Bar(Context c) {
            super(c);
        }

        void setFrac(float f) {
            if (Float.isNaN(f)) f = 0f;
            frac = Math.max(0f, Math.min(1f, f));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            if (w <= 0) return;
            float cy = h / 2f;
            float th = dp(4);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0x66FFFFFF);
            cv.drawRect(0, cy - th / 2, w, cy + th / 2, p);
            if (frac > 0) {
                p.setColor(0xFF4FC3F7);
                cv.drawRect(0, cy - th / 2, w * frac, cy + th / 2, p);
                p.setColor(Color.WHITE);
                cv.drawCircle(w * frac, cy, dp(6), p);
            }
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        startPlayback(holder);
    }

    private void startPlayback(SurfaceHolder holder) {
        if (prepared || player != null) return;
        prepared = true;
        try {
            Map<String, String> headers = parseHeaders(getIntent().getStringExtra("headers"));
            String local = LocalProxy.get(this).register(url, headers);
            player = new MediaPlayer();
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDisplay(holder);
            player.setDataSource(local);
            player.setOnPreparedListener(this);
            player.setOnErrorListener(this);
            player.setOnCompletionListener(this);
            player.prepareAsync();
            hint.setText("缓冲中…");
        } catch (Throwable t) {
            showError("播放器初始化失败：" + t);
        }
    }

    private Map<String, String> parseHeaders(String json) {
        Map<String, String> map = new HashMap<String, String>();
        if (json == null || json.length() < 3) return map;
        try {
            JSONObject o = new JSONObject(json);
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                map.put(k, o.optString(k));
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        hint.setVisibility(View.GONE);
        mp.start();
        lastPosMs = 0;
        startTick();
        showOsd(0);
    }

    private void startTick() {
        stopTick();
        tick = new Runnable() {
            @Override
            public void run() {
                syncProgress();
                MainHandler.postDelayed(this, 500);
            }
        };
        MainHandler.post(tick);
    }

    private void stopTick() {
        if (tick != null) {
            MainHandler.removeCallbacks(tick);
            tick = null;
        }
    }

    private final Handler MainHandler = new Handler();

    private void syncProgress() {
        if (player == null) return;
        int dur = 0, pos = 0;
        boolean playing = false;
        try {
            dur = player.getDuration();
            pos = player.getCurrentPosition();
            playing = player.isPlaying();
        } catch (Throwable ignored) {
        }
        if (dur <= 0 || live) {
            // 直播 / 时长为 0：进度条没意义，只显示"直播"
            if (live) time.setText("直播");
            return;
        }
        if (pos > 0) lastPosMs = pos;
        time.setText(fmt(pos) + " / " + fmt(dur));
        bar.setFrac(pos / (float) dur);
        if (!playing && osd.getVisibility() != View.VISIBLE) {
            // 缓冲中，
        }
    }

    private static String fmt(int ms) {
        int s = Math.max(0, ms / 1000);
        int h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) return h + ":" + two(m) + ":" + two(sec);
        return two(m) + ":" + two(sec);
    }

    private static String two(int v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    private void showOsd(long autoHideMs) {
        if (autoHideMs == 0) autoHideMs = OSD_HIDE_MS;
        osd.setVisibility(View.VISIBLE);
        osd.animate().alpha(1f).setDuration(120).start();
        syncProgress();
        if (hideOsd != null) MainHandler.removeCallbacks(hideOsd);
        hideOsd = new Runnable() {
            @Override
            public void run() {
                osd.animate().alpha(0f).setDuration(300).start();
                MainHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (osd.getAlpha() < 0.2f) osd.setVisibility(View.INVISIBLE);
                    }
                }, 320);
            }
        };
        MainHandler.postDelayed(hideOsd, autoHideMs);
    }

    /** 遥控器快进/快退：HLS 的 seek 是一次次重新拉分片，别刷太快，攒 250ms 再跳一次 */
    private void seekBy(int deltaMs) {
        if (player == null || live) return;
        int dur;
        try {
            dur = player.getDuration();
        } catch (Throwable t) {
            return;
        }
        if (dur <= 0) return;
        int base = pendingSeekMs >= 0 ? pendingSeekMs : lastPosMs;
        int target = Math.max(0, Math.min(dur - 1500, base + deltaMs));
        pendingSeekMs = target;
        pendingSeekAt = System.currentTimeMillis();
        syncPendingSeek();
        tip.setText((deltaMs > 0 ? "快进 " : "快退 ") + Math.abs(deltaMs) / 1000 + " 秒 → " + fmt(target));
        time.setText(fmt(target) + " / " + fmt(dur));
        bar.setFrac(target / (float) dur);
        showOsd(0);
    }

    private final Runnable applySeek = new Runnable() {
        @Override
        public void run() {
            if (pendingSeekMs < 0 || player == null) return;
            if (System.currentTimeMillis() - pendingSeekAt < 250) {
                MainHandler.postDelayed(this, 250);
                return;
            }
            int target = pendingSeekMs;
            pendingSeekMs = -1;
            try {
                player.seekTo(target);
                lastPosMs = target;
            } catch (Throwable t) {
                tip.setText("这条影片不支持跳转");
            }
        }
    };

    private void syncPendingSeek() {
        MainHandler.removeCallbacks(applySeek);
        MainHandler.postDelayed(applySeek, 260);
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        showError("播放出错 what=" + what + " extra=" + extra + "\n地址：" + shorten(url));
        return true;
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        finish();
    }

    private void showError(String msg) {
        hint.setVisibility(View.VISIBLE);
        hint.setText(msg);
    }

    private static String shorten(String s) {
        if (s == null) return "";
        if (s.length() <= 120) return s;
        return s.substring(0, 120) + "…";
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int f, int w, int h) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        release();
    }

    private void release() {
        stopTick();
        if (player != null) {
            try {
                player.stop();
            } catch (Throwable ignored) {
            }
            try {
                player.release();
            } catch (Throwable ignored) {
            }
            player = null;
        }
        prepared = false;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                seekBy(-STEP_SMALL);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                seekBy(STEP_SMALL);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                seekBy(STEP_LARGE);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                seekBy(-STEP_LARGE);
                return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                seekBy(-STEP_SMALL);
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                seekBy(STEP_SMALL);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                togglePlay();
                return true;
            default:
                showOsd(0);
                return super.onKeyDown(code, e);
        }
    }

    private void togglePlay() {
        if (player == null) return;
        try {
            if (player.isPlaying()) {
                player.pause();
                tip.setText("已暂停（按确定继续）");
                showOsd(60000);
            } else {
                player.start();
                tip.setText("播放中");
                showOsd(0);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        stopTick();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (player != null) startTick();
    }

    @Override
    protected void onDestroy() {
        release();
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
