package com.dfy.rustplayer.pc;

import com.dfy.rustplayer.Core;
import com.dfy.rustplayer.Id3;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.sound.sampled.AudioFormat;

import de.sciss.jump3r.lowlevel.LameEncoder;
import de.sciss.jump3r.mp3.Lame;

/**
 * 电脑版音轨提取：把安卓 App 里 Converter.java 的那套流程搬过来。
 *
 * 原来的分工：解码 = Android MediaCodec，编码 = jump3r(LAME) / MediaCodec(AAC) / 手写 RIFF。
 * 电脑上没有 MediaCodec，于是「解码 + 非 MP3 编码」交给 ffmpeg，其余沿用原实现：
 *   - MP3 编码          → jump3r（和手机版完全一致，同为 160k / joint stereo）
 *   - 封面 ID3v2.3 APIC → 直接复用 app 里的 Id3.java（一个字节都没改）
 *   - 降噪              → 直接调同一个 Rust 核心（Core.fxCreate/fxProcess），参数不变
 */
public final class PcConverter {

    // ------------------------------------------------------------------ 格式

    public static final String FMT_MP3 = "mp3";
    public static final String FMT_M4A = "m4a";
    public static final String FMT_AAC = "aac";
    public static final String FMT_WAV = "wav";
    public static final String FMT_FLAC = "flac";
    public static final String FMT_OGG = "ogg";

    public static final String[] FORMATS = {FMT_MP3, FMT_M4A, FMT_AAC, FMT_WAV, FMT_FLAC, FMT_OGG};
    public static final String[] FORMAT_LABEL = {"MP3", "M4A", "AAC", "WAV", "FLAC", "OGG"};
    public static final String[] FORMAT_DESC = {
            "最通用，任何设备都能放。160kbps（单声道 96k），LAME 编码。",
            "苹果/安卓手机默认格式，AAC 192kbps，体积比 MP3 小、音质更好。",
            "AAC 裸流（.aac / ADTS），给别的软件二次处理用，播放器兼容性一般。",
            "不压缩的 PCM，无损、体积巨大（一分钟约 10MB），适合后期处理。",
            "无损压缩，体积约 WAV 的一半，音质和 WAV 完全一样。",
            "Vorbis 有损压缩，留给老设备/特殊播放器。",
    };

    /** 处理方式（顺序和手机版 ConvSetup 的 UI 一致，映射表也一样） */
    public static final String[] MODE_NAME = {"原样", "去噪", "强力去噪", "只留人声", "只留背景"};
    public static final String[] MODE_DESC = {
            "不处理，直接把音轨转成目标格式。",
            "谱减降噪，标准强度。素材本身干净时会自动放过（输出和输入一致），"
                    + "专门对付风扇、空调、电流声这类持续底噪。",
            "门控全部放宽，干净的音乐也会动手削。听不出「去噪」有变化时换这一档——"
                    + "代价是可能带一点「水面感」，安静素材上比标准档明显。",
            "UVR MDX-Net AI 模型分离（UVR5 桌面版同一批权重），只留唱的人声。\n"
                    + "模型：UVR-MDX-NET-Voc_FT。慢一些，但分离干净，不是声道相减那种玩具效果。",
            "同一个 MDX-Net 体系，只留伴奏。模型：UVR-MDX-NET-Inst_HQ_4。\n"
                    + "卡拉OK / 翻唱用，人声残留在混响部分会有少量。",
    };
    /** UI 序号 -> Rust FX 常量。Rust：0=原样 1=人声 2=背景 3=去噪 4=强力去噪 */
    public static final int[] MODE_FX = {0, 3, 4, 1, 2};

    public static String extOf(String fmt) {
        if (FMT_M4A.equals(fmt)) return ".m4a";
        if (FMT_AAC.equals(fmt)) return ".aac";
        if (FMT_WAV.equals(fmt)) return ".wav";
        if (FMT_FLAC.equals(fmt)) return ".flac";
        if (FMT_OGG.equals(fmt)) return ".ogg";
        return ".mp3";
    }

    /** LAME 只认这几种采样率（和手机版 pickRate 一致） */
    private static final int[] OK_RATES = {8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};

    private static int pickRate(int r) {
        if (r == 44100 || r == 48000) return r;
        for (int x : OK_RATES) if (Math.abs(x - r) <= 400) return x;
        return 44100;
    }

    // ------------------------------------------------------------------ 进度

    public interface Progress {
        void on(int pct, String msg);
    }

