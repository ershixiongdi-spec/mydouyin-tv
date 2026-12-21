package com.b860.tv2;

import android.app.Activity;
import android.graphics.Color;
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
import android.widget.TextView;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** 最小播放页：MediaPlayer + 本地代理（负责 https / Referer / Range），失败给红字原因 */
public class PlayerActivity extends Activity implements SurfaceHolder.Callback,
        MediaPlayer.OnPreparedListener, MediaPlayer.OnErrorListener, MediaPlayer.OnCompletionListener {

    private FrameLayout root;
    private SurfaceView surface;
    private TextView hint;
    private MediaPlayer player;
    private String url;
    private String title;
    private boolean prepared;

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
        String headersJson = getIntent().getStringExtra("headers");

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
        hint.setPadding(48, 0, 48, 0);
        hint.setText("准备中…");
        root.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));

        setContentView(root);

        // 标题浮层，5 秒后淡出
        if (title != null && title.length() > 0) {
            final TextView t = new TextView(this);
            t.setText(title);
            t.setTextColor(Color.WHITE);
            t.setTextSize(22);
            t.setBackgroundColor(0x99000000);
            t.setPadding(32, 18, 32, 18);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = 40;
            lp.topMargin = 32;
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
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (player != null) {
                try {
                    if (player.isPlaying()) {
                        player.pause();
                        showError("已暂停，按确定继续");
                    } else {
                        player.start();
                        hint.setVisibility(View.GONE);
                    }
                } catch (Throwable ignored) {
                }
            }
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    protected void onDestroy() {
        release();
        super.onDestroy();
    }
}
