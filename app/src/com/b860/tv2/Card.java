package com.b860.tv2;

import org.json.JSONObject;

/** 一张卡片（视频 / 剧集 / 书 / 专辑） */
public final class Card {
    public String mode;
    public String id = "";
    public String title = "";
    public String subtitle = "";
    public String author = "";
    public String cover = "";
    public String aspect = "";
    public String badge = "";
    public int durationSec;
    public boolean isLive;
    public boolean isVertical;

    public static Card from(JSONObject o, String mode) {
        if (o == null) return null;
        Card c = new Card();
        c.mode = mode;
        c.id = o.optString("id", "");
        c.title = o.optString("title", "");
        c.subtitle = o.optString("subtitle", "");
        c.author = o.optString("author", "");
        c.cover = o.optString("cover", "");
        c.aspect = o.optString("aspect", "");
        c.badge = o.optString("badge", "");
        c.durationSec = o.optInt("durationSec", 0);
        c.isLive = o.optBoolean("isLive", false);
        c.isVertical = o.optBoolean("isVertical", false);
        return c;
    }

    public String timeText() {
        if (isLive) return "直播";
        if (durationSec <= 0) return badge.isEmpty() ? subtitle : badge;
        int m = durationSec / 60;
        int s = durationSec % 60;
        return String.format("%d:%02d", m, s);
    }
}
