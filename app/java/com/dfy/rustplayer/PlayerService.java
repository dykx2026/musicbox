package com.dfy.rustplayer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.audiofx.Equalizer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.IBinder;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * 播放服务：持有 MediaPlayer，队列顺序完全交给 Rust 核心算。
 *
 * 前台服务 + MediaSession：锁屏、耳机线控、通知栏三键都能控，
 * 系统在内存吃紧时也不会随便把播放中的进程杀掉。
 * 播完/出错都自动跳下一首，不会停在原地。
 */
public class PlayerService extends Service implements MediaPlayer.OnPreparedListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener {

    public static final String CH_ID = "playback";
    public static final int NOTI_ID = 1001;

    public static final String ACT_PREV = "com.dfy.rustplayer.PREV";
    public static final String ACT_TOGGLE = "com.dfy.rustplayer.TOGGLE";
    public static final String ACT_NEXT = "com.dfy.rustplayer.NEXT";

    /** 音效预设：名字 + 每条对应 5 个频段的增益（毫贝，±1500 = ±15dB） */
    public static final String[] EQ_NAMES = {"平直", "千细人声", "温暖厚实", "通透", "低音", "摇滚", "电台"};

    /** 播放模式：0=列表循环 1=单曲循环 2=随机播放 */
    public static final String[] MODE_NAMES = {"列表循环", "单曲循环", "随机播放"};
    private static final short[][] EQ_GAIN = {
            {0, 0, 0, 0, 0},
            {-250, -100, 350, 450, 250},
            {450, 250, 0, -120, -250},
            {-120, 0, 120, 350, 550},
            {650, 450, 100, -120, -250},
            {450, 250, -120, 250, 550},
            {-650, -250, 550, 450, 120},
    };

    public interface Listener {
        void onTrackChanged(int index, Track t);

        void onStateChanged(boolean playing);

        void onProgress(int posMs, int durMs);

        /**
         * 用户点的歌播不了。以前这种情况会被静默跳过、去播下一首，
         * 表现就是「点了 A 却响了 B」。现在必须停下来并说明原因。
         */
        default void onPlayError(Track t, String reason) {
        }
    }

    public static PlayerService INSTANCE;

    private MediaPlayer mp;
    private MediaSession session;
    private Equalizer eq;
    private int eqPreset = 0;
    private int playMode = 0;
    private final List<Track> list = new ArrayList<>();
    private int cur = -1;
    private boolean prepared = false;
    private boolean pendingPlay = false;
    private int errorCount = 0;
    /** 上一次 playAt 是不是用户主动点的（true=用户点的，播不了要报错；false=自动续播，可跳过） */
    private boolean lastPickUser = true;
    private Listener listener;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Runnable ticker;

    /** 定时停止：到点的时刻（elapsedRealtime 基准），0 = 没设 */
    private long sleepAt = 0;
    private Runnable sleepRun;

    @Override
    public void onCreate() {
        playMode = getSharedPreferences("player", MODE_PRIVATE).getInt("mode", 0);
        if (playMode < 0 || playMode > 2) playMode = 0;
        super.onCreate();
        INSTANCE = this;
        mp = new MediaPlayer();
        // 锁屏/息屏后 CPU 休眠会让 MediaPlayer 卡住，LOCAL 模式让系统在这段时间里
        // 不深度休眠（前台服务 + 常驻通知本身也要求我们尽量别被回收）
        try {
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        } catch (Throwable ignore) {
        }
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        mp.setOnPreparedListener(this);
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);