    public static final class Result {
        public File file;
        public String format;
        /** 源文件是否被删掉了（deleteSource 打开时才有意义） */
        public boolean sourceDeleted = false;
        public long bytes;
        public int rate;
        public int channels;
    }

    public static final class Cancelled extends RuntimeException {
        public Cancelled() { super("已取消"); }
    }

    private static volatile boolean sCancelled = false;

    public static void requestCancel() { sCancelled = true; }

    public static boolean isCancelled() { return sCancelled; }

    private static void checkCancel() { if (sCancelled) throw new Cancelled(); }

    // ------------------------------------------------------------------ 入口

    /**
     * @param in     输入视频/音频
     * @param dir    输出目录
     * @param name   输出主名（不含扩展名），null/空 = 用源文件名
     * @param fmt    目标格式（FORMATS 之一）
     * @param fxMode UI 档位序号（MODE_NAME 的下标）
     * @param cover  JPEG 字节，null = 不写封面（仅 MP3 生效）
     */
    public static Result convert(File in, File dir, String name, String fmt, int fxMode,
                                 byte[] cover, Progress cb) throws Exception {
        return convert(in, dir, name, fmt, fxMode, cover, false, cb);
    }

    /**
     * @param deleteSource 转成功后删掉源视频/音频
     */
    public static Result convert(File in, File dir, String name, String fmt, int fxMode,
                                 byte[] cover, boolean deleteSource, Progress cb) throws Exception {
        if (fmt == null) fmt = FMT_MP3;
        sCancelled = false;

        if (dir == null) dir = in.getParentFile();
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("建不了目录：" + dir);

        // 处理方式的两种实现：
        //   原样 / 去噪 / 强力去噪  → Rust 核心 fx.rs（谱减 + 门控），毫秒级
        //   只留人声 / 只留背景     → UVR MDX-Net 的 ONNX 模型，秒级
        // 前者是 DSP，后者是神经网络，硬塞进同一个 fx 通道只会两头不讨好。
        int mdxKind = -1;
        if (fxMode == 3) mdxKind = PcMdx.VOC;
        else if (fxMode == 4) mdxKind = PcMdx.INST;

        int fx = 0;
        if (mdxKind < 0) {
            if (fxMode >= 0 && fxMode < MODE_FX.length) fx = MODE_FX[fxMode];
            if (fx == 1 || fx == 2) fx = 0;   // 兜底：别让旧映射把 MDX 档送去 DSP
        }
        boolean fxOk = fx != 0;

        String base = (name != null && !name.trim().isEmpty())
                ? sanitize(name.trim()) : sanitize(stripExt(in.getName()));
        if (base.isEmpty()) base = "audio";
        File target = unique(dir, base, extOf(fmt));

        int srcRate = probeRate(in);
        int rate = FMT_MP3.equals(fmt) ? pickRate(srcRate) : srcRate;
        if (rate <= 0) rate = 44100;
        double totalFrames = probeDurationSec(in) * rate;

        if (cb != null) {
            cb.on(0, "开始：" + in.getName() + " → " + target.getName()
                    + (mdxKind >= 0 ? "（AI 分离中）" : fxOk ? "（降噪中）" : ""));
        }

        long handle = 0;
        File mdxTmp = null;
        File srcForEnc = in;
        try {
            if (mdxKind >= 0) {
                mdxTmp = PcMdx.separateToWav(in, mdxKind, new PcMdx.Progress() {
                    @Override
                    public void on(int pct, String msg) {
                        if (cb != null) cb.on(pct, msg);
                    }

                    @Override
                    public boolean cancelled() {
                        return isCancelled();
                    }
                });
                srcForEnc = mdxTmp;
                if (cb != null) cb.on(92, "分离完成，开始编码…");
            }
            if (fxOk) {
                try {
                    handle = Core.fxCreate(fx, 2, rate);
                } catch (Throwable t) {
                    handle = 0;
                    System.err.println("[fx] Rust 核心加载失败: " + t);
                    if (cb != null) cb.on(0, "Rust 降噪核心没加载上，这一首按原样处理（" + t + "）");
                }
            }
            if (FMT_MP3.equals(fmt)) {
                encodeMp3(srcForEnc, target, rate, cover, handle, totalFrames, cb);
            } else {
                encodeOther(srcForEnc, target, fmt, rate, handle, totalFrames, cb);
            }
        } finally {
            if (handle != 0) {
                try { Core.fxFree(handle); } catch (Throwable ignore) { }
            }
            PcMdx.closeQuietly();
            if (mdxTmp != null) {
                try { mdxTmp.delete(); } catch (Throwable ignore) { }
            }
        }

        if (target.length() == 0) {
            target.delete();
            throw new Exception("编码器没有输出任何数据，换一种格式试试");
        }

        Result r = new Result();
        r.file = target;
        r.format = fmt;
        r.bytes = target.length();
        r.rate = rate;
        r.channels = 2;

        // 转完删源：只在输出确实写出来了、且不是同一个文件时才删
        if (deleteSource) {
            try {
                if (!in.getCanonicalPath().equals(target.getCanonicalPath()) && target.length() > 0) {
                    r.sourceDeleted = in.delete();
                }
            } catch (Throwable ignore) {
            }
        }
        if (cb != null) cb.on(100, "完成：" + target.getName());
        return r;
    }

