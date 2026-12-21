package com.b860.tv2;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** 纯文字阅读页（番茄小说 / 微信读书）：上下滚动，左右翻章 */
public class ReaderActivity extends Activity {

    private final Handler ui = new Handler();
    private LinearLayout root;
    private ScrollView scroller;
    private TextView head;
    private TextView body;
    private TextView tip;

    private String mode;
    private String book;
    private String item;
    private String prev;
    private String next;
    private boolean loading;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mode = getIntent().getStringExtra("mode");
        book = getIntent().getStringExtra("book");
        item = getIntent().getStringExtra("item");
        String title = getIntent().getStringExtra("title");

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B0B10);
        root.setPadding(dp(64), dp(28), dp(64), dp(16));

        head = new TextView(this);
        head.setTextColor(0xFF9CE4D2);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        head.setText(title == null ? "加载中…" : title);
        root.addView(head, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        scroller = new ScrollView(this);
        body = new TextView(this);
        body.setTextColor(0xFFE9E7F2);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        body.setLineSpacing(dp(10), 1.0f);
        body.setText("正在取正文…");
        scroller.addView(body, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = dp(12);
        root.addView(scroller, slp);

        tip = new TextView(this);
        tip.setTextColor(0xFF7C7890);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tip.setGravity(Gravity.RIGHT);
        tip.setText("← 上一章    → 下一章    返回键退出");
        root.addView(tip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        load(item);
    }

    private void load(final String itemId) {
        if (loading) return;
        loading = true;
        body.setText("正在取正文…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String path = "/api/v1/modes/" + mode + "/chapter?book=" + enc(book);
                    if (itemId != null && itemId.length() > 0) path += "&item=" + enc(itemId);
                    final JSONObject o = new JSONObject(Bridge.get(path));
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            render(o);
                            loading = false;
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            body.setText("取正文失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
                            loading = false;
                        }
                    });
                }
            }
        }, "chapter").start();
    }

    private void render(JSONObject o) {
        JSONObject err = o.optJSONObject("error");
        if (err != null) {
            body.setText("这一章打不开：" + err.optString("message", err.optString("code")));
            return;
        }
        item = o.optString("itemId", item);
        prev = o.optString("prevId", "");
        next = o.optString("nextId", "");
        String title = o.optString("title", "");
        int index = o.optInt("index", 0);
        int total = o.optInt("total", 0);
        head.setText(title + (total > 0 ? "   (" + index + "/" + total + ")" : ""));

        StringBuilder sb = new StringBuilder();
        JSONArray ps = o.optJSONArray("paragraphs");
        for (int i = 0; ps != null && i < ps.length(); i++) {
            String line = ps.optString(i, "");
            if (line.length() == 0) continue;
            sb.append(line).append("\n\n");
        }
        String notice = o.optString("notice", "");
        if (o.optBoolean("locked", false)) {
            sb.insert(0, (notice.length() > 0 ? notice : "该章为付费/锁定章节，正文不开放") + "\n\n");
        } else if (sb.length() == 0) {
            sb.append(notice.length() > 0 ? notice : "（本章没有可取到的正文）");
        }
        body.setText(sb.toString());
        body.setTag(item);
        scroller.scrollTo(0, 0);
        tip.setText("← 上一章    → 下一章    返回键退出" + (next.length() == 0 ? "（已到最后一章）" : ""));
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_MEDIA_NEXT) {
            if (next != null && next.length() > 0) load(next);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            if (prev != null && prev.length() > 0) load(prev);
            return true;
        }
        return super.onKeyDown(code, e);
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Throwable t) {
            return s;
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
