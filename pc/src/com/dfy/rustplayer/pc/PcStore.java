package com.dfy.rustplayer.pc;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 电脑端本地数据：曲库扫描结果、歌单、队列、播放设置。
 * 存档放在 %APPDATA%\MusicBox\state.json（便携版跟着用户配置走，不污染程序目录）。
 */
public final class PcStore {

    public static final class Sheet {
        public long id;
        public String name = "";
        public List<Track> tracks = new ArrayList<>();

        public Sheet() {
        }

        public Sheet(long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private static final String[] AUDIO_EXT = {
            "mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "ape", "wma",
            "aiff", "aif", "alac", "mp2", "ac3", "mka", "amr", "dsf", "dff"
    };

    public static File stateDir() {
        String appdata = System.getenv("APPDATA");
        File d = (appdata != null && !appdata.isEmpty())
                ? new File(appdata, "MusicBox")
                : new File(System.getProperty("user.home"), ".musicbox");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    private static File stateFile() {
        return new File(stateDir(), "state.json");
    }

    // ------------------------------------------------------------------ 扫描

    public static boolean isAudio(File f) {
        if (!f.isFile()) return false;
        String n = f.getName().toLowerCase();
        int dot = n.lastIndexOf('.');
        if (dot < 0) return false;
        String ext = n.substring(dot + 1);
        for (String e : AUDIO_EXT) if (e.equals(ext)) return true;
        return false;
    }

    /** 递归扫目录，把音频文件全捞出来 */
    public static List<Track> scan(List<File> dirs) {
        List<Track> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (File d : dirs) {
            if (d == null || !d.isDirectory()) continue;
            walk(d, out, seen, 0);
        }
        out.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
        return out;
    }

    private static void walk(File dir, List<Track> out, java.util.Set<String> seen, int depth) {
        if (depth > 12 || out.size() > 20000) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) {
                String nm = f.getName();
                if (nm.startsWith(".") || "node_modules".equals(nm)) continue;
                walk(f, out, seen, depth + 1);
            } else if (isAudio(f)) {
                String p = f.getAbsolutePath();
                if (!seen.add(p)) continue;
                out.add(makeTrack(f));
            }
        }
    }

    private static Track makeTrack(File f) {
        String base = f.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        String artist = "";
        String title = base;
        int dash = base.indexOf(" - ");
        if (dash > 0) {
            artist = base.substring(0, dash).trim();
            title = base.substring(dash + 3).trim();
        }
        String album = f.getParentFile() == null ? "" : f.getParentFile().getName();
        Track t = new Track(0, title, artist, album, f.getAbsolutePath(), 0,
                f.length(), f.lastModified());
        return t;
    }

    // ------------------------------------------------------------------ 存档

    public static final class State {
        public List<Track> lib = new ArrayList<>();
        public List<File> dirs = new ArrayList<>();
        public List<Sheet> sheets = new ArrayList<>();
        public List<Track> queue = new ArrayList<>();
        public float volume = 0.8f;
        public int repeat = PcPlayer.REPEAT_LIST;
        public boolean shuffle = false;
        public String outDir = "";
        public long nextSheetId = 1;
    }

    public static State load() {
        State s = new State();
        File f = stateFile();
        if (!f.isFile()) return s;
        try {
            String txt = readAll(f);
            JSONObject o = new JSONObject(txt);
            JSONArray la = o.optJSONArray("lib");
            if (la != null) s.lib = Track.fromJsonArray(la.toString());
            JSONArray da = o.optJSONArray("dirs");
            if (da != null) {
                for (int i = 0; i < da.length(); i++) {
                    String p = da.optString(i, "");
                    if (!p.isEmpty()) s.dirs.add(new File(p));
                }
            }
            JSONArray sa = o.optJSONArray("sheets");
            if (sa != null) {
                for (int i = 0; i < sa.length(); i++) {
                    JSONObject so = sa.optJSONObject(i);
                    if (so == null) continue;
                    Sheet sh = new Sheet(so.optLong("id", i + 1), so.optString("name", "歌单"));
                    sh.tracks = Track.fromJsonArray(so.optJSONArray("tracks") == null
                            ? "[]" : so.optJSONArray("tracks").toString());
                    s.sheets.add(sh);
                }
            }
            JSONArray qa = o.optJSONArray("queue");
            if (qa != null) s.queue = Track.fromJsonArray(qa.toString());
            s.volume = (float) o.optDouble("volume", 0.8);
            s.repeat = o.optInt("repeat", PcPlayer.REPEAT_LIST);
            s.shuffle = o.optBoolean("shuffle", false);
            s.outDir = o.optString("outDir", "");
            s.nextSheetId = o.optLong("nextSheetId", 1);
        } catch (Exception ignore) {
        }
        return s;
    }

    public static void save(State s) {
        try {
            JSONObject o = new JSONObject();
            JSONArray la = new JSONArray();
            for (Track t : s.lib) la.put(new JSONObject(t.toJson()));
            o.put("lib", la);

            JSONArray da = new JSONArray();
            for (File d : s.dirs) da.put(d.getAbsolutePath());
            o.put("dirs", da);

            JSONArray sa = new JSONArray();
            for (Sheet sh : s.sheets) {
                JSONObject so = new JSONObject();
                so.put("id", sh.id);
                so.put("name", sh.name);
                JSONArray ta = new JSONArray();
                for (Track t : sh.tracks) ta.put(new JSONObject(t.toJson()));
                so.put("tracks", ta);
                sa.put(so);
            }
            o.put("sheets", sa);

            JSONArray qa = new JSONArray();
            for (Track t : s.queue) qa.put(new JSONObject(t.toJson()));
            o.put("queue", qa);

            o.put("volume", (double) s.volume);
            o.put("repeat", s.repeat);
            o.put("shuffle", s.shuffle);
            o.put("outDir", s.outDir);
            o.put("nextSheetId", s.nextSheetId);

            writeAll(stateFile(), o.toString(1));
        } catch (Exception ignore) {
        }
    }

    private static String readAll(File f) throws Exception {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            byte[] b = new byte[(int) raf.length()];
            raf.readFully(b);
            return new String(b, StandardCharsets.UTF_8);
        }
    }

    private static void writeAll(File f, String s) throws Exception {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
        if (f.exists() && !f.delete()) {
            tmp.delete();
            return;
        }
        tmp.renameTo(f);
    }
}