        session = new MediaSession(this, "MusicBox");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                if (!isPlaying()) toggle();
            }

            @Override
            public void onPause() {
                if (isPlaying()) toggle();
            }

            @Override
            public void onSkipToNext() {
                next();
            }

            @Override
            public void onSkipToPrevious() {
                prev();
            }

            @Override
            public void onSeekTo(long pos) {
                seekTo((int) pos);
            }
        });
        session.setActive(true);

        createChannel();
        startForeground(NOTI_ID, buildNotification("准备就绪", false));
        ticker = new Runnable() {
            @Override
            public void run() {
                if (prepared && mp != null && listener != null) {
                    try {
                        listener.onProgress(mp.getCurrentPosition(), mp.getDuration());
                    } catch (Exception ignore) {
                    }
                }
                h.postDelayed(this, 500);
            }
        };
        h.postDelayed(ticker, 500);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACT_PREV.equals(a)) prev();
        else if (ACT_TOGGLE.equals(a)) toggle();
        else if (ACT_NEXT.equals(a)) next();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(ticker);
        if (eq != null) {
            try {
                eq.release();
            } catch (Exception ignore) {
            }
            eq = null;
        }
        if (session != null) {
            try {
                session.setActive(false);
                session.release();
            } catch (Exception ignore) {
            }
            session = null;
        }
        if (mp != null) {
            try {
                mp.release();
            } catch (Exception ignore) {
            }
            mp = null;
        }
        INSTANCE = null;
        super.onDestroy();
    }

    // ---------------- 对外 ----------------

    /**
     * 定时停止播放。minutes 分钟之后自动暂停；传 <=0 等于取消。
     * 计时器挂在 Service 上而不是 Activity 上——这样退出界面、熄屏都不会丢，
     * 只要播放服务还活着，到点就会停。
     */
    public void setSleepTimer(int minutes) {
        cancelSleepTimer();
        if (minutes <= 0) return;
        final long delay = minutes * 60000L;
        sleepAt = SystemClock.elapsedRealtime() + delay;
        sleepRun = new Runnable() {
            @Override
            public void run() {
                sleepAt = 0;
                sleepRun = null;
                try {
                    if (mp != null && prepared && mp.isPlaying()) {
                        mp.pause();
                        updateNoti(currentTrack(), false);
                        if (listener != null) listener.onStateChanged(false);
                        pushState(false);
                    }
                } catch (Throwable ignore) {
                }
            }
        };
        h.postDelayed(sleepRun, delay);
    }

    /** 取消定时停止（没设过也无副作用） */
    public void cancelSleepTimer() {
        if (sleepRun != null) {
            h.removeCallbacks(sleepRun);
            sleepRun = null;
        }
        sleepAt = 0;
    }

    /** 距自动停止还剩多少毫秒；<=0 表示没设或已到点 */
    public long sleepRemainMs() {
        if (sleepAt <= 0) return 0;
        long r = sleepAt - SystemClock.elapsedRealtime();
        return r > 0 ? r : 0;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /**
     * 换队列。
     * 关键：队列内容可能变（加歌、删歌、歌单替换、重扫曲库），而 cur 是个裸下标。
     * 以前只 clear+addAll，cur 原样留着 —— 队列一旦增删，cur 就指到别的歌上，
     * 之后按「下一首」或者播完自动续播，出来的就是另一首歌。
     * 现在按曲目身份（key）重新定位，找不到才退回旧下标。
     */
    public void setPlaylist(List<Track> tracks) {
        String keep = null;
        if (cur >= 0 && cur < list.size()) keep = list.get(cur).key();
        list.clear();
        if (tracks != null) list.addAll(tracks);
        int nc = -1;
        if (keep != null) {
            for (int i = 0; i < list.size(); i++) {
                if (keep.equals(list.get(i).key())) {
                    nc = i;
                    break;
                }
            }
        }
        if (nc < 0) {
            // 当前那首不在新队列里了（比如歌单被替换）：仍指到区间内，别让下标越界
            if (cur >= 0 && cur < list.size()) nc = cur;
        }
        cur = nc;
        // 随机播放的顺序表要跟新队列对齐，并把当前歌放到队首
        try {
            Core.rebuildOrder(cur);
        } catch (Throwable ignore) {
        }
    }

    public int currentIndex() {
        return cur;
    }

    public Track currentTrack() {
        if (cur >= 0 && cur < list.size()) return list.get(cur);
        return null;
    }

    public boolean isPlaying() {
        try {
            return mp != null && prepared && mp.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public int positionMs() {
        try {
            return (mp != null && prepared) ? mp.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public int durationMs() {
        try {
            return (mp != null && prepared) ? mp.getDuration() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 用户点的歌。播不了要停下来报错，绝不偷偷换一首。 */
    public void playAt(int idx) {
        playAt(idx, false);
    }

    /** 自动续播（播完接下一首、出错跳过）。播不了可以往后跳。 */
    public void playAtAuto(int idx) {
        playAt(idx, true);
    }

    private void playAt(int idx, boolean auto) {
        if (idx < 0 || idx >= list.size() || mp == null) return;
        cur = idx;
        Track t = list.get(idx);
        pendingPlay = true;
        prepared = false;
        lastPickUser = !auto;
        playLog((auto ? "AUTO " : "PICK ") + idx + " | " + t.title + " | " + t.path);
        try {
            mp.reset();
            String path = t.path == null ? "" : t.path;
            // 转换/在线解析产出的曲目存的是 MediaStore 的 content:// URI，
            // setDataSource(String) 会把它当文件名直接报 "IllegalArgumentException"，
            // 所以带 scheme 的必须走 Uri 重载。
            if (path.startsWith("content://")) {
                mp.setDataSource(this, android.net.Uri.parse(path));
            } else if (path.startsWith("file://")) {
                mp.setDataSource(this, android.net.Uri.parse(path));
            } else {
                mp.setDataSource(path);
            }
            mp.prepareAsync();
        } catch (Exception e) {
            String why = e.getMessage() == null ? e.toString() : e.getMessage();
            if (auto) {
                skipToNext();
            } else {
                failStop(t, why);
            }
            return;
        }
        if (listener != null) listener.onTrackChanged(idx, t);
        updateNoti(t, true);
        pushState(true);
    }

    /** 停下来，并把「为什么播不了」交给界面显示 */
    private void failStop(Track t, String why) {
        prepared = false;
        pendingPlay = false;
        try {
            if (mp != null) mp.reset();
        } catch (Exception ignore) {
        }
        playLog("FAIL | " + (t == null ? "?" : t.title) + " | " + why);
        if (listener != null) listener.onPlayError(t, why);
        updateNoti(t, false);
        pushState(false);
    }

    /** 播放诊断日志：点A播B这类问题，看这个文件就能定位 */
    private void playLog(String line) {
        try {
            java.io.File dir = new java.io.File(getExternalFilesDir(null), "logs");
            if (!dir.exists() && !dir.mkdirs()) return;
            java.io.File f = new java.io.File(dir, "play.log");
            if (f.length() > 200 * 1024) f.delete();
            String ts = new java.text.SimpleDateFormat("MM-dd HH:mm:ss",
                    java.util.Locale.US).format(new java.util.Date());
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(ts + " " + line.replace('\n', ' ') + "\n");
            w.close();
        } catch (Throwable ignore) {
        }
    }

    public void toggle() {
        if (mp == null) return;
        if (!prepared) {
            // 播不了停下之后，用户再按播放键 = 重试当前这首歌
            if (cur < 0 && !list.isEmpty()) playAt(0);
            else if (cur >= 0 && cur < list.size()) playAt(cur);
            return;
        }
        try {
            if (mp.isPlaying()) {
                mp.pause();
                updateNoti(currentTrack(), false);
                if (listener != null) listener.onStateChanged(false);
                pushState(false);
            } else {
                mp.start();
                updateNoti(currentTrack(), true);
                if (listener != null) listener.onStateChanged(true);
                pushState(true);
            }
        } catch (Exception ignore) {
        }
    }

    /** 当前播放模式 0/1/2 */
    public int playMode() {
        return playMode;
    }

    /**
     * 切播放模式。带持久化：关掉 App 再开还是这个模式。
     * Rust 侧 repeat: 0=播到底停 1=列表循环 2=单曲循环；shuffle 单独一个开关。
     * 所以「随机播放」= repeat 1 + shuffle on。
     */
    public void setPlayMode(int mode) {
        playMode = Math.max(0, Math.min(2, mode));
        try {
            Core.setShuffle(playMode == 2, cur);
            Core.setRepeat(playMode == 1 ? 2 : 1);
        } catch (Throwable ignore) {
        }
        getSharedPreferences("player", MODE_PRIVATE)
                .edit().putInt("mode", playMode).apply();
    }

    public void next() {
        int n = Core.nextIndex(cur, false);
        if (n >= 0) playAt(n);
    }

    public void prev() {
        int n = Core.prevIndex(cur);
        if (n >= 0) playAt(n);
    }

    public void seekTo(int ms) {
        if (mp != null && prepared) {
            try {
                mp.seekTo(ms);
            } catch (Exception ignore) {
            }
        }
    }

    private void skipToNext() {
        errorCount++;
        if (errorCount > 12) {
            errorCount = 0;
            updateNoti(currentTrack(), false);
            if (listener != null) listener.onStateChanged(false);
            pushState(false);
            return;
        }
        int n = Core.nextIndex(cur, true);
        if (n >= 0 && n != cur) {
            playAtAuto(n);
        } else if (list.size() > 1) {
            playAtAuto((cur + 1) % list.size());
        }
    }

    // ---------------- 音效 ----------------

    /** 有没有真正生效（有些机型系统不给开均衡器） */
    public boolean eqAvailable() {
        try {
            ensureEq();
            return eq != null && eq.getNumberOfBands() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public int eqPreset() {
        return eqPreset;
    }

    public void setEqPreset(int idx) {
        eqPreset = (idx < 0 || idx >= EQ_NAMES.length) ? 0 : idx;
        applyEq();
    }

    private void ensureEq() {
        if (eq != null || mp == null) return;
        try {
            eq = new Equalizer(0, mp.getAudioSessionId());
            eq.setEnabled(true);
            applyEq();
        } catch (Exception e) {
            eq = null;
        }
    }

    private void applyEq() {
        if (eq == null) return;
        try {
            int bands = eq.getNumberOfBands();
            if (bands <= 0) return;
            short[] range = eq.getBandLevelRange();
            short lo = range[0];
            short hi = range[1];
            for (int i = 0; i < bands; i++) {
                // 把预设的 5 个点线性映射到实际频段数（多数机型正好 5 段）
                int src = (bands == 5) ? i
                        : Math.min(EQ_GAIN[eqPreset].length - 1,
                        Math.round(i * (EQ_GAIN[eqPreset].length - 1) / (float) (bands - 1)));
                short v = EQ_GAIN[eqPreset][src];
                if (v < lo) v = lo;
                if (v > hi) v = hi;
                eq.setBandLevel((short) i, v);
            }
            eq.setEnabled(eqPreset != 0);
        } catch (Exception ignore) {
        }
    }

    /** 每个频段的中心频率（Hz），详情面板要显示 */
    public int[] eqBandFreqs() {
        try {
            ensureEq();
            if (eq == null) return new int[0];
            int n = eq.getNumberOfBands();
            int[] f = new int[n];
            for (int i = 0; i < n; i++) {
                f[i] = eq.getCenterFreq((short) i) / 1000;
            }
            return f;
        } catch (Exception e) {
            return new int[0];
        }
    }

    /** MediaPlayer 错误码翻译成人话 */
    private static String errText(int what, int extra) {
        if (what == MediaPlayer.MEDIA_ERROR_SERVER_DIED) {
            return "系统和解码器断了（可以再点一次试试）";
        }
        switch (extra) {
            case -1004:
                return "文件读不出来：可能已被删除、改名，或者所在目录没有读取权限";
            case -1007:
                return "格式解不了：这个文件可能不是真正的音频（有些平台下载的加密格式会这样）";
            case -110:
                return "解码超时：网络太慢或文件太大";
            case -1003:
                return "地址打不开：在线歌曲的地址可能已经过期了";
            case -1010:
                return "不支持这种封装格式";
            case -2147483648:
                return "解码器内部出错";
            default:
                return "播放器报错（错误码 " + extra + "）";
        }
    }

    // ---------------- MediaPlayer 回调 ----------------

    @Override
    public void onPrepared(MediaPlayer m) {
        prepared = true;
        errorCount = 0;
        if (pendingPlay) {
            try {
                m.start();
            } catch (Exception ignore) {
            }
        }
        ensureEq();
        if (listener != null) listener.onStateChanged(isPlaying());
        updateNoti(currentTrack(), isPlaying());
        pushState(isPlaying());
    }

    @Override
    public void onCompletion(MediaPlayer m) {
        if (playMode == 1) {
            // 单曲循环：原地重放，不走 nextIndex
            playAtAuto(cur);
            return;
        }
        int n = Core.nextIndex(cur, true);
        if (n >= 0) {
            playAtAuto(n);
        } else {
            updateNoti(currentTrack(), false);
            if (listener != null) listener.onStateChanged(false);
            pushState(false);
        }
    }

    @Override
    public boolean onError(MediaPlayer m, int what, int extra) {
        Track t = currentTrack();
        playLog("ERROR what=" + what + " extra=" + extra
                + " user=" + lastPickUser + " | " + (t == null ? "?" : t.title));
        if (lastPickUser) {
            // 用户点的这首坏了：停下来告诉他，不能换成别的歌糊弄过去
            failStop(t, errText(what, extra));
        } else {
            skipToNext();
        }
        return true;
    }

    // ---------------- 通知 ----------------

    private void createChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CH_ID, "播放控制",
                NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private PendingIntent actionPi(String action, int code) {
        Intent i = new Intent(this, PlayerService.class);
        i.setAction(action);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildNotification(String title, boolean playing) {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Action prevA = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_prev),
                "上一首", actionPi(ACT_PREV, 11)).build();
        Notification.Action playA = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this,
                        playing ? R.drawable.ic_pause : R.drawable.ic_play),
                playing ? "暂停" : "播放", actionPi(ACT_TOGGLE, 12)).build();
        Notification.Action nextA = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_next),
                "下一首", actionPi(ACT_NEXT, 13)).build();

        Notification.Builder b = new Notification.Builder(this, CH_ID)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText(playing ? "正在播放" : "已暂停")
                .setContentIntent(pi)
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(prevA)
                .addAction(playA)
                .addAction(nextA);

        if (session != null) {
            b.setStyle(new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
        return b.build();
    }

    private void updateNoti(Track t, boolean playing) {
        String title = t == null ? "准备就绪" : t.display();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTI_ID, buildNotification(title, playing));
    }

    /** 把播放状态同步给系统：锁屏、蓝牙、车机都看这个 */
    private void pushState(boolean playing) {
        if (session == null) return;
        try {
            PlaybackState.Builder b = new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY
                            | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT
                            | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                            | PlaybackState.ACTION_SEEK_TO);
            b.setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                    positionMs(), 1.0f);
            session.setPlaybackState(b.build());
            Track t = currentTrack();
            if (t != null) {
                android.media.MediaMetadata.Builder m = new android.media.MediaMetadata.Builder()
                        .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, t.title)
                        .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, t.artist)
                        .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, durationMs());
                session.setMetadata(m.build());
            }
        } catch (Exception ignore) {
        }
    }
}
