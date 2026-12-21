package com.b860.tv2;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

/** 照 MyDouyin TV 的信息架构：平台 ▾ / 平台内栏目 / 卡片网格 / 选集 / 播放 */
public class MainActivity extends Activity {

    private static final int BG = 0xFF0D0D13;
    private static final int PANEL = 0xFF1B1B26;
    private static final int TEXT = 0xFFF7F5FA;
    private static final int MUTED = 0xFFBDB9CB;

    private final Handler ui = new Handler();

    private LinearLayout root;
    private HorizontalScrollView tabScroll;
    private LinearLayout tabRow;
    private Button modeBtn;
    private GridView grid;
    private TextView status;

    private final ArrayList<ModeItem> modes = new ArrayList<ModeItem>();
    private final ArrayList<Channel> channels = new ArrayList<Channel>();
    private final ArrayList<Card> cards = new ArrayList<Card>();
    private CardAdapter adapter;

    private int modeIdx = -1;
    private int chIdx = -1;
    private String cursor = "";
    private boolean loading;
    private boolean hasMore;

    static final class ModeItem {
        String id, label, accent;
    }

    static final class Channel {
        String id, title, kind, filter;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Bridge.ensure(getApplicationContext());
                    loadModes();
                } catch (final Throwable t) {
                    toast("核心启动失败：" + t.getMessage());
                }
            }
        }, "boot").start();
    }

    // ---------- UI ----------

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(24), dp(14), dp(24), dp(6));

        modeBtn = new Button(this);
        modeBtn.setText("加载中…");
        modeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        modeBtn.setTextColor(TEXT);
        modeBtn.setBackgroundDrawable(actionBackground(0xFFFF769A));
        modeBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        modeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showModeMenu();
            }
        });
        head.addView(modeBtn);

        tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(16);
        head.addView(tabScroll, tp);
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(14));
        grid.setVerticalSpacing(dp(16));
        grid.setPadding(dp(24), dp(6), dp(24), dp(6));
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        adapter = new CardAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                openCard(cards.get(position));
            }
        });
        grid.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= cards.size() - 6 && hasMore && !loading) loadFeed(false);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        root.addView(grid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        status = new TextView(this);
        status.setTextColor(MUTED);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        status.setPadding(dp(24), dp(6), dp(24), dp(12));
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    private void renderTabs() {
        tabRow.removeAllViews();
        for (int i = 0; i < channels.size(); i++) {
            final int index = i;
            Channel ch = channels.get(i);
            TextView tv = new TextView(this);
            tv.setText(ch.title);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            tv.setPadding(dp(14), dp(8), dp(14), dp(8));
            tv.setTextColor(i == chIdx ? 0xFF0D0D13 : TEXT);
            tv.setBackgroundDrawable(i == chIdx ? tabBackground(TEXT) : tabBackground(0x00000000));
            tv.setFocusable(true);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectChannel(index);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            tabRow.addView(tv, lp);
        }
    }

    private void selectChannel(int index) {
        if (index == chIdx) return;
        chIdx = index;
        renderTabs();
        cards.clear();
        adapter.notifyDataSetChanged();
        cursor = "";
        hasMore = true;
        loadFeed(true);
    }

    private android.graphics.drawable.Drawable tabBackground(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(18));
        return d;
    }

    private android.graphics.drawable.Drawable actionBackground(final int accent) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(accent);
        focused.setCornerRadius(dp(20));
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(PANEL);
        normal.setCornerRadius(dp(20));
        normal.setStroke(dp(2), accent);
        s.addState(new int[]{android.R.attr.state_focused}, focused);
        s.addState(new int[]{android.R.attr.state_pressed}, focused);
        s.addState(new int[]{}, normal);
        return s;
    }

    // ---------- 数据 ----------

    private void loadModes() throws Exception {
        String json = Bridge.get("/api/v1/modes");
        JSONObject o = new JSONObject(json);
        JSONArray arr = o.optJSONArray("modes");
        modes.clear();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject m = arr.getJSONObject(i);
            ModeItem item = new ModeItem();
            item.id = m.optString("id");
            item.label = m.optString("label", item.id);
            item.accent = m.optString("accentColor", "#FF769A").replace("#", "");
            modes.add(item);
        }
        if (modes.isEmpty()) throw new Exception("没有可用平台");
        ui.post(new Runnable() {
            @Override
            public void run() {
                int start = 0;
                for (int i = 0; i < modes.size(); i++) {
                    if ("douyin".equals(modes.get(i).id)) start = i;
                }
                switchMode(start);
            }
        });
    }

    private void switchMode(int index) {
        if (index < 0 || index >= modes.size()) return;
        modeIdx = index;
        final ModeItem m = modes.get(index);
        modeBtn.setText(m.label + "  ▾");
        try {
            modeBtn.setBackgroundDrawable(actionBackground(Color.parseColor("#" + m.accent)));
            modeBtn.setTextColor(TEXT);
        } catch (Throwable ignored) {
        }
        modeBtn.requestFocus();
        channels.clear();
        chIdx = -1;
        cards.clear();
        adapter.notifyDataSetChanged();
        status.setText("加载 " + m.label + " …");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = Bridge.get("/api/v1/modes/" + m.id + "/channels");
                    JSONArray arr = new JSONObject(json).optJSONArray("channels");
                    channels.clear();
                    for (int i = 0; arr != null && i < arr.length(); i++) {
                        JSONObject c = arr.getJSONObject(i);
                        Channel ch = new Channel();
                        ch.id = c.optString("id");
                        ch.title = c.optString("title", ch.id);
                        ch.kind = c.optString("kind");
                        channels.add(ch);
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            chIdx = channels.isEmpty() ? -1 : 0;
                            renderTabs();
                            cursor = "";
                            hasMore = true;
                            loadFeed(true);
                        }
                    });
                } catch (final Throwable t) {
                    toast("加载栏目失败：" + t.getMessage());
                }
            }
        }, "channels").start();
    }

    private void showModeMenu() {
        final String[] names = new String[modes.size()];
        for (int i = 0; i < modes.size(); i++) names[i] = modes.get(i).label;
        new AlertDialog.Builder(this)
                .setTitle("选择平台")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        switchMode(which);
                        d.dismiss();
                    }
                })
                .show();
    }

    private void loadFeed(final boolean reset) {
        if (loading || modeIdx < 0) return;
        if (chIdx < 0) {
            status.setText("该平台没有栏目");
            return;
        }
        loading = true;
        final Channel ch = channels.get(chIdx);
        final String chId = ch.id;
        final String cur = reset ? "" : cursor;
        if (reset) {
            cards.clear();
            adapter.notifyDataSetChanged();
        }
        status.setText("加载中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String path = "/api/v1/modes/" + modes.get(modeIdx).id + "/feed?channel=" + enc(chId);
                    if (cur != null && cur.length() > 0) path += "&cursor=" + enc(cur);
                    JSONObject o = new JSONObject(Bridge.get(path));
                    JSONObject err = o.optJSONObject("error");
                    if (err != null) {
                        final String msg = err.optString("message", err.optString("code", "未知错误"));
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                loading = false;
                                cards.clear();
                                adapter.notifyDataSetChanged();
                                status.setText("该栏目需要额外条件：" + msg);
                            }
                        });
                        return;
                    }
                    final ArrayList<Card> got = new ArrayList<Card>();
                    JSONArray items = o.optJSONArray("items");
                    for (int i = 0; items != null && i < items.length(); i++) {
                        Card c = Card.from(items.getJSONObject(i), modes.get(modeIdx).id);
                        if (c != null && c.id.length() > 0) got.add(c);
                    }
                    JSONArray shelves = o.optJSONArray("shelves");
                    for (int s = 0; shelves != null && s < shelves.length(); s++) {
                        JSONArray si = shelves.getJSONObject(s).optJSONArray("items");
                        for (int i = 0; si != null && i < si.length(); i++) {
                            Card c = Card.from(si.getJSONObject(i), modes.get(modeIdx).id);
                            if (c != null && c.id.length() > 0) got.add(c);
                        }
                    }
                    final String next = o.optString("nextCursor", "");
                    final boolean more = o.optBoolean("hasMore", false);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            cards.addAll(got);
                            adapter.notifyDataSetChanged();
                            cursor = next;
                            hasMore = more;
                            loading = false;
                            status.setText(cards.isEmpty() ? "这个栏目暂时没有内容"
                                    : "共 " + cards.size() + " 项" + (hasMore ? "，继续下拉加载更多" : ""));
                            if (!cards.isEmpty() && grid.getSelectedItemPosition() < 0) {
                                grid.requestFocus();
                                grid.setSelection(0);
                            }
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            status.setText("加载失败：" + brief(t));
                        }
                    });
                }
            }
        }, "feed").start();
    }

    private void openCard(final Card card) {
        status.setText("打开 " + card.title + " …");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = Bridge.get("/api/v1/modes/" + card.mode + "/detail?id=" + enc(card.id));
                    final JSONObject o = new JSONObject(json);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            showDetail(card, o);
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("打开失败：" + brief(t));
                        }
                    });
                }
            }
        }, "detail").start();
    }

    /** 有分集就弹选集，没有就直接播 */
    private void showDetail(final Card card, JSONObject detail) {
        final ArrayList<String> routeIds = new ArrayList<String>();
        final ArrayList<String> routeNames = new ArrayList<String>();
        final ArrayList<Integer> epIndex = new ArrayList<Integer>();
        final ArrayList<String> epIds = new ArrayList<String>();
        final ArrayList<String> epLabels = new ArrayList<String>();
        JSONArray routes = detail.optJSONArray("routes");
        for (int r = 0; routes != null && r < routes.length(); r++) {
            JSONObject route = routes.optJSONObject(r);
            if (route == null) continue;
            String rid = route.optString("id", "");
            JSONArray eps = route.optJSONArray("episodes");
            if (eps == null || eps.length() == 0) continue;
            for (int i = 0; i < eps.length(); i++) {
                JSONObject ep = eps.optJSONObject(i);
                if (ep == null) continue;
                routeIds.add(rid);
                routeNames.add(route.optString("name", ""));
                epIndex.add(ep.optInt("index", i + 1));
                epIds.add(ep.optString("id", ""));
                String t = ep.optString("title", "");
                epLabels.add((i + 1) + ". " + (t.length() > 0 ? t : ("第 " + (i + 1) + " 集")));
            }
        }

        String desc = detail.optString("description", "");
        if (epLabels.size() == 1) {
            // 单个视频/单集：直接播，不弹选集
            openItem(card, routeIds.get(0), epIndex.get(0), epIds.get(0));
            return;
        }
        if (epLabels.isEmpty()) {
            // 没有分集：直接把描述显示出来，同时可以播放（文字模式直接进阅读页）
            String msg = desc.length() > 0 ? desc : (card.subtitle.length() > 0 ? card.subtitle : card.title);
            new AlertDialog.Builder(this)
                    .setTitle(card.title)
                    .setMessage(msg)
                    .setPositiveButton(isTextMode() ? "开始阅读" : "播放", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            openItem(card, "", -1, "");
                        }
                    })
                    .setNegativeButton("返回", null)
                    .show();
            return;
        }

        final String[] labels = epLabels.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle(card.title)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        openItem(card, routeIds.get(which), epIndex.get(which), epIds.get(which));
                        d.dismiss();
                    }
                })
                .show();
    }

    /** 文字类平台走阅读页，其余走播放器 */
    private boolean isTextMode() {
        String id = modes.get(modeIdx).id;
        return "fanqie".equals(id) || "weread".equals(id);
    }

    private void openItem(Card card, String routeId, int episodeIndex, String episodeId) {
        if (isTextMode()) {
            Intent it = new Intent(this, ReaderActivity.class);
            it.putExtra("mode", card.mode);
            it.putExtra("book", card.id);
            it.putExtra("item", episodeId == null ? "" : episodeId);
            it.putExtra("title", card.title);
            startActivity(it);
            return;
        }
        play(card.id, routeId, episodeIndex);
    }

    private void play(final String id, final String routeId, final int episodeIndex) {
        status.setText("获取播放地址…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject body = new JSONObject();
                    body.put("source", modes.get(modeIdx).id);
                    body.put("id", id);
                    body.put("maxHeight", 720); // 4.4 的 MediaPlayer 解不了 HEVC，1080P 会卡在缓冲；720P 稳拿 H.264
                    if (routeId != null && routeId.length() > 0) body.put("routeId", routeId);
                    if (episodeIndex > 0) body.put("episodeIndex", episodeIndex);
                    String json = Bridge.post("/api/v1/play", body.toString());
                    final JSONObject o = new JSONObject(json);
                    final String url = o.optString("streamUrl", "");
                    if (url.length() == 0) throw new Exception(o.optString("message", "没有播放地址"));
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("");
                            Intent it = new Intent(MainActivity.this, PlayerActivity.class);
                            it.putExtra("url", url);
                            it.putExtra("audioUrl", o.optString("audioUrl", ""));
                            it.putExtra("title", o.optString("title", ""));
                            it.putExtra("headers", o.optString("headers", "{}"));
                            it.putExtra("live", o.optBoolean("isLive", false));
                            it.putExtra("aspect", o.optDouble("aspectRatio", 0));
                            startActivity(it);
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("播放失败：" + brief(t));
                        }
                    });
                }
            }
        }, "play").start();
    }

    private static String brief(Throwable t) {
        String m = t.getMessage();
        if (m == null) m = t.toString();
        try {
            int i = m.indexOf("{\"error\"");
            if (i >= 0) {
                JSONObject e = new JSONObject(m.substring(i)).optJSONObject("error");
                if (e != null) return e.optString("message", m);
            }
            if (m.startsWith("{")) {
                JSONObject e = new JSONObject(m).optJSONObject("error");
                if (e != null) return e.optString("message", m);
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    private static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Throwable t) {
            return s;
        }
    }

    private void toast(String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                status.setText(msg);
            }
        });
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK) {
            if (grid.hasFocus() && modeBtn != null) {
                modeBtn.requestFocus();
                return true;
            }
        }
        return super.onKeyDown(code, e);
    }

    // ---------- 网格 ----------

    private final class CardAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return cards.size();
        }

        @Override
        public Object getItem(int position) {
            return cards.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            FrameLayout cell = new FrameLayout(MainActivity.this);
            cell.setFocusable(true);
            StateListDrawable bg = new StateListDrawable();
            GradientDrawable on = new GradientDrawable();
            on.setColor(0xFF23232F);
            on.setCornerRadius(dp(12));
            on.setStroke(dp(2), 0xFF9CE4D2);
            GradientDrawable off = new GradientDrawable();
            off.setColor(0xFF16161E);
            off.setCornerRadius(dp(12));
            bg.addState(new int[]{android.R.attr.state_focused}, on);
            bg.addState(new int[]{}, off);
            cell.setBackgroundDrawable(bg);

            ImageView cover = new ImageView(MainActivity.this);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundColor(0xFF101018);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(132));
            cell.addView(cover, clp);

            Card card = cards.get(position);
            // 遥控器确定键 / 触摸都要能进：直接给格子挂点击，不依赖 GridView.onItemClick
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openCard(card);
                }
            });
            int w = dp(220);
            int h = dp(132);
            cover.setTag(ImageLoader.key(card.cover, w, h));
            ImageLoader.get(MainActivity.this).load(card.cover, cover, w, h);

            LinearLayout info = new LinearLayout(MainActivity.this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setPadding(dp(10), dp(6), dp(10), dp(8));
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.topMargin = dp(132);
            cell.addView(info, ilp);

            TextView title = new TextView(MainActivity.this);
            title.setText(card.title);
            title.setTextColor(TEXT);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            title.setMaxLines(2);
            info.addView(title);

            TextView meta = new TextView(MainActivity.this);
            String m = card.author.length() > 0 ? card.author : card.subtitle;
            meta.setText(card.timeText() + (m.length() > 0 ? " · " + m : ""));
            meta.setTextColor(MUTED);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            meta.setSingleLine(true);
            info.addView(meta);

            cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(210)));
            return cell;
        }
    }
}
