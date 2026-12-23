package com.b860.tv2;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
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

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 照 MyDouyin TV 的信息架构：平台 ▾ / 平台内栏目 / 卡片网格 / 选集 / 播放 */
public class MainActivity extends Activity {

    private static final int BG = 0xFF0D0D13;
    private static final int PANEL = 0xFF1B1B26;
    private static final int TEXT = 0xFFF7F5FA;
    private static final int MUTED = 0xFFBDB9CB;

    private final Handler ui = new Handler();

    /** 网络变化监听：同步 DNS 后自动重刷当前栏目 */
    private BroadcastReceiver netRx;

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
    /** 当前平台主题色，栏目焦点态用 */
    private int accent = 0xFFFF769A;
    /**
     * 顶部行自己管导航：headMode=true 时方向键由 Activity 直接路由，
     * 不再依赖系统 focus search —— 4.4 上这套 focus search 在弹窗关闭、
     * 列表重建之后经常把焦点丢在 GridView 容器上，遥控器就"失灵"了。
     */
    private boolean headMode = true;
    /** -1 = 平台按钮；>=0 = 栏目下标 */
    private int headIdx = -1;
    private String cursor = "";
    private boolean loading;
    private boolean hasMore;
    /**
     * 网格也自己管导航：不再指望 GridView 自己在焦点树里滚。
     * 4.4 上格子（FrameLayout）抢到焦点后，GridView 的 selection 不再移动，
     * OnItemSelected 永不触发 —— 表现就是"只能看第一屏，按向下没反应"。
     */
    private int gridIdx = -1;
    /** 按到底行时先把下一页拉回来，回来后再把光标往下挪 */
    private boolean pendingDown = false;

    static final class ModeItem {
        String id, label, accent;
    }

    private static final int REQ_LOGIN = 91;
    /** 已经为哪个「平台/栏目」自动弹过扫码页，避免来回切栏目反复弹 */
    private String autoLoginKey = "";
    /** 这个平台不支持扫码时的说明（卡片被按下时原样提示） */
    private String authNote = "";

    static final class Channel {
        String id, title, kind, filter;
    }