    // ------------------------------------------------------------------ PCM 收集（带降噪）

    /** 把 16bit 小端交错 PCM 转成 float，交给 Rust 核心，再转回 16bit */
    private static final class FxStage {
        final long handle;
        final float[] carry = new float[0];
        final ByteArrayOutputStream pendingFloat = new ByteArrayOutputStream();

        FxStage(long handle) { this.handle = handle; }

        /** 输入一段 16bit PCM，返回处理后的 16bit PCM（长度可能为 0，需要等更多数据） */
        byte[] feed(byte[] pcm, int len) {
            short[] s = new short[len / 2];
            for (int i = 0; i < s.length; i++) {
                s[i] = (short) (((pcm[i * 2] & 0xFF)) | ((pcm[i * 2 + 1] & 0xFF) << 8));
            }
            float[] f = new float[s.length];
            for (int i = 0; i < s.length; i++) f[i] = s[i] / 32768f;

            float[] out;
            try {
                out = Core.fxProcess(handle, f);
            } catch (Throwable t) {
                return pcm == null ? new byte[0] : java.util.Arrays.copyOf(pcm, len);
            }
            if (out == null || out.length == 0) return new byte[0];

            byte[] b = new byte[out.length * 2];
            for (int i = 0; i < out.length; i++) {
                int v = Math.round(out[i] * 32767f);
                if (v > 32767) v = 32767;
                if (v < -32768) v = -32768;
                b[i * 2] = (byte) (v & 0xFF);
                b[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
            }
            return b;
        }

        /** 收尾：把核心内部的残余数据也倒出来 */
        byte[] flush() {
            try {
                float[] out = Core.fxFlush(handle);
                if (out == null || out.length == 0) return new byte[0];
                byte[] b = new byte[out.length * 2];
                for (int i = 0; i < out.length; i++) {
                    int v = Math.round(out[i] * 32767f);
                    if (v > 32767) v = 32767;
                    if (v < -32768) v = -32768;
                    b[i * 2] = (byte) (v & 0xFF);
                    b[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
                }
                return b;
            } catch (Throwable t) {
                return new byte[0];
            }
        }
    }

    // ------------------------------------------------------------------ MP3（jump3r，和手机版同一套）

    private static void encodeMp3(File in, File out, int rate, byte[] cover, long fxHandle,
                                  double totalFrames, Progress cb) throws Exception {
        FxStage fx = fxHandle != 0 ? new FxStage(fxHandle) : null;
        Process dec = startDecode(in, rate);
        try (InputStream pcm = dec.getInputStream();
             FileOutputStream fos = new FileOutputStream(out)) {

            // 封面标签写在文件最前面，后面的 MP3 帧直接接上
            if (cover != null && cover.length > 0 && Id3.looksLikeJpeg(cover)) {
                Id3.writeHeader(fos, cover);
            }

            AudioFormat af = new AudioFormat((float) rate, 16, 2, true, false);
            LameEncoder enc = new LameEncoder(af, 160, LameEncoder.CHANNEL_MODE_JOINT_STEREO,
                    LameEncoder.QUALITY_MIDDLE, false);
            byte[] mp3Buf = new byte[Math.max(4096, enc.getMP3BufferSize())];

            byte[] buf = new byte[16384];
            long framesDone = 0;
            int n;
            while ((n = readFull(pcm, buf)) > 0) {
                checkCancel();
                byte[] use = buf;
                int len = n;
                if (fx != null) {
                    use = fx.feed(buf, n);
                    len = use.length;
                    if (len == 0) { framesDone += n / 4; continue; }
                }
                int m = enc.encodeBuffer(use, 0, len, mp3Buf);
                if (m > 0) fos.write(mp3Buf, 0, m);
                framesDone += n / 4;
                report(cb, framesDone, totalFrames);
            }
            if (fx != null) {
                byte[] tailData = fx.flush();
                if (tailData.length > 0) {
                    int m = enc.encodeBuffer(tailData, 0, tailData.length, mp3Buf);
                    if (m > 0) fos.write(mp3Buf, 0, m);
                }
            }
            int decCode = -1;
            try {
                dec.waitFor();
                decCode = dec.exitValue();
            } catch (Exception ignore) { }
            if (decCode != 0 || framesDone == 0) {
                enc.close();
                fos.close();
                out.delete();
                throw new Exception("这个文件里解不出音频（ffmpeg 退出码 " + decCode
                        + "，可能不是视频/音频，或者音轨是特殊编码）");
            }
            int m = enc.encodeFinish(mp3Buf);
            if (m > 0) fos.write(mp3Buf, 0, m);
            enc.close();
        } finally {
            kill(dec);
        }
    }

    // ------------------------------------------------------------------ 其它格式（ffmpeg 编码）

    private static void encodeOther(File in, File out, String fmt, int rate, long fxHandle,
                                    double totalFrames, Progress cb) throws Exception {
        FxStage fx = fxHandle != 0 ? new FxStage(fxHandle) : null;
        Process dec = startDecode(in, rate);
        Process enc = startEncode(out, fmt, rate);
        boolean ok = false;
        try (InputStream pcm = dec.getInputStream();
             OutputStream pin = new BufferedOutputStream(enc.getOutputStream())) {

            byte[] buf = new byte[16384];
            long framesDone = 0;
            int n;
            while ((n = readFull(pcm, buf)) > 0) {
                checkCancel();
                byte[] use = buf;
                int len = n;
                if (fx != null) {
                    use = fx.feed(buf, n);
                    len = use.length;
                    if (len == 0) { framesDone += n / 4; continue; }
                }
                pin.write(use, 0, len);
                framesDone += n / 4;
                report(cb, framesDone, totalFrames);
            }
            if (fx != null) {
                byte[] tailData = fx.flush();
                if (tailData.length > 0) pin.write(tailData, 0, tailData.length);
            }
            pin.flush();
            ok = true;
        } finally {
            kill(dec);
        }
        // stdin 已关闭，ffmpeg 会正常收尾；把它的输出读干净再判退出码
        String log = drain(enc);
        enc.waitFor();
        if (!ok || enc.exitValue() != 0) {
            throw new Exception("ffmpeg 编码失败：" + tail(log));
        }
    }

    // ------------------------------------------------------------------ ffmpeg 进程

    public static String ffmpegPath() {
        String env = System.getenv("FFMPEG_DIR");
        if (env != null && !env.isEmpty()) {
            File f = new File(env, "ffmpeg.exe");
            if (f.isFile()) return f.getAbsolutePath();
            f = new File(env + "/bin/ffmpeg.exe");
            if (f.isFile()) return f.getAbsolutePath();
        }
        // 便携版：ffmpeg 跟着程序走，就在 exe 同级或它的 bin 里
        try {
            java.io.File self = new java.io.File(
                    PcConverter.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            java.io.File dir = self.isDirectory() ? self : self.getParentFile();
            java.io.File up = dir.getParentFile();
            java.io.File[] cands = {
                    new java.io.File(new java.io.File(up, "bin"), "ffmpeg.exe"),
                    new java.io.File(new java.io.File(dir, "bin"), "ffmpeg.exe"),
                    new java.io.File(up, "ffmpeg.exe"),
                    new java.io.File(dir, "ffmpeg.exe")
            };
            for (java.io.File f : cands) {
                if (f.isFile()) return f.getAbsolutePath();
            }
        } catch (Exception ignore) {
        }
        File local = new File("bin/ffmpeg.exe");
        if (local.isFile()) return local.getAbsolutePath();
        File std = new File("D:/Apps/ffmpeg/bin/ffmpeg.exe");
        if (std.isFile()) return std.getAbsolutePath();
        return "ffmpeg";
    }

    private static String ffprobePath() {
        String p = ffmpegPath();
        if (p.endsWith("ffmpeg.exe")) return p.substring(0, p.length() - 10) + "ffprobe.exe";
        return "ffprobe";
    }

    /** 解码成「目标采样率 + 16bit 小端 + 双声道」PCM，从 stdout 流出来 */
    private static Process startDecode(File in, int rate) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegPath());
        cmd.add("-v"); cmd.add("error");
        cmd.add("-nostdin");
        cmd.add("-i"); cmd.add(in.getAbsolutePath());
        cmd.add("-vn"); cmd.add("-sn"); cmd.add("-dn");
        cmd.add("-ac"); cmd.add("2");
        cmd.add("-ar"); cmd.add(String.valueOf(rate));
        cmd.add("-f"); cmd.add("s16le");
        cmd.add("-acodec"); cmd.add("pcm_s16le");
        cmd.add("-");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);     // 出错信息别把管道塞死
        return pb.start();
    }

