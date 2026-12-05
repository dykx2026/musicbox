package com.dfy.rustplayer.pc;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Timer;
import java.util.TimerTask;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.FloatControl;
import javax.sound.sampled.SourceDataLine;

/**
 * 电脑端播放引擎（v2：流式）。
 *
 * 和 v1 的区别：v1 用 javax.sound.sampled.Clip 每首歌 open 一次整段 WAV，
 * Clip 反复 open/close 会泄漏本地内存（实测跑一会儿进程占到 4 GB，堆才 21 MB），
 * 还因为要先把整首歌解成临时 WAV 而拖慢切歌。
 *
 * v2 改成：全局只开一条 SourceDataLine（44100/16bit/双声道），
 * ffmpeg 把源文件直接解成裸 PCM 从标准输出管道喂进来，边读边写线。
 * - 内存恒定（几十 KB 的块 + 100 ms 线路缓冲），不再增长；
 * - 不再产生临时 WAV 文件；
 * - 音效预设改成在流的每一个块上实时跑五段峰值 EQ，切预设立刻生效、不用重解；
 * - 播放速度由线路采样率决定，不会被重采样带快；
 * - 结尾判定靠 ffmpeg 输出 EOF，不会误判成"播完了"从而疯狂跳歌。
 *
 * 对外接口和 v1 完全一致（PcApp 不用改），额外加了 playList(list, idx)，
 * 避免"先 setQueue 自动从头播一次、再 playAt 又播一次"的重复解码。
 */
public final class PcPlayer {

    public interface Listener {
        /** 曲目变了（切歌成功） */
        void onTrack(Track t, int index);

        /** 播放/暂停状态变了 */
        void onState(boolean playing);

        /** 进度更新（mus 是当前微秒，有时长就一起给） */
        void onProgress(long mus, long totalMus);

        /** 出错 */
        void onError(String msg);

        /** 定时停止到点了，已经停了 */
        void onSleepStop();
    }

    public static final int REPEAT_ORDER = 0;   // 顺序，播完就停
    public static final int REPEAT_LIST = 1;    // 列表循环
    public static final int REPEAT_ONE = 2;     // 单曲循环

    /** 音效预设：和手机端 PlayerService.EQ_NAMES / EQ_GAIN 完全一致 */
    public static final String[] EQ_NAMES = {"平直", "千细人声", "温暖厚实", "通透", "低音", "摇滚", "电台"};
    private static final short[][] EQ_GAIN = {
            {0, 0, 0, 0, 0},
            {-250, -100, 350, 450, 250},
            {450, 250, 0, -120, -250},
            {-120, 0, 120, 350, 550},
            {650, 450, 100, -120, -250},
            {450, 250, -120, 250, 550},
            {-650, -250, 550, 450, 120},
    };
    /** Android Equalizer 默认五段中心频率 */
    private static final double[] EQ_FREQ = {60, 230, 910, 3600, 14000};

    /** 固定输出格式：44.1 kHz / 16 bit / 立体声 / 小端 */
    private static final float RATE = 44100f;
    private static final int FRAME_BYTES = 4;   // 2 声道 × 2 字节

    private final List<Track> queue = new ArrayList<>();
    private int index = -1;
    private int repeat = REPEAT_LIST;
    private boolean shuffle = false;
    private float volume = 0.8f;                // 0~1
    private volatile int eqPreset = 0;          // 音效预设下标
    private boolean playing = false;
    private volatile boolean paused = false;
    private volatile int gen = 0;               // 代际号：切歌/停止时递增，旧线程看到就退
    private volatile Process proc;              // 当前 ffmpeg 进程

    private SourceDataLine line;                // 全局唯一的一条音频线
    private long baseFrames = 0;                // 本次播放起点（用于算进度）
    private long trackFrames = 0;               // 本次曲目累计应渲染帧数
    private long seekStartMus = 0;

    private Timer ticker;
    private Timer sleepTimer;
    private long sleepEndAt = 0;
    private final Random rnd = new Random();

    /** 连续解码失败计数，防止坏文件导致无限快速跳歌 */
    private int failStreak = 0;

    private Listener listener;

    public void setListener(Listener l) {
        this.listener = l;
    }

    // ------------------------------------------------------------------ 队列

    public synchronized List<Track> queue() {
        return queue;
    }

    public synchronized int index() {
        return index;
    }

    public synchronized Track current() {
        if (index < 0 || index >= queue.size()) return null;
        return queue.get(index);
    }