    /**
     * 影视（TVBox）自带的片源订阅。
     * 原项目的 /api/v1/modes/tvbox/detail 只要没有片源就直接 409 need_source：
     * 「还没有添加片源：先在「片源」里添加一个 TVBox 订阅」——
     * 盒子只有遥控器，让人手打订阅地址不现实，所以这里内置几个公开源自动补齐。
     */
    private static final String[][] DEFAULT_TV_SOURCES = {
            {"内置片源（无尽/百度/非凡/魔都）", "@builtin"},
    };
    /** 正在补片源，别并发重复加 */
    private volatile boolean sourceBusy = false;
    /** 本次进程里已经校验过影视片源 */
    private boolean tvChecked = false;
    /**
     * 影视片源站点全是 CF 类 WAF：默认的 okhttp UA 会被直接掐连接
     * （实测同一地址 curl/Go 用 okhttp UA 秒断，换 Chrome UA 就 200），
     * 所以订阅里显式带上浏览器 UA，核心会按订阅的 UA 发请求。
     */
    private static final String TV_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    /** feed 因 need_source 自动补过片源了，别再循环 */
    private boolean feedRetried = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        // 4.4 的盒子很容易"卡在触摸模式"：焦点会落到 GridView 容器上，方向键全废。
        // 让 DecorView 可触摸聚焦并抢一次焦点，保证方向键走的是真焦点。
        getWindow().getDecorView().setFocusableInTouchMode(true);
        getWindow().getDecorView().requestFocus();
        // 换网络后系统只更新 net.dns1，核心认的 /etc/resolv.conf 还是旧 DNS，
        // 结果就是"能打开、一个平台都刷不出来"。这里跟着网络变化同步。
        netRx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        DnsSync.sync(getApplicationContext());
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (chIdx >= 0) loadFeed(true);
                            }
                        });
                    }
                }, "dns").start();
            }
        };
        try {
            registerReceiver(netRx, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
        } catch (Throwable ignore) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    DnsSync.sync(getApplicationContext());
                    Bridge.ensure(getApplicationContext());
                    loadModes();
                } catch (final Throwable t) {
                    toast("核心启动失败：" + t.getMessage());
                }
            }
        }, "boot").start();
    }

    @Override
    protected void onDestroy() {
        if (netRx != null) {
            try {
                unregisterReceiver(netRx);
            } catch (Throwable ignore) {
            }
            netRx = null;
        }
        super.onDestroy();
    }

    // ---------- UI ----------

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        // 上下都留等量留白，高度固定：各平台栏目多少不同、字高不同，顶栏高度也不许变
        head.setPadding(dp(24), 0, dp(24), 0);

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
        // 滚动容器自己不吃焦点、也不吞方向键：左右键必须交给栏目项处理
        tabScroll.setFocusable(false);
        tabScroll.setFocusableInTouchMode(false);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(16);
        head.addView(tabScroll, tp);
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabScroll.addView(tabRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 顶栏固定 76dp：比原来"内容撑多高就多高"稳，栏目 5 个还是 12 个都一样高
        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(76)));

        // 顶栏和网格之间一条 1px 分隔线：既划清边界，也避免海报视觉上"顶到"菜单
        View divider = new View(this);
        divider.setBackgroundColor(0xFF23232E);
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(14));
        grid.setVerticalSpacing(dp(16));
        // 顶部留 12dp 空气，并且 clipToPadding=true：
        // 否则滚动时上半行会画进 padding 里，紧贴着菜单栏，看着就像被菜单栏压住了
        grid.setPadding(dp(24), dp(12), dp(24), dp(14));
        grid.setClipToPadding(true);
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
        paintHead();
    }

    /* 诊断开关：默认开着，便于在盒子上 adb logcat -s TV2UI:* 追遥控器/焦点问题；不想看日志就改 false */
    static final boolean DBG = true;

    private static void L(String s) {
        if (DBG) android.util.Log.d("TV2UI", s);
    }

    private void renderTabs() {
        int keep = headIdx;
        tabRow.removeAllViews();
        if (channels.isEmpty()) {
            paintHead();
            return;
        }
        for (int i = 0; i < channels.size(); i++) {
            final int index = i;
            Channel ch = channels.get(i);
            TextView tv = new TextView(this);
            tv.setText(ch.title);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            tv.setPadding(dp(14), dp(8), dp(14), dp(8));
            tv.setFocusable(true);
            tv.setClickable(true);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    headMode = true;
                    headIdx = index;
                    selectChannel(index);
                }
            });
            tv.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean has) {
                    // 只负责把焦点滚进可视区；headIdx 由我们自己的状态机维护，没人能改它
                    if (has) centerTab(v);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            tabRow.addView(tv, lp);
        }
        headIdx = Math.max(-1, Math.min(keep, tabRow.getChildCount() - 1));
        paintHead();
        L("renderTabs n=" + tabRow.getChildCount() + " chIdx=" + chIdx + " headIdx=" + headIdx
                + " headMode=" + headMode);
        if (headMode) {
            tabRow.post(new Runnable() {
                @Override
                public void run() {
                    focusHead();
                }
            });
        }
    }

    /**
     * 顶部行的"焦点"完全由我们自己画：headIdx 指着谁，谁就是主题色实底。
     * 不依赖系统的 state_focused —— 因为系统焦点在 4.4 上不一定会落到这个 View 上。
     */
    private void paintHead() {
        if (grid != null) {
            if (headMode) {
                // 顶部模式下把网格彻底关掉：既不吃焦点，也不让格子抢焦点。
                // 否则弹窗关闭后系统会把焦点塞给 GridView/第一个格子，和我们的高亮打架。
                grid.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                grid.setFocusable(false);
                grid.clearFocus();
                grid.clearChoices();
            } else {
                grid.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                grid.setFocusable(true);
            }
        }
        for (int i = 0; i < tabRow.getChildCount(); i++) {
            TextView tv = (TextView) tabRow.getChildAt(i);
            boolean focused = headMode && i == headIdx;
            boolean selected = i == chIdx;
            tv.setBackgroundDrawable(tabChip(focused ? accent : (selected ? TEXT : 0x00000000)));
            tv.setTextColor(focused || selected ? BG : TEXT);
            // 同步给无障碍/自动化层，方便外部核对"当前是哪一栏"
            tv.setSelected(selected);
        }
        if (modeBtn != null) {
            boolean onBtn = headMode && headIdx < 0;
            modeBtn.setBackgroundDrawable(tabChip(onBtn ? accent : PANEL, !onBtn));
            modeBtn.setTextColor(onBtn ? BG : TEXT);
        }
    }

    /** 圆角胶囊底；outline=true 时带主题色描边 */
    private android.graphics.drawable.Drawable tabChip(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(18));
        return d;
    }

    private android.graphics.drawable.Drawable tabChip(int color, boolean outline) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(18));
        if (outline) d.setStroke(dp(2), accent);
        return d;
    }

    /** 把系统焦点摆到 headIdx 对应的控件上（纯视觉/滚动用途，导航不依赖它） */
    private void focusHead() {
        final View target;
        if (headIdx < 0) {
            target = modeBtn;
        } else {
            target = tabRow.getChildAt(headIdx);
        }
        if (target == null) return;
        target.requestFocus();
        if (headIdx >= 0) centerTab(target);
        // 刚关掉的弹窗 / 刚重建的列表会让第一次 requestFocus 落空，补两次。
        final int snapshot = headIdx;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (headMode && headIdx == snapshot && !target.hasFocus()) {
                    target.requestFocus();
                }
            }
        }, 250);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (headMode && headIdx == snapshot && !target.hasFocus()) {
                    target.requestFocus();
                }
            }
        }, 700);
    }

    private void centerTab(View v) {
        int target = v.getLeft() - (tabScroll.getWidth() - v.getWidth()) / 2;
        if (target < 0) target = 0;
        tabScroll.smoothScrollTo(target, 0);
    }

    /** 顶部行按键：完全自管，返回 true 表示已消费 */
    private boolean handleHeadKey(int code) {
        int n = tabRow.getChildCount();
        if (n == 0) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_CENTER) {
                return false;
            }
            return false;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (headIdx > -1) {
                headIdx--;
                paintHead();
                focusHead();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (headIdx < n - 1) {
                headIdx++;
                paintHead();
                focusHead();
            } else {
                headMode = false;
                paintHead();
                focusGrid(grid.getSelectedItemPosition() < 0 ? 0 : grid.getSelectedItemPosition());
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (cards.isEmpty()) return true;      // 没内容就留在顶部，别把焦点丢进空网格
            headMode = false;
            paintHead();
            focusGrid(grid.getSelectedItemPosition() < 0 ? 0 : grid.getSelectedItemPosition());
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (headIdx < 0) {
                showModeMenu();
            } else {
                selectChannel(headIdx);
            }
            return true;
        }
        return false;
    }

    /** 焦点进网格第 pos 格；格子拿不到焦点时退回容器，至少方向键能动 */
    private void focusGrid(final int pos) {
        if (cards.isEmpty()) {
            headMode = true;
            paintHead();
            return;
        }
        final int p = Math.max(0, Math.min(pos, cards.size() - 1));
        headMode = false;
        gridIdx = p;
        grid.setSelection(p);
        grid.requestFocus();
        grid.post(new Runnable() {
            @Override
            public void run() {
                int idx = p - grid.getFirstVisiblePosition();
                View cell = grid.getChildAt(idx);
                if (cell != null) cell.requestFocus();
                snapRowToTop();
            }
        });
    }

    /** 焦点所在格子的位置；焦点不在网格里返回 -1 */
    private int focusedGridPos() {
        View f = getCurrentFocus();
        if (f == null || f == grid) return -1;
        return grid.getPositionForView(f);
    }

    /**
     * 网格按键：和顶部一样自管，按 index 算目标格，不依赖系统 focus search。
     * 到底行还有下一页时先拉数据，回来再把光标挪到新行。
     */
    private boolean handleGridKey(int code) {
        if (cards.isEmpty()) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                enterHead();
                return true;
            }
            return false;
        }
        if (gridIdx < 0 || gridIdx >= cards.size()) {
            gridIdx = Math.max(0, Math.min(grid.getSelectedItemPosition(), cards.size() - 1));
        }
        final int cols = Math.max(1, grid.getNumColumns());

        if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
            moveGrid(-1);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            moveGrid(1);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (gridIdx < cols) {
                enterHead();
            } else {
                moveGrid(-cols);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (gridIdx + cols <= cards.size() - 1) {
                moveGrid(cols);
            } else if (hasMore) {
                // 已是最后一排：翻页，等数据回来再往下走
                pendingDown = true;
                if (!loading) {
                    status.setText("加载更多…");
                    loadFeed(false);
                }
            } else {
                L("grid bottom，没有更多了");
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (gridIdx >= 0 && gridIdx < cards.size()) openCard(cards.get(gridIdx));
            return true;
        }
        return false;
    }

    private void moveGrid(int delta) {
        if (cards.isEmpty()) return;
        headMode = false;
        gridIdx = Math.max(0, Math.min(gridIdx + delta, cards.size() - 1));
        grid.setSelection(gridIdx);
        grid.requestFocus();
        final int p = gridIdx;
        grid.post(new Runnable() {
            @Override
            public void run() {
                View cell = grid.getChildAt(p - grid.getFirstVisiblePosition());
                if (cell != null) cell.requestFocus();
                snapRowToTop();
            }
        });
        // 快到底就预取下一页，别等按到最后一格才开始转圈
        if (hasMore && !loading && gridIdx >= cards.size() - grid.getNumColumns()) {
            loadFeed(false);
        }
        L("grid move -> " + gridIdx + "/" + cards.size());
    }

    /**
     * 把当前行贴齐网格顶部。系统为了让"焦点格"露出来只会滚最小距离，
     * 结果上半行卡在菜单栏下面半截——看着就像菜单栏压住了节目。
     */
    private void snapRowToTop() {
        if (grid == null || cards.isEmpty()) return;
        final int cols = Math.max(1, grid.getNumColumns());
        final int rowStart = (Math.max(0, gridIdx) / cols) * cols;
        grid.post(new Runnable() {
            @Override
            public void run() {
                View v = grid.getChildAt(rowStart - grid.getFirstVisiblePosition());
                if (v == null) return;
                int dy = v.getTop() - grid.getPaddingTop();
                // 只修"被切掉一部分"的行；整行已经对齐就别动，免得画面抖
                if (dy > 0 && dy < v.getHeight()) grid.smoothScrollBy(dy, 110);
            }
        });
    }

    private void selectChannel(int index) {
        if (index < 0 || index >= channels.size()) return;
        L("selectChannel index=" + index + " chIdx=" + chIdx);
        headMode = true;
        headIdx = index;
        if (index == chIdx) {
            paintHead();
            focusHead();
            return;
        }
        chIdx = index;
        renderTabs();
        cards.clear();
        gridIdx = -1;
        pendingDown = false;
        adapter.notifyDataSetChanged();
        cursor = "";
        hasMore = true;
        loadFeed(true);
    }

    private android.graphics.drawable.Drawable actionBackground(final int accentColor) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(accentColor);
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
            accent = Color.parseColor("#" + m.accent);
            modeBtn.setBackgroundDrawable(actionBackground(accent));
            modeBtn.setTextColor(TEXT);
        } catch (Throwable ignored) {
        }
        headMode = true;
        headIdx = -1;
        paintHead();
        modeBtn.requestFocus();
        channels.clear();
        chIdx = -1;
        cards.clear();
        gridIdx = -1;
        pendingDown = false;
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
                            // 换平台后把"我们自己的焦点"放在第一栏上，导航立刻可用
                            headMode = true;
                            headIdx = chIdx;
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

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_LOGIN) {
            if (res == RESULT_OK) {
                // 扫码成功：把「我的」重新拉一遍，这次核心会带登录态
                autoLoginKey = "";
                feedRetried = false;
                loadFeed(true);
            } else {
                status.setText("还没登录：按确定可以再扫一次");
                focusGrid(0);
            }
        }
    }

    private void loadFeed(final boolean reset) {
        if (loading || modeIdx < 0) return;
        if (chIdx < 0) {
            status.setText("该平台没有栏目");
            return;
        }
        // 进影视先把片源校正成内置的（旧的公开订阅站点在这条网络里已经打不开）
        if (isTvMode() && !tvChecked) {
            tvChecked = true;
            ensureTvSource(new Runnable() {
                @Override
                public void run() {
                    loadFeed(reset);
                }
            });
            return;
        }
        loading = true;
        final Channel ch = channels.get(chIdx);
        // 影视的「片源」栏不是节目列表，是订阅管理（原来的项目里这就是 /api/v1/tvbox/sources）
        if ("sources".equals(ch.kind) || "sources".equals(ch.id)) {
            loadSources(ch, reset);
            return;
        }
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
                        final String code = err.optString("code", "");
                        final String msg = err.optString("message", err.optString("code", "未知错误"));
                        if (!feedRetried && "need_source".equals(code)) {
                            // 影视没片源：自动补一个再重刷，别让用户卡在"需要额外条件"上
                            feedRetried = true;
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    loading = false;
                                    ensureTvSource(new Runnable() {
                                        @Override
                                        public void run() {
                                            loadFeed(true);
                                            feedRetried = false;
                                        }
                                    });
                                }
                            });
                            return;
                        }
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                loading = false;
                                if ("need_login".equals(code)) {
                                    // 「我的」这类栏目要登录：别甩一句报错，直接给一张扫码登录卡片
                                    showLoginCard(msg);
                                    return;
                                }
                                cards.clear();
                                gridIdx = -1;
                                pendingDown = false;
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
                            // 头部模式下绝不抢焦点：用户正在按左右键挑栏目时，
                            // 数据回来把焦点踹进网格就是这个 bug 的根源
                            if (!cards.isEmpty() && !headMode && !grid.hasFocus()
                                    && focusedGridPos() < 0) {
                                focusGrid(0);
                            }
                            if (pendingDown) {
                                pendingDown = false;
                                final int cols = Math.max(1, grid.getNumColumns());
                                final int target = Math.min(gridIdx + cols, cards.size() - 1);
                                if (target > gridIdx) {
                                    // 新的一页到了，光标继续往下走，用户感觉不到停顿
                                    moveGrid(target - gridIdx);
                                } else {
                                    L("到底了：没有更多行可去");
                                }
                            }
                            L("feed done cards=" + cards.size() + " headMode=" + headMode
                                    + " chIdx=" + chIdx + " headIdx=" + headIdx);
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            String msg = "加载失败：" + brief(t);
                            if (!DnsSync.lastOk) msg += "（" + DnsSync.hint() + "）";
                            status.setText(msg);
                        }
                    });
                }
            }
        }, "feed").start();
    }

    /**
     * 影视「片源」栏：列出已添加的订阅 + 内置推荐订阅。
     * 用确定键点一条 = 添加（或切到）它，不用打字。
     */
    private void loadSources(final Channel ch, final boolean reset) {
        if (reset) {
            cards.clear();
            adapter.notifyDataSetChanged();
        }
        status.setText("读取片源…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final ArrayList<Card> got = new ArrayList<Card>();
                String note = "";
                try {
                    JSONObject o = new JSONObject(Bridge.get("/api/v1/tvbox/sources"));
                    JSONObject err = o.optJSONObject("error");
                    if (err != null) note = err.optString("message", "读取片源失败");
                    final String active = o.optString("activeSubId", "");
                    JSONArray subs = o.optJSONArray("subscriptions");
                    ArrayList<String> have = new ArrayList<String>();
                    for (int i = 0; subs != null && i < subs.length(); i++) {
                        JSONObject s = subs.getJSONObject(i);
                        String sid = s.optString("id", "");
                        String url = s.optString("url", "");
                        have.add(url);
                        Card c = new Card();
                        c.mode = "tvbox";
                        c.id = "src:" + sid;
                        c.title = s.optString("name", "片源") + (sid.equals(active) ? "  ✓ 使用中" : "");
                        c.subtitle = url;
                        got.add(c);
                    }
                    for (String[] d : DEFAULT_TV_SOURCES) {
                        String target = d[1];
                        if ("@builtin".equals(target)) {
                            try {
                                target = writeBuiltinTvSources();
                            } catch (Throwable t) {
                                L("builtin tv write fail " + t);
                                continue;
                            }
                        }
                        if (have.contains(target)) continue;
                        Card c = new Card();
                        c.mode = "tvbox";
                        c.id = "add:" + target;
                        c.title = "＋ " + d[0];
                        c.subtitle = "按确定键添加这条片源";
                        got.add(c);
                    }
                    JSONArray sites = o.optJSONArray("sites");
                    if (sites != null && sites.length() > 0 && note.length() == 0) {
                        note = "可用站点 " + sites.length() + " 个";
                    }
                } catch (final Throwable t) {
                    note = "读取片源失败：" + brief(t);
                }
                final String msg = note;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        cards.addAll(got);
                        adapter.notifyDataSetChanged();
                        loading = false;
                        hasMore = false;
                        cursor = "";
                        status.setText(cards.isEmpty()
                                ? (msg.length() > 0 ? msg : "还没有片源，按确定键添加上面推荐的订阅")
                                : "共 " + cards.size() + " 条" + (msg.length() > 0 ? "，" + msg : ""));
                        if (!cards.isEmpty() && !headMode && !grid.hasFocus() && focusedGridPos() < 0) {
                            focusGrid(0);
                        }
                        L("sources done cards=" + cards.size() + " " + msg);
                    }
                });
            }
        }, "tvsrc-list").start();
    }

    private boolean isTvMode() {
        return modeIdx >= 0 && "tvbox".equals(modes.get(modeIdx).id);
    }

    /**
     * 把 assets/tvsources.json 落到私有目录，返回它的绝对路径。
     * 核心支持「非 http 地址」的订阅，所以片源可以完全内置，不依赖任何在线配置：
     * 0827 那类公开配置里的站点在这条网络里基本都打不开（DNS 被拦/站点已停）。
     * 每次启动都重写一遍，升级 App 后站点列表自动跟着换。
     */
    private String writeBuiltinTvSources() throws Exception {
        File f = new File(getFilesDir(), "tvsources.json");
        InputStream is = getAssets().open("tvsources.json");
        FileOutputStream fos = new FileOutputStream(f);
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
        fos.close();
        is.close();
        return f.getAbsolutePath();
    }

    /**
     * 影视没有片源时自动补一个默认订阅，补完再执行 then（一定会回到 UI 线程）。
     * 已经订阅过就直接回调，不打扰用户。
     */
    private void ensureTvSource(final Runnable then) {
        if (!isTvMode()) {
            if (then != null) ui.post(then);
            return;
        }
        if (sourceBusy) {
            if (then != null) ui.post(then);
            return;
        }
        sourceBusy = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean added = false;
                boolean hasBuiltin = false;
                List<String> oldIds = new ArrayList<String>();
                String path = null;
                try {
                    path = writeBuiltinTvSources();
                } catch (Throwable t) {
                    L("builtin tv write fail " + t);
                }
                try {
                    JSONObject o = new JSONObject(Bridge.get("/api/v1/tvbox/sources"));
                    JSONArray subs = o.optJSONArray("subscriptions");
                    if (subs != null) {
                        for (int i = 0; i < subs.length(); i++) {
                            JSONObject s = subs.optJSONObject(i);
                            if (s == null) continue;
                            if (path != null && path.equals(s.optString("url", ""))) hasBuiltin = true;
                            String id = s.optString("id", "");
                            if (id.length() > 0) oldIds.add(id);
                        }
                    }
                } catch (Throwable t) {
                    L("sources query fail " + t);
                }
                // 没有内置片源（或还挂着失效的外部订阅）→ 换成内置的
                if (!hasBuiltin && path != null) {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("kind", "sub");
                        body.put("name", DEFAULT_TV_SOURCES[0][0]);
                        body.put("url", path);
                        Bridge.post("/api/v1/tvbox/sources", body.toString());
                        added = true;
                        L("tv source added builtin");
                    } catch (Throwable t) {
                        L("tv source fail builtin -> " + t);
                    }
                    if (added) {
                        // 清掉失效的旧订阅（0827 那批站点在这个网络里已经打不开）
                        for (String id : oldIds) {
                            try {
                                Bridge.delete("/api/v1/tvbox/sources/" + enc(id));
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                final boolean ok = added;
                sourceBusy = false;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (ok) status.setText("已自动添加片源：" + DEFAULT_TV_SOURCES[0][0]);
                        if (then != null) then.run();
                    }
                });
            }
        }, "tvsrc").start();
    }

    /** 需要登录的栏目：摆一张卡片，按确定就进扫码页 */
    private void showLoginCard(String why) {
        cards.clear();
        final Card c = new Card();
        c.mode = modes.get(modeIdx).id;
        c.id = "auth:login";
        c.title = "扫码登录 " + modes.get(modeIdx).label;
        c.subtitle = why == null || why.length() == 0 ? "手机扫码即可，不用键盘" : why;
        c.author = "遥控器按确定打开二维码";
        cards.add(c);
        gridIdx = -1;
        pendingDown = false;
        authNote = "";
        adapter.notifyDataSetChanged();
        status.setText("这个栏目要先登录：" + (why == null ? "" : why));
        focusGrid(0);
        checkCanQr(c);
    }

    /**
     * 不是所有平台都能在电视上扫码（抖音要 WebView，TikTok 要网页）。
     * 先问核心 /auth/status 的 canQr，能扫就自动弹二维码，不能扫就老老实实说清楚，
     * 别让用户对着一张空白码发呆。
     */
    private void checkCanQr(final Card c) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean can = false;
                String note = "";
                try {
                    JSONObject st = new JSONObject(Bridge.get("/api/v1/auth/status"));
                    JSONObject all = st.optJSONObject("modes");
                    JSONObject m = all == null ? null : all.optJSONObject(c.mode);
                    can = m != null && m.optBoolean("canQr", false);
                } catch (Throwable t) {
                    note = "查不到登录方式：" + brief(t);
                }
                final boolean ok = can;
                final String nn = note;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (ok) {
                            String key = c.mode + "/" + (chIdx >= 0 && chIdx < channels.size()
                                    ? channels.get(chIdx).id : "");
                            // 第一次进这个栏目直接把扫码页弹出来，不要让人先去找那张卡片
                            if (!key.equals(autoLoginKey)) {
                                autoLoginKey = key;
                                openLogin();
                            }
                            status.setText("这个栏目要先登录，手机扫一下就行");
                            return;
                        }
                        authNote = nn.length() > 0 ? nn
                                : "这个平台在电视上没法扫码（要 WebView）："
                                + "先在电脑版登录后用「客厅伴侣」同步，或换个不要登录的栏目看";
                        status.setText(authNote);
                        if (cards.size() > 0) {
                            cards.get(0).subtitle = authNote;
                            adapter.notifyDataSetChanged();
                        }
                    }
                });
            }
        }).start();
    }

    private void openLogin() {
        final String id = modes.get(modeIdx).id;
        Intent it = new Intent(this, LoginActivity.class);
        it.putExtra("mode", id);
        it.putExtra("label", modes.get(modeIdx).label);
        startActivityForResult(it, REQ_LOGIN);
    }

    private void openCard(final Card card) {
        openCard(card, false);
    }

    private void openCard(final Card card, final boolean retried) {
        if (card.id.startsWith("auth:login")) {
            if (authNote != null && authNote.length() > 0) {
                status.setText(authNote);
                return;
            }
            openLogin();
            return;
        }
        // 片源栏里的条目不是影片，而是"添加/启用订阅"
        if (card.id.startsWith("add:") || card.id.startsWith("src:")) {
            applySourceCard(card);
            return;
        }
        status.setText("打开 " + card.title + " …");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String json = Bridge.get("/api/v1/modes/" + card.mode + "/detail?id=" + enc(card.id));
                    final JSONObject o = new JSONObject(json);
                    JSONObject err = o.optJSONObject("error");
                    if (err != null) {
                        final String code = err.optString("code", "");
                        final String msg = err.optString("message", code);
                        if (!retried && "need_source".equals(code)) {
                            // 影视还没片源：自动补一个再重试，用户不用去「片源」里手填地址
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    ensureTvSource(new Runnable() {
                                        @Override
                                        public void run() {
                                            openCard(card, true);
                                        }
                                    });
                                }
                            });
                            return;
                        }
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                status.setText("打开失败：" + msg);
                            }
                        });
                        return;
                    }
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

    /** 片源栏：add:url = 添加订阅；src:id = 切到这条订阅 */
    private void applySourceCard(final Card card) {
        final boolean add = card.id.startsWith("add:");
        final String key = card.id.substring(4);
        status.setText(add ? "添加片源…" : "切换片源…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    if (add) {
                        String name = key;
                        for (String[] s : DEFAULT_TV_SOURCES) {
                            if (s[1].equals(key)) name = s[0];
                        }
                        if (name.endsWith("tvsources.json")) name = DEFAULT_TV_SOURCES[0][0];
                        JSONObject body = new JSONObject();
                        body.put("kind", "sub");
                        body.put("name", name);
                        body.put("url", key);
                        body.put("userAgent", TV_UA);
                        Bridge.post("/api/v1/tvbox/sources", body.toString());
                        msg = "已添加片源：" + name;
                    } else {
                        Bridge.post("/api/v1/tvbox/sources/" + enc(key) + "/activate", "{}");
                        msg = "已切换片源";
                    }
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("片源操作失败：" + brief(t));
                        }
                    });
                    return;
                }
                final String done = msg;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        status.setText(done);
                        loadFeed(true);
                    }
                });
            }
        }, "tvsrc2").start();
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
        play(id, routeId, episodeIndex, false);
    }

    private void play(final String id, final String routeId, final int episodeIndex, final boolean retried) {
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
                    JSONObject err = o.optJSONObject("error");
                    if (err != null && !retried && "need_source".equals(err.optString("code", ""))) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                ensureTvSource(new Runnable() {
                                    @Override
                                    public void run() {
                                        play(id, routeId, episodeIndex, true);
                                    }
                                });
                            }
                        });
                        return;
                    }
                    // 片源站点的视频 CDN 偶发抽风（超时/连接被掐），核心标了 action=retry，
                    // 这里自动重试一次，别让用户只看到"视频流打不开"。
                    if (err != null && !retried && "retry".equals(err.optString("action", ""))) {
                        L("play retry: " + err.optString("message", ""));
                        try {
                            Thread.sleep(1200);
                        } catch (InterruptedException ignored) {
                        }
                        play(id, routeId, episodeIndex, true);
                        return;
                    }
                    final String url = o.optString("streamUrl", "");
                    if (url.length() == 0) {
                        String why = err != null ? err.optString("message", "没有播放地址")
                                : o.optString("message", "没有播放地址");
                        if (why.contains("片源里没有找到")) {
                            why = "这家片源没有这部片，去「片库」翻翻，或换到别的平台看看";
                        } else if (why.contains("视频流打不开")) {
                            why = whatStreamFail(why);
                        }
                        throw new Exception(why);
                    }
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

    /** 把"视频流打不开：Get \"https://...\": xxx"翻成人话，别把整条 URL 塞给用户 */
    private static String whatStreamFail(String raw) {
        String low = raw.toLowerCase();
        if (low.contains("deadline exceeded") || low.contains("timeout")) {
            return "片源的视频服务器没响应（超时），过一会儿再点一次";
        }
        if (low.contains("malformed http response") || low.contains("protocol_error") || low.contains("transport connection broken")) {
            return "片源的视频服务器协议不对（这条线路在 4.4 盒子上连不上），换一条线路或换片";
        }
        if (low.contains("403") || low.contains("401")) {
            return "片源的视频服务器拒绝了请求（403），换一条线路或换片";
        }
        if (low.contains("404")) {
            return "片源的视频地址已经失效（404），换一条线路或换片";
        }
        if (low.contains("no such host") || low.contains("lookup")) {
            return "片源的视频域名解析不到，过一会儿再试";
        }
        return "片源的视频流打不开，已自动重试过一次；换一条线路或换片试试";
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

    /**
     * 顶部行的方向键全部在这里拦：headMode 为真时不需要系统焦点配合，
     * 所以弹窗关闭、列表重建、焦点丢失都不会再把遥控器"弄死"。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && headMode) {
            int code = e.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_CENTER
                    || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                L("head key " + code + " headIdx=" + headIdx + " chIdx=" + chIdx + " n=" + tabRow.getChildCount());
                if (handleHeadKey(code)) return true;
            }
        } else if (e.getAction() == KeyEvent.ACTION_DOWN) {
            int code = e.getKeyCode();
            L("grid key " + code + " headMode=" + headMode);
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                    || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (handleGridKey(code)) return true;
            }
        }
        return super.dispatchKeyEvent(e);
    }

    /** 从网格回到顶部（当前选中栏目），平时按上键/返回键都走这里 */
    private void enterHead() {
        if (tabRow.getChildCount() == 0) return;
        headMode = true;
        headIdx = chIdx >= 0 ? chIdx : 0;
        paintHead();
        focusHead();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (!headMode) {
            if (code == KeyEvent.KEYCODE_BACK) {
                enterHead();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                int pos = focusedGridPos();
                View cur = getCurrentFocus();
                boolean topRow = pos >= 0 && pos < grid.getNumColumns()
                        && grid.getFirstVisiblePosition() == 0;
                if (topRow || cur == grid || cur == null) {
                    enterHead();
                    return true;
                }
            }
        } else if (code == KeyEvent.KEYCODE_BACK) {
            // 顶部行里按返回：先退回平台按钮，再按才退出
            if (headIdx > -1) {
                headIdx = -1;
                paintHead();
                focusHead();
                return true;
            }
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || !headMode) return;
        paintHead();
        final int target = headIdx;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (headMode && headIdx == target) focusHead();
            }
        }, 150);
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

            // 高度交给内容自己算：原来写死 210dp，比实际内容高 30dp，
            // 每张卡下面都多出一截空白，看着像卡片被压扁、行距忽大忽小
            cell.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return cell;
        }
    }
}