    private static Process startEncode(File out, String fmt, int rate) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegPath());
        cmd.add("-v"); cmd.add("error");
        cmd.add("-f"); cmd.add("s16le");
        cmd.add("-ar"); cmd.add(String.valueOf(rate));
        cmd.add("-ac"); cmd.add("2");
        cmd.add("-i"); cmd.add("pipe:0");
        if (FMT_M4A.equals(fmt)) {
            cmd.add("-c:a"); cmd.add("aac");
            cmd.add("-b:a"); cmd.add("192k");
            cmd.add("-movflags"); cmd.add("+faststart");
        } else if (FMT_AAC.equals(fmt)) {
            cmd.add("-c:a"); cmd.add("aac");
            cmd.add("-b:a"); cmd.add("192k");
            cmd.add("-f"); cmd.add("adts");
        } else if (FMT_WAV.equals(fmt)) {
            cmd.add("-c:a"); cmd.add("pcm_s16le");
        } else if (FMT_FLAC.equals(fmt)) {
            cmd.add("-c:a"); cmd.add("flac");
        } else if (FMT_OGG.equals(fmt)) {
            cmd.add("-c:a"); cmd.add("libvorbis");
            cmd.add("-q:a"); cmd.add("6");
        } else {
            cmd.add("-c:a"); cmd.add("aac");
        }
        cmd.add("-y");
        cmd.add(out.getAbsolutePath());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        return pb.start();
    }

    private static int probeRate(File in) {
        String out = probe(in, "stream=sample_rate");
        for (String line : out.split("\n")) {
            String s = line.trim();
            if (s.startsWith("sample_rate=")) {
                try { return Integer.parseInt(s.substring(12).trim()); } catch (Exception ignore) { }
            }
        }
        return 44100;
    }

    private static double probeDurationSec(File in) {
        String out = probe(in, "format=duration");
        for (String line : out.split("\n")) {
            String s = line.trim();
            if (s.startsWith("duration=")) {
                try { return Double.parseDouble(s.substring(9).trim()); } catch (Exception ignore) { }
            }
        }
        return 0;
    }

    private static String probe(File in, String entries) {
        try {
            ProcessBuilder pb = new ProcessBuilder(ffprobePath(),
                    "-v", "error",
                    "-select_streams", "a:0",
                    "-show_entries", entries,
                    "-of", "default=nw=1",
                    in.getAbsolutePath());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            byte[] b = readAll(p.getInputStream());
            p.waitFor();
            return new String(b, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ 小工具

    public static String sanitize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            if ("\\/:*?\"<>|".indexOf(c) >= 0 || c < 32) sb.append('_');
            else sb.append(c);
        }
        String r = sb.toString().trim();
        while (r.endsWith(".")) r = r.substring(0, r.length() - 1);
        return r;
    }

    public static String stripExt(String n) {
        if (n == null) return "";
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    private static File unique(File dir, String base, String ext) {
        File t = new File(dir, base + ext);
        int i = 1;
        while (t.exists()) t = new File(dir, base + "(" + (i++) + ")" + ext);
        return t;
    }

    private static int readFull(InputStream is, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = is.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private static void report(Progress cb, long done, double total) {
        if (cb == null) return;
        int pct = total > 0 ? (int) Math.min(99, done * 100 / total) : 0;
        cb.on(pct, "处理中 " + pct + "%");
    }

    private static String drain(Process p) {
        try {
            return new String(readAll(p.getInputStream()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = is.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    private static String tail(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= 400 ? s : s.substring(s.length() - 400);
    }

    private static void kill(Process p) {
        try { p.destroyForcibly(); } catch (Exception ignore) { }
    }
}
