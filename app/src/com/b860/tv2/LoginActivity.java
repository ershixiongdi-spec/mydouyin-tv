package com.b860.tv2;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.util.Base64;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 扫码登录页：核心把二维码画成 PNG（data URI）下发，这里只负责显示 + 轮询。
 * 手机 App 扫码 → 手机确认 → 核心落 cookie → 通知上一页重载。
 */
public class LoginActivity extends Activity {

    private static final long POLL_MS = 2000;
    private static final long REFRESH_MS = 150 * 1000;

    private String mode;
    private String label;
    private String sessionId;
    private long startedAt;
    private boolean busy;
    private boolean done;

    private FrameLayout plate;
    private ImageView qr;
    private TextView title;
    private TextView msg;
    private TextView foot;

    private final Handler ui = new Handler();
    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            poll();
        }
    };
    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            startQR();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);

        mode = getIntent().getStringExtra("mode");
        if (mode == null || mode.length() == 0) mode = "bili";
        label = getIntent().getStringExtra("label");

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.parseColor("#121212"));
        box.setPadding(dp(60), dp(30), dp(60), dp(30));

        title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setTextSize(26);
        title.setGravity(Gravity.CENTER);
        title.setText(platformName() + " 扫码登录");
        box.addView(title, wrap());

        // 二维码白底板：黑码投在白底上，电视对比度才够
        plate = new FrameLayout(this);
        plate.setBackgroundColor(Color.WHITE);
        int pad = dp(16);
        plate.setPadding(pad, pad, pad, pad);
        qr = new ImageView(this);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int side = dp(340);
        FrameLayout.LayoutParams qlp = new FrameLayout.LayoutParams(side, side);
        plate.addView(qr, qlp);
        LinearLayout.LayoutParams plp = wrap();
        plp.topMargin = dp(20);
        box.addView(plate, plp);

        msg = new TextView(this);
        msg.setTextColor(0xFFFFD54F);
        msg.setTextSize(20);
        msg.setGravity(Gravity.CENTER);
        msg.setText("正在获取二维码…");
        LinearLayout.LayoutParams mlp = wrap();
        mlp.topMargin = dp(22);
        box.addView(msg, mlp);

        foot = new TextView(this);
        foot.setTextColor(0xFFAAAAAA);
        foot.setTextSize(16);
        foot.setGravity(Gravity.CENTER);
        foot.setText("手机打开" + platformName() + " → 扫一扫 → 确认登录\n遥控器：确定=换一张二维码，返回=退出");
        LinearLayout.LayoutParams flp = wrap();
        flp.topMargin = dp(12);
        box.addView(foot, flp);

        setContentView(box);
        startQR();
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private String platformName() {
        if (label != null && label.length() > 0) return label;
        return "bili".equals(mode) ? "哔哩哔哩" : mode;
    }

    private String authPath(String tail) {
        return "/api/v1/auth/" + mode + tail;
    }

    private void startQR() {
        if (done) return;
        busy = true;
        msg.setText("正在获取二维码…");
        msg.setTextColor(0xFFFFD54F);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject o = new JSONObject(Bridge.post(authPath("/qr/start"), "{}"));
                    final JSONObject err = o.optJSONObject("error");
                    if (err != null) {
                        final String m = err.optString("message", err.optString("code", "取二维码失败"));
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                busy = false;
                                fail(m);
                            }
                        });
                        return;
                    }
                    final String sid = o.optString("sessionId", "");
                    final String dataUri = o.optString("qrUrl", "");
                    final String hint = o.optString("hint", "");
                    int life = o.optInt("expiresInSec", 180);
                    final Bitmap bmp = decodeDataUri(dataUri);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            sessionId = sid;
                            startedAt = System.currentTimeMillis();
                            if (bmp != null) qr.setImageBitmap(bmp);
                            else fail("核心没有给出二维码图片");
                            msg.setText(hint.length() > 0 ? hint : "等手机扫码…");
                            msg.setTextColor(0xFFFFD54F);
                            schedule();
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            fail("连不上核心：" + brief(t));
                        }
                    });
                }
            }
        }).start();
    }

    private void schedule() {
        ui.removeCallbacks(pollTask);
        ui.removeCallbacks(refreshTask);
        ui.postDelayed(pollTask, POLL_MS);
        ui.postDelayed(refreshTask, Math.max(30 * 1000, REFRESH_MS));
    }

    private void poll() {
        if (done) return;
        final String sid = sessionId;
        if (sid == null || sid.length() == 0) return;
        if (busy) {
            ui.postDelayed(pollTask, POLL_MS);
            return;
        }
        busy = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                String status = "", message = "", account = "", qrUrl = "";
                try {
                    JSONObject o = new JSONObject(Bridge.get(authPath("/qr/poll") + "?sessionId=" + sid));
                    JSONObject err = o.optJSONObject("error");
                    if (err != null) {
                        status = "failed";
                        message = err.optString("message", "查询失败");
                    } else {
                        status = o.optString("status", "");
                        message = o.optString("message", "");
                        account = o.optString("account", "");
                        qrUrl = o.optString("qrUrl", "");
                    }
                } catch (Throwable t) {
                    message = "查询失败：" + brief(t);
                    status = "retry";
                }
                final String st = status, ms = message, acc = account, newQr = qrUrl;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        handlePoll(st, ms, acc, newQr);
                    }
                });
            }
        }).start();
    }

    private void handlePoll(String status, String message, String account, String newQr) {
        if (done) return;
        if ("confirmed".equals(status)) {
            done = true;
            ui.removeCallbacks(pollTask);
            ui.removeCallbacks(refreshTask);
            msg.setTextColor(0xFF7CDE7C);
            msg.setText("登录成功" + (account.length() > 0 ? "：" + account : "") + "，正在返回…");
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    setResult(RESULT_OK, new Intent().putExtra("mode", mode));
                    finish();
                }
            }, 900);
            return;
        }
        if ("scanned".equals(status)) {
            msg.setTextColor(0xFF4FC3F7);
            msg.setText(message.length() > 0 ? message : "已扫码，请在手机上确认");
        } else if ("expired".equals(status) || "failed".equals(status)) {
            msg.setTextColor(0xFFFF8888);
            msg.setText(message.length() > 0 ? message : "二维码失效，按确定换一张");
            ui.removeCallbacks(pollTask);
            ui.removeCallbacks(refreshTask);
            return;
        } else if ("waiting".equals(status)) {
            msg.setTextColor(0xFFFFD54F);
            long left = (REFRESH_MS - (System.currentTimeMillis() - startedAt)) / 1000;
            msg.setText((message.length() > 0 ? message : "等手机扫码…")
                    + (left > 0 ? "（" + left + " 秒后自动刷新）" : ""));
            // 核心给了新的二维码（比如过期后自己换了），直接换上
            if (newQr != null && newQr.startsWith("data:image/png")) {
                Bitmap bmp = decodeDataUri(newQr);
                if (bmp != null) {
                    qr.setImageBitmap(bmp);
                    startedAt = System.currentTimeMillis();
                }
            }
        }
        ui.postDelayed(pollTask, POLL_MS);
    }

    private void fail(String m) {
        // 没码就把白板收起来，别留一块空白让人以为在等扫
        plate.setVisibility(View.GONE);
        msg.setTextColor(0xFFFF8888);
        msg.setText(m);
        foot.setText("遥控器：确定=重试，返回=退出");
    }

    private static Bitmap decodeDataUri(String uri) {
        if (uri == null) return null;
        int comma = uri.indexOf(',');
        if (uri.startsWith("data:image") && comma > 0) {
            try {
                byte[] raw = Base64.decode(uri.substring(comma + 1), Base64.DEFAULT);
                return BitmapFactory.decodeByteArray(raw, 0, raw.length);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static String brief(Throwable t) {
        String s = t.getMessage();
        if (s == null) s = t.getClass().getSimpleName();
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            if (!busy) startQR();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    protected void onDestroy() {
        done = true;
        ui.removeCallbacks(pollTask);
        ui.removeCallbacks(refreshTask);
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
