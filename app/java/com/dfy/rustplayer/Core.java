package com.dfy.rustplayer;

/** Rust 核心的入口。所有业务逻辑（播放列表/曲库/歌单/队列/持久化）都在 libdfycore.so 里。 */
public final class Core {
    static {
        System.loadLibrary("dfycore");
    }

    public static native int ping();

    public static native String version();

    public static native void init(String dataDir);

    // 播放列表（当前队列）
    public static native String addTracks(String jsonArray);

    public static native String insertTracks(int at, String jsonArray);

    public static native String removeAt(int idx);

    public static native String moveTrack(int from, int to);

    public static native String clearPlaylist();

    public static native String playlist();

    public static native int playlistSize();

    // 歌单
    public static native String listsJson();

    public static native long createList(String name);

    public static native int renameList(long id, String name);

    public static native int deleteList(long id);

    public static native String addToList(long id, String jsonArray);

    public static native int removeFromList(long id, int idx);

    public static native String listTracks(long id);

    public static native int loadList(long id, boolean replace);

    public static native int saveQueueToList(long id);

    // 曲库
    public static native int setLibrary(String jsonArray);

    public static native String library();

    public static native String searchLibrary(String q);

    // 播放队列
    public static native void setShuffle(boolean on, int cur);

    public static native void setRepeat(int mode);

    public static native int nextIndex(int cur, boolean auto);

    public static native int prevIndex(int cur);

    public static native void rebuildOrder(int cur);

    // 工具
    public static native String outputPath(String baseDir, String title);

    public static native String escape(String s);

    public static native String makeTrack(int id, String title, String artist, String album, String path, int dur);

    // ---------------- 音频效果（flac/pcm 处理都在 Rust 侧） ----------------

    public static native long fxCreate(int mode, int channels, int rate);

    public static native float[] fxProcess(long handle, float[] pcm);

    public static native float[] fxFlush(long handle);

    public static native void fxFree(long handle);
}