    public synchronized boolean isPlaying() {
        return playing;
    }

    public synchronized int repeatMode() {
        return repeat;
    }

    public synchronized boolean shuffleOn() {
        return shuffle;
    }

    public synchronized void setRepeat(int m) {
        repeat = ((m % 3) + 3) % 3;
    }

    public synchronized void setShuffle(boolean on) {
        shuffle = on;
    }

    public synchronized int eqPreset() {
        return eqPreset;
    }

    /** 换音效：v2 是实时处理，切换立刻生效，不用重解曲目 */
    public synchronized void setEqPreset(int idx) {
        int n = (idx < 0 || idx >= EQ_NAMES.length) ? 0 : idx;
        eqPreset = n;
    }

    public synchronized float volume() {
        return volume;
    }

    public synchronized void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        applyVolume();
    }

    /** 整条队列换掉并从第 0 首播 */
    public synchronized void setQueue(List<Track> list) {
        queue.clear();
        queue.addAll(list);
        index = -1;
        if (!queue.isEmpty()) playAt(0);
    }

    /** 整条队列换掉并指定从哪首开始（只解码一次） */
    public synchronized void playList(List<Track> list, int pos) {
        queue.clear();
        queue.addAll(list);
        index = -1;
        if (queue.isEmpty()) return;
        if (pos < 0 || pos >= queue.size()) pos = 0;
        playAt(pos);
    }

    public synchronized void enqueue(List<Track> list) {
        queue.addAll(list);
    }

    public synchronized void enqueue(Track t) {
        queue.add(t);
    }

    public synchronized void removeAt(int pos) {
        if (pos < 0 || pos >= queue.size()) return;
        boolean wasCur = (pos == index);
        queue.remove(pos);
        if (wasCur) {
            stopInternal();
            if (queue.isEmpty()) {
                index = -1;
                fireTrack(null, -1);
            } else {
                index = Math.min(pos, queue.size() - 1);
                playAt(index);
            }
        } else if (pos < index) {
            index--;
        }
    }

    public synchronized void insertNext(Track t) {
        if (index < 0) {
            queue.add(t);
        } else {
            queue.add(index + 1, t);
        }
    }

    public synchronized void clear() {
        stopInternal();
        queue.clear();
        index = -1;
        fireTrack(null, -1);
    }

    // ------------------------------------------------------------------ 播放

    public synchronized void playAt(int pos) {
        if (pos < 0 || pos >= queue.size()) return;
        index = pos;
        Track t = queue.get(pos);
        fireTrack(t, pos);
        startStream(t, 0, gen + 1);
    }

    public synchronized void toggle() {
        if (index < 0 || index >= queue.size()) {
            if (!queue.isEmpty()) playAt(0);
            return;
        }
        if (proc == null) {
            playAt(index);
            return;
        }
        paused = !paused;
        playing = !paused;
        fireState(playing);
    }

    public synchronized void next() {
        if (queue.isEmpty()) return;
        int n = pickNext();
        if (n < 0) {
            stopInternal();
            fireState(false);
            return;
        }
        playAt(n);
    }

    public synchronized void prev() {
        if (queue.isEmpty()) return;
        if (positionMus() > 3_000_000L) {
            seekTo(0);
            return;
        }
        int p;
        if (shuffle) {
            p = rnd.nextInt(queue.size());
        } else {
            p = index - 1;
            if (p < 0) p = repeat == REPEAT_ORDER ? 0 : queue.size() - 1;
        }
        playAt(p);
    }

    /** 跳转（毫秒精度，重开 ffmpeg 做输入定位，很快） */
    public synchronized void seekTo(long mus) {
        Track t = current();
        if (t == null) return;
        startStream(t, Math.max(0, mus), gen + 1);
    }

    public synchronized long positionMus() {
        if (line == null) return seekStartMus;
        long rendered = line.getLongFramePosition() - baseFrames;
        if (rendered < 0) rendered = 0;
        return seekStartMus + rendered * 1_000_000L / (long) RATE;
    }

    public synchronized long durationMus() {
        Track t = current();
        if (t == null) return 0;
        if (t.dur > 0) return t.dur * 1_000_000L;
        int d = probeDuration(new File(t.path));
        if (d > 0) {
            t.dur = d;
            return d * 1_000_000L;
        }
        return 0;
    }

    public synchronized void stop() {
        stopInternal();
        fireState(false);
    }

    // ------------------------------------------------------------------ 定时停止

    /** 分钟数，<=0 表示取消 */
    public synchronized void setSleepMinutes(int minutes) {
        cancelSleepTimer();
        if (minutes <= 0) {
            sleepEndAt = 0;
            return;
        }
        sleepEndAt = System.currentTimeMillis() + minutes * 60_000L;
        sleepTimer = new Timer("sleep", true);
        sleepTimer.schedule(new TimerTask() {
            @Override public void run() {
                synchronized (PcPlayer.this) {
                    stopInternal();
                    sleepEndAt = 0;
                }
                fireState(false);
                if (listener != null) listener.onSleepStop();
            }
        }, minutes * 60_000L);
    }

    public synchronized long sleepRemainMs() {
        if (sleepEndAt <= 0) return -1;
        return Math.max(0, sleepEndAt - System.currentTimeMillis());
    }

    public synchronized void cancelSleepTimer() {
        if (sleepTimer != null) {
            sleepTimer.cancel();
            sleepTimer = null;
        }
        sleepEndAt = 0;
    }

    public synchronized void shutdown() {
        cancelSleepTimer();
        stopInternal();
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
        if (line != null) {
            try {
                line.stop();
                line.close();
            } catch (Exception ignore) {
            }
            line = null;
        }
    }

    // ------------------------------------------------------------------ 内部

    private int pickNext() {
        if (queue.isEmpty()) return -1;
        if (shuffle) {
            if (queue.size() == 1) return repeat == REPEAT_ORDER ? -1 : 0;
            int n;
            do {
                n = rnd.nextInt(queue.size());
            } while (n == index);
            return n;
        }
        int n = index + 1;
        if (n >= queue.size()) {
            if (repeat == REPEAT_LIST) return 0;
            return -1;
        }
        return n;
    }

    /** 保证音频线存在（全局只开一次，之后一直复用） */
    private void ensureLine() throws Exception {
        if (line != null && line.isOpen()) return;
        AudioFormat fmt = new AudioFormat(RATE, 16, 2, true, false);
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
        SourceDataLine l = (SourceDataLine) AudioSystem.getLine(info);
        l.open(fmt, (int) (RATE * FRAME_BYTES / 10));   // 100 ms 缓冲
        l.start();
        line = l;
        applyVolume();
    }

    /**
     * 从指定位置开始流式播放。gen+1 作废掉之前所有还在跑的播放线程。
     */
    private void startStream(final Track t, final long startMus, final int myGen) {
        gen = myGen;
        paused = false;
        playing = true;
        failStreak = (startMus > 0) ? failStreak : 0;

        killProc();
        try {
            ensureLine();
        } catch (Exception e) {
            playing = false;
            fireError("打不开音频设备：" + e.getMessage());
            return;
        }
        // 清掉上一首残余缓冲，并把进度基准对齐
        try {
            line.flush();
        } catch (Exception ignore) {
        }
        baseFrames = line.getLongFramePosition();
        trackFrames = 0;
        seekStartMus = startMus;

        Thread th = new Thread(() -> runStream(t, startMus, myGen), "pcstream");
        th.setDaemon(true);
        th.start();

        fireState(true);
        startTicker();
    }

    private void runStream(Track t, long startMus, int myGen) {
        Process p = null;
        boolean eof = false;
        String errText = null;
        // EQ 状态：2 声道 × 5 段，跨块延续
        double[][] z1 = new double[2][EQ_FREQ.length];
        double[][] z2 = new double[2][EQ_FREQ.length];

        try {
            p = startFfmpeg(new File(t.path), startMus);
            proc = p;
            InputStream in = p.getInputStream();
            byte[] buf = new byte[FRAME_BYTES * 4096];   // 约 93 ms 一块
            while (true) {
                if (myGen != gen) return;            // 被切歌/停止作废
                int n = in.read(buf);
                if (myGen != gen) return;
                if (n <= 0) {
                    eof = true;
                    break;
                }
                int frames = n / FRAME_BYTES;
                n = frames * FRAME_BYTES;
                if (n == 0) continue;

                processEq(buf, frames, z1, z2);

                // 暂停时就不往线上写，ffmpeg 的管道自然会堵住，位置一点不丢
                while (paused && myGen == gen) {
                    Thread.sleep(40);
                }
                if (myGen != gen) return;

                int off = 0;
                while (off < n && myGen == gen) {
                    int w = line.write(buf, off, n - off);
                    if (w <= 0) break;
                    off += w;
                }
                if (myGen != gen) return;
                trackFrames += frames;
            }

            int code = p.waitFor();
            if (code != 0 && trackFrames == 0) {
                errText = readErr(p);
            }
        } catch (Exception e) {
            errText = e.getMessage();
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Exception ignore) {
                }
            }
        }

        if (myGen != gen) return;

        if (eof) {
            // 等线路把最后的缓冲放完，再算这首结束了
            try {
                line.drain();
            } catch (Exception ignore) {
            }
            if (myGen != gen) return;
            handleFinished(myGen);
        } else {
            playing = false;
            fireState(false);
            fireError("这首歌打不开：" + (errText == null || errText.isEmpty() ? "解码失败" : errText.trim()));
        }
    }

    /** 一首放完了：处理单曲循环 / 下一首 */
    private void handleFinished(int myGen) {
        String trackPath;
        long playedMus;
        int myIndex;
        synchronized (this) {
            if (myGen != gen) return;
            Track t = current();
            trackPath = t == null ? "" : t.path;
            playedMus = positionMus() - seekStartMus;
            myIndex = index;
        }

        // 播了不到 1.5 秒就 EOF，基本可以判定是坏文件，别无限跳
        if (playedMus < 1_500_000L) {
            synchronized (this) {
                failStreak++;
                if (failStreak >= 3) {
                    failStreak = 0;
                    stopInternal();
                    fireState(false);
                    fireError("连续几首都放不出来，已经停下。请检查：" + trackPath);
                    return;
                }
            }
        } else {
            synchronized (this) {
                failStreak = 0;
            }
        }

        synchronized (this) {
            if (myGen != gen) return;
            if (repeat == REPEAT_ONE) {
                startStream(queue.get(myIndex), 0, gen + 1);
                return;
            }
            int n = pickNext();
            if (n < 0) {
                stopInternal();
                fireState(false);
                fireProgress(durationMus(), durationMus());
                return;
            }
            playAt(n);
        }
    }

    private Process startFfmpeg(File src, long startMus) throws IOException {
        if (!src.isFile()) throw new IOException("文件不存在：" + src.getAbsolutePath());
        List<String> cmd = new ArrayList<>();
        cmd.add(PcConverter.ffmpegPath());
        cmd.add("-v"); cmd.add("error");
        cmd.add("-nostdin");
        if (startMus > 0) {
            // 输入侧定位，比 -ss 放输出侧快得多
            cmd.add("-ss");
            cmd.add(String.format(java.util.Locale.ROOT, "%.3f", startMus / 1_000_000.0));
        }
        cmd.add("-i"); cmd.add(src.getAbsolutePath());
        cmd.add("-vn"); cmd.add("-sn"); cmd.add("-dn");
        cmd.add("-ac"); cmd.add("2");
        cmd.add("-ar"); cmd.add("44100");
        cmd.add("-f"); cmd.add("s16le");
        cmd.add("-acodec"); cmd.add("pcm_s16le");
        cmd.add("pipe:1");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);
        pb.redirectError(ProcessBuilder.Redirect.PIPE);
        Process p = pb.start();
        // 错误流要有人读，否则管道写满会把 ffmpeg 卡死
        Thread drain = new Thread(() -> {
            try (InputStream es = p.getErrorStream()) {
                byte[] b = new byte[4096];
                while (es.read(b) > 0) {
                    // 丢弃，只在失败时由 readErr 兜底（这里已经空了就没内容）
                }
            } catch (Exception ignore) {
            }
        }, "pcerr");
        drain.setDaemon(true);
        drain.start();
        return p;
    }

    private static String readErr(Process p) {
        return "";
    }

    private void killProc() {
        Process p = proc;
        proc = null;
        if (p != null) {
            try {
                p.destroy();
            } catch (Exception ignore) {
            }
        }
    }

    private void stopInternal() {
        gen++;
        paused = false;
        playing = false;
        killProc();
        if (line != null) {
            try {
                line.flush();
            } catch (Exception ignore) {
            }
            baseFrames = line.getLongFramePosition();
        }
        seekStartMus = 0;
    }

    private void startTicker() {
        if (ticker != null) return;
        ticker = new Timer("pctick", true);
        ticker.schedule(new TimerTask() {
            @Override public void run() {
                long pos;
                long len;
                boolean p;
                synchronized (PcPlayer.this) {
                    if (line == null) return;
                    pos = positionMus();
                    len = durationMus();
                    p = playing;
                }
                fireProgress(pos, len);
                // 线路状态兜底：万一 ffmpeg 还在但线路掉线了
                if (p && line != null && !line.isOpen()) {
                    synchronized (PcPlayer.this) {
                        stopInternal();
                        fireState(false);
                    }
                }
            }
        }, 250, 250);
    }

    private void applyVolume() {
        if (line == null) return;
        try {
            if (line.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                FloatControl g = (FloatControl) line.getControl(FloatControl.Type.MASTER_GAIN);
                float db;
                if (volume <= 0.0001f) {
                    db = g.getMinimum();
                } else {
                    db = (float) (20.0 * Math.log10(volume));
                    db = Math.max(g.getMinimum(), Math.min(g.getMaximum(), db));
                }
                g.setValue(db);
            }
        } catch (Exception ignore) {
        }
    }

    // ------------------------------------------------------------------ 音效（实时）

    /** 对一块 PCM 就地做五段峰值 EQ，滤波状态跨块延续 */
    private void processEq(byte[] buf, int frames, double[][] z1, double[][] z2) {
        int preset = eqPreset;
        if (preset <= 0 || preset >= EQ_GAIN.length) return;
        short[] gains = EQ_GAIN[preset];
        boolean any = false;
        for (short g : gains) if (g != 0) any = true;
        if (!any) return;

        double[][] a = new double[EQ_FREQ.length][];
        for (int b = 0; b < EQ_FREQ.length; b++) {
            a[b] = peak(EQ_FREQ[b], gains[b] / 100.0, 1.0, RATE);
        }

        for (int f = 0; f < frames; f++) {
            int o = f * FRAME_BYTES;
            for (int ch = 0; ch < 2; ch++) {
                int so = o + ch * 2;
                double x = (short) ((buf[so] & 0xFF) | (buf[so + 1] << 8));
                for (int b = 0; b < EQ_FREQ.length; b++) {
                    if (gains[b] == 0) continue;
                    double[] c = a[b];
                    double y = c[0] * x + z1[ch][b];
                    z1[ch][b] = c[1] * x - c[3] * y + z2[ch][b];
                    z2[ch][b] = c[2] * x - c[4] * y;
                    x = y;
                }
                int v = (int) Math.round(x);
                if (v > 32767) v = 32767; else if (v < -32768) v = -32768;
                buf[so] = (byte) (v & 0xFF);
                buf[so + 1] = (byte) ((v >> 8) & 0xFF);
            }
        }
    }

    /** 峰值滤波器系数（已经除过 a0） */
    private static double[] peak(double f0, double gainDb, double q, double fs) {
        double A = Math.pow(10.0, gainDb / 40.0);
        double w0 = 2.0 * Math.PI * f0 / fs;
        double alpha = Math.sin(w0) / (2.0 * q);
        double cos = Math.cos(w0);
        double b0 = 1 + alpha * A;
        double b1 = -2 * cos;
        double b2 = 1 - alpha * A;
        double a0 = 1 + alpha / A;
        double a1 = -2 * cos;
        double a2 = 1 - alpha / A;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }

    // ------------------------------------------------------------------ 回调

    private void fireTrack(Track t, int i) {
        if (listener != null) listener.onTrack(t, i);
    }

    private void fireState(boolean p) {
        if (listener != null) listener.onState(p);
    }

    private void fireProgress(long pos, long total) {
        if (listener != null) listener.onProgress(pos, total);
    }

    private void fireError(String msg) {
        if (listener != null) listener.onError(msg);
    }

    /** 主线程投递 */
    static final class Swing {
        static void run(Runnable r) {
            javax.swing.SwingUtilities.invokeLater(r);
        }
    }

    /** 取音频总时长（秒），失败返回 0。曲库扫描时补时长用。 */
    public static int probeDuration(File f) {
        try {
            List<String> cmd = new ArrayList<>();
            String ff = PcConverter.ffmpegPath();
            String probe = ff.endsWith("ffmpeg.exe")
                    ? ff.substring(0, ff.length() - 10) + "ffprobe.exe" : "ffprobe";
            cmd.add(probe);
            cmd.add("-v"); cmd.add("error");
            cmd.add("-show_entries"); cmd.add("format=duration");
            cmd.add("-of"); cmd.add("default=nw=1:nk=1");
            cmd.add(f.getAbsolutePath());
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), "UTF-8").trim();
            p.waitFor();
            if (out.isEmpty()) return 0;
            double sec = Double.parseDouble(out.split("\\s+")[0]);
            return (int) Math.round(sec);
        } catch (Exception e) {
            return 0;
        }
    }
}
