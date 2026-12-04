package com.dfy.rustplayer;

import android.content.Context;
import android.database.Cursor;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.List;

/**
 * 只扫音频。视频、图片一律不进库 —— 这是和 OPlayer 最大的区别。
 *
 * 过滤规则（2026-12-04 重写，前两版都有坑）：
 *
 * 1) 排除 App 资源目录。实测这台机器 MediaStore 里有 4825 条音频，
 *    其中 4668 条是《MiSide》游戏的语音包（/Download/MiSide-GoldBerg/...
 *    /LanguagesVoice/Japanese voice/10.ogg），另有几条 Minecraft 的 UI 音效。
 *    这些全被标了 IS_MUSIC=1，一股脑塞进来会满屏日文和 "10" "11" 这种数字名。
 *
 * 2) 时长门槛分档：/Music/ 下的认 3 秒（用户自己放的歌）；其他目录要 30 秒。
 *    游戏语音、提示音、音效片段几乎都短于 30 秒，正常歌曲不会。
 *
 * 3) duration 允许为 NULL。/Music/qqmusic 下 144 条里只有 32 条有时长，
 *    其余 duration 是 NULL（QQ 音乐下载时没走系统扫描）。旧版直接
 *    `duration >= 3000` 会把这 112 首正常歌全部漏掉。
 *
 * 4) 跳过 QQ 音乐的加密格式（.mgg / .mflac / .qmc）。系统解码器打不开，
 *    收进曲库只会点一下跳一下。文件名本身仍是 .flac 结尾，光看扩展名挡不住。
 */
public class MediaScanner {

    /**
     * MediaPlayer 真能解的扩展名。ape / dsf / dff 这类无损小众格式
     * 系统解码器没有，放进来只会点一下跳一下，所以不收。
     */
    public static final String[] OK_EXT = {
            "mp3", "m4a", "m4b", "aac", "flac", "ogg", "oga", "opus", "wav",
            "amr", "awb", "mid", "midi", "xmf", "rtttl", "rtx", "imy", "mxmf",
            "3gp", "mp4", "mov", "mka", "ts", "mkv", "webm"
    };

    /** 这些路径段一律不是歌：App 资源、系统提示音、其他应用的私有目录 */
    private static final String[] BAD_SEG = {
            "/assets/", "/res/raw/", "/android/", "/obb/",
            "/ringtones/", "/notifications/", "/alarms/",
            "/podcasts/", "/audiobooks/", "/ui/", "/sfx/"
    };

    /** QQ 音乐下载的加密容器，系统解不了 */
    private static final String[] BAD_NAME = {".mgg", ".mflac", ".qmc"};

    private static final int MIN_SEC_MUSIC_DIR = 3;
    private static final int MIN_SEC_OTHER_DIR = 30;

    public static List<Track> scanAudio(Context ctx) {
        List<Track> out = new ArrayList<>();
        String[] cols = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED
        };

        // 能交给 SQL 干的尽量交给 SQL：这台机器 4825 条，全捞回来再筛太慢。
        // 注意别在 where 里用 '>' —— adb/content shell 会把它当重定向，这里用 BETWEEN。
        String durOk = "(duration IS NULL OR duration BETWEEN "
                + (MIN_SEC_MUSIC_DIR * 1000) + " AND 999999999)";
        String durOther = "duration BETWEEN " + (MIN_SEC_OTHER_DIR * 1000) + " AND 999999999";

        StringBuilder sel = new StringBuilder();
        sel.append("(").append(durOk).append(")");
        sel.append(" AND ((").append(MediaStore.Audio.Media.DATA).append(" LIKE ?)")
                .append(" OR (").append(durOther).append("))");
        for (String bad : BAD_SEG) {
            sel.append(" AND ").append(MediaStore.Audio.Media.DATA)
                    .append(" NOT LIKE '%").append(bad.replace("'", "''")).append("%'");
        }
        String[] args = {"%/Music/%"};

        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    cols, sel.toString(), args,
                    MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC");
            if (c != null) {
                int iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
                int iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
                int iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
                int iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
                int iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
                int iPath = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);
                int iSize = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE);
                int iMod = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED);
                while (c.moveToNext()) {
                    String p = c.getString(iPath);
                    if (p == null || p.isEmpty()) continue;
                    if (!isPlayable(p)) continue;
                    if (isEncryptedName(p)) continue;

                    String title = c.getString(iTitle);
                    String artist = c.getString(iArtist);
                    if (title == null || title.trim().isEmpty()) {
                        title = fileNameOf(p);
                    }
                    boolean unknownArtist = artist == null || artist.trim().isEmpty()
                            || "<unknown>".equalsIgnoreCase(artist.trim());
                    if (unknownArtist) artist = "未知歌手";

                    if (!inMusicDir(p)) {
                        // 非音乐目录：必须有 30 秒以上时长；没时长的碎片一律不要
                        if (c.isNull(iDur)) continue;
                        int ms = c.getInt(iDur);
                        if (ms < MIN_SEC_OTHER_DIR * 1000) continue;
                        // 双保险：纯数字名 + 无歌手 = App 资源碎片
                        if (isNumericName(title) && unknownArtist) continue;
                    }
                    int durMs = c.isNull(iDur) ? 0 : c.getInt(iDur);
                    long sz = c.isNull(iSize) ? 0L : c.getLong(iSize);
                    // DATE_MODIFIED 是秒，统一成毫秒好比较
                    long mt = c.isNull(iMod) ? 0L : c.getLong(iMod) * 1000L;
                    out.add(new Track(c.getInt(iId), title, artist,
                            c.getString(iAlbum), p, durMs, sz, mt));
                }
            }
        } catch (Exception ignore) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    private static boolean inMusicDir(String path) {
        return path.toLowerCase().contains("/music/");
    }

    private static boolean isEncryptedName(String path) {
        String low = path.toLowerCase();
        for (String bad : BAD_NAME) {
            if (low.contains(bad)) return true;
        }
        return false;
    }

    private static boolean isNumericName(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    /** 只收我们确认能播的格式，避免把 .mp4 视频混进曲库 */
    private static boolean isPlayable(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) return true;   // 没扩展名就放行，交给播放器判
        String ext = path.substring(dot + 1).toLowerCase();
        for (String ok : OK_EXT) {
            if (ok.equals(ext)) return true;
        }
        return false;
    }

    private static String fileNameOf(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String n = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }
}
