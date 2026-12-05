package com.dfy.rustplayer.pc;

import org.json.JSONArray;
import org.json.JSONObject;

import com.dfy.rustplayer.Core;

import java.util.ArrayList;
import java.util.List;

public class Track {
    public int id;
    public String title = "";
    public String artist = "";
    public String album = "";
    public String path = "";
    public int dur;

    /** 曲库排序用。只在本机内存里有效，不参与持久化（Rust 那边的 Track 没有这两项）。 */
    public long size = 0;
    public long mtime = 0;

    public Track() {
    }

    public Track(int id, String title, String artist, String album, String path, int dur) {
        this.id = id;
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.album = album == null ? "" : album;
        this.path = path == null ? "" : path;
        this.dur = dur;
    }

    public Track(int id, String title, String artist, String album, String path, int dur,
                 long size, long mtime) {
        this(id, title, artist, album, path, dur);
        this.size = size;
        this.mtime = mtime;
    }

    public String toJson() {
        return Core.makeTrack(id, title, artist, album, path, dur);
    }

    /** 曲目身份：和 Rust 侧 Track::key() 保持完全一致（有 MediaStore id 用 id，否则用路径） */
    public String key() {
        return id != 0 ? ("i" + id) : ("p" + path);
    }

    public String display() {
        String a = (artist == null || artist.trim().isEmpty() || "<unknown>".equals(artist)) ? "未知歌手" : artist;
        return title + " - " + a;
    }

    public static Track fromJson(JSONObject o) {
        Track t = new Track();
        t.id = o.optInt("id", 0);
        t.title = o.optString("title", "");
        t.artist = o.optString("artist", "");
        t.album = o.optString("album", "");
        t.path = o.optString("path", "");
        t.dur = o.optInt("dur", 0);
        t.size = o.optLong("size", 0);
        t.mtime = o.optLong("mtime", 0);
        return t;
    }

    public static List<Track> fromJsonArray(String json) {
        List<Track> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        } catch (Exception ignore) {
        }
        return out;
    }

    public static String listToJson(List<Track> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(list.get(i).toJson());
        }
        sb.append(']');
        return sb.toString();
    }
}
