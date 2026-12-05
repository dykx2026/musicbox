package com.dfy.rustplayer;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import javax.sound.sampled.AudioFormat;

import de.sciss.jump3r.lowlevel.LameEncoder;

/**
 * 音轨提取 / 转码核心。
 *
 *   1. MediaExtractor 找到第一条音轨（mp4/mov/mkv/webm/m4a/aac/mp3/flac/ogg/wav/amr/3gp/ts…）
 *   2. MediaCodec 把音轨解成 PCM
 *   3. （可选）Rust 侧做降噪 / 人声分离
 *   4. 按目标格式编码：MP3(jump3r) / M4A(MediaCodec AAC + MediaMuxer) / AAC(ADTS 裸流) / WAV(裸 PCM)
 *   5. （可选）写封面、删源文件
 *
 * 没有 ffmpeg，没有 native so 解码，全靠系统解码器 + 纯 Java 编码器。
 */
public class Converter {

    public interface Progress {
        void onProgress(int percent, String message);
    }

    // ------------------------------------------------------------------ 输出格式

    public static final String FMT_MP3 = "mp3";
    public static final String FMT_M4A = "m4a";
    public static final String FMT_AAC = "aac";
    public static final String FMT_WAV = "wav";

    public static final String[] FORMATS = {FMT_MP3, FMT_M4A, FMT_AAC, FMT_WAV};
    public static final String[] FORMAT_LABEL = {"MP3", "M4A", "AAC", "WAV"};
    public static final String[] FORMAT_DESC = {
            "兼容性最好，几乎所有设备都能放。",
            "苹果系首选，同码率下音质比 MP3 好，可以带封面之外的信息。",
            "安卓原生格式，体积小，部分老播放器不认。",
            "完全不压缩，音质无损但文件很大（一首歌几十 MB）。"
    };

    public static String extOf(String fmt) {
        if (FMT_M4A.equals(fmt)) return ".m4a";
        if (FMT_AAC.equals(fmt)) return ".aac";
        if (FMT_WAV.equals(fmt)) return ".wav";
        return ".mp3";
    }

    public static String mimeOf(String fmt) {
        if (FMT_M4A.equals(fmt)) return "audio/mp4";
        if (FMT_AAC.equals(fmt)) return "audio/aac";
        if (FMT_WAV.equals(fmt)) return "audio/wav";
        return "audio/mpeg";
    }

    /** 常见的音频扩展名，剥名字用 */
    public static final String[] AUDIO_EXTS = {
            ".mp3", ".m4a", ".aac", ".wav", ".flac", ".ogg", ".opus", ".wma", ".mp4", ".mkv"
    };

    /**
     * 从文件名（或用户输入的保存名）里认出目标格式。
     * 用户在「保存成什么名字」里敲了 xxx.wav 却没去点格式卡片时，用它把格式对齐。
     * 认不出来返回 null。
     */
    public static String fmtOfExt(String name) {
        if (name == null) return null;
        String n = name.trim().toLowerCase();
        if (n.endsWith(".mp3")) return FMT_MP3;
        if (n.endsWith(".m4a") || n.endsWith(".mp4")) return FMT_M4A;
        if (n.endsWith(".aac")) return FMT_AAC;
        if (n.endsWith(".wav")) return FMT_WAV;
        return null;
    }

    /** 剥掉名字末尾的音频扩展名（不管是不是当前目标格式） */
    public static String stripAudioExt(String base) {
        if (base == null) return "";
        String lower = base.toLowerCase();
        for (String e : AUDIO_EXTS) {
            if (lower.endsWith(e)) return base.substring(0, base.length() - e.length());
        }
        return base;
    }

    public static String labelOf(String fmt) {
        for (int i = 0; i < FORMATS.length; i++) {
            if (FORMATS[i].equals(fmt)) return FORMAT_LABEL[i];
        }
        return "MP3";
    }

    /** 转换的可选项，全部有默认值，不传就是老行为 */
    public static class Options {
        /** 0=原样 1=只留人声 2=只留背景 3=去噪 */
        public int fxMode = 0;
        /** 转成功后删掉源视频 */
        public boolean deleteSource = false;
        /** 输出文件名（不含扩展名），null 表示用源文件名 */
        public String outName = null;
        /** 输出目录（SAF tree Uri），null 表示 Music/音乐盒 */
        public Uri outDir = null;
        /** 封面 JPEG 字节，null 表示不写封面（仅 MP3 有效） */
        public byte[] cover = null;
        /** 输出格式：mp3 / m4a / aac / wav */
        public String outFormat = FMT_MP3;
    }

    // ------------------------------------------------------------ 取消

    /**
     * 取消标记。App 里同一时刻只跑一个转换（NowPanel 用 procBusy 挡住并发），
     * 所以用全局静态标志就够，不必把标志一路传进 PcmRouter。
     */
    private static volatile boolean sCancelled = false;

    /** 请求取消当前正在跑的转换；下一个检查点就会抛 Cancelled */
    public static void requestCancel() {
        sCancelled = true;
    }

    public static boolean isCancelled() {
        return sCancelled;
    }

    private static void checkCancel() {
        if (sCancelled) throw new Cancelled();
    }

    /** 用户主动取消（不是错误，所以是 RuntimeException，能从 lambda 里抛出来） */
    public static final class Cancelled extends RuntimeException {
        public Cancelled() {
            super("已取消");
        }
    }

    public static class Result {
        public Uri uri;
        public String name;
        public String display;
        public boolean sourceDeleted = false;
        public String format = FMT_MP3;
    }

    /** LAME 只认这几种采样率，其它一律重采样到 44100 */
    private static final int[] OK_RATES = {8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};

    private static final String TMP_PREFIX = "convert_";

    // ------------------------------------------------------------------ 对外入口

    public static Result convert(Context ctx, Uri src, Progress cb) throws Exception {
        return convert(ctx, src, cb, new Options());
    }

    public static Result convertAs(Context ctx, Uri src, String wantName, Progress cb) throws Exception {
        Options o = new Options();
        o.outName = wantName;
        return convert(ctx, src, cb, o);
    }

    public static Result convert(Context ctx, Uri src, Progress cb, Options opt) throws Exception {
        if (opt == null) opt = new Options();
        if (opt.outFormat == null) opt.outFormat = FMT_MP3;
        sCancelled = false;   // 每次开新活儿先清掉上次的取消标记

        Prepared prep = prepare(ctx, src, cb);
        try {
            return convertPrepared(ctx, prep.uri, src, prep.displayName, cb, opt);
        } finally {
            prep.cleanup();
        }
    }

    /** 真正干活的那个；src 已经是 MediaExtractor 能直接吃的东西 */
    private static Result convertPrepared(Context ctx, Uri src, Uri originalSrc, String display,
                                          Progress cb, Options opt) throws Exception {
        if (opt == null) opt = new Options();
        if (opt.outFormat == null) opt.outFormat = FMT_MP3;

        String base = opt.outName != null ? opt.outName.trim() : stripExt(display);
        base = sanitize(base);
        if (base.isEmpty()) base = "audio_" + System.currentTimeMillis();

        String ext = extOf(opt.outFormat);
        // 名字里不管带了哪个音频扩展名都剥掉，避免出现「歌曲.wav.mp3」这种双后缀
        base = stripAudioExt(base);

        File tmp = new File(ctx.getCacheDir(), TMP_PREFIX + System.currentTimeMillis() + ext);
        try {
            decodeAndEncode(ctx, src, tmp, cb, opt);
            checkCancel();          // 取消的话这里就断，不会把半成品存出去
            Result r = save(ctx, tmp, base + ext, opt);
            r.format = opt.outFormat;
            if (opt.deleteSource) {
                // 删的必须是用户选的原文件，不是 m3u8 拼出来的临时件
                r.sourceDeleted = tryDeleteSource(ctx, originalSrc);
            }
            return r;
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    /** prepare 的结果：一个能直接喂给 MediaExtractor 的 uri + 需要清理的临时目录 */
    private static class Prepared {
        Uri uri;
        String displayName;
        File tmpDir;

        void cleanup() {
            M3u8.deleteTree(tmpDir);
        }
    }

    /**
     * 统一处理三种输入，都变成 MediaExtractor 能直接吃的东西：
     *   1) 远程直链 mp4/m4a/mp3/…  → 原样交给 MediaExtractor（它自己会走 http）
     *   2) 远程 m3u8               → 下载分片并拼接成本地 ts
     *   3) 本地文件（含 m3u8）      → 本地 m3u8 先拼成本地 ts，其它原样
     */
    private static Prepared prepare(Context ctx, Uri src, Progress cb) throws Exception {
        Prepared p = new Prepared();
        p.uri = src;
        p.displayName = queryDisplayName(ctx, src);

        String scheme = src.getScheme() == null ? "" : src.getScheme().toLowerCase();
        String name = p.displayName == null ? "" : p.displayName.toLowerCase();

        // --- 远程 ---
        if ("http".equals(scheme) || "https".equals(scheme)) {
            String url = src.toString();
            boolean m3u8 = url.toLowerCase().contains(".m3u8") || name.endsWith(".m3u8");
            if (!m3u8) {
                // 有些 CDN 地址不带扩展名，嗅探前 512 字节
                m3u8 = looksRemoteM3u8(url);
            }
            if (!m3u8) return p;      // MediaExtractor 直接吃 http 直链

            if (cb != null) cb.onProgress(1, "正在解析 m3u8 播放列表…");
            File dir = new File(ctx.getCacheDir(), "hls");
            if (!dir.exists()) dir.mkdirs();
            M3u8.Progress mp = cb == null ? null : (pc, mg) -> cb.onProgress(pc, mg);
            File ts = M3u8.materialize(ctx, url, dir, mp);
            p.uri = Uri.fromFile(ts);
            p.tmpDir = ts.getParentFile();
            if (p.displayName == null || p.displayName.isEmpty()
                    || p.displayName.toLowerCase().endsWith(".m3u8")) {
                p.displayName = "hls_" + System.currentTimeMillis();
            } else {
                p.displayName = stripExt(p.displayName) + ".ts";
            }
            return p;
        }

        // --- 本地 ---
        boolean maybeM3u8 = name.endsWith(".m3u8") || name.endsWith(".m3u");
        if (!maybeM3u8) {
            // 有些系统把 m3u8 的 mime 认成 octet-stream，读个头嗅一下
            maybeM3u8 = sniffLocalM3u8(ctx, src);
        }
        if (!maybeM3u8) return p;

        if (cb != null) cb.onProgress(1, "正在解析本地 m3u8…");
        File dir = new File(ctx.getCacheDir(), "hls");
        if (!dir.exists()) dir.mkdirs();
        File playlistDir = new File(dir, "pl_" + System.currentTimeMillis());
        if (!playlistDir.mkdirs()) throw new Exception("建不了临时目录");
        File playlist = new File(playlistDir, "list.m3u8");
        try (InputStream is = ctx.getContentResolver().openInputStream(src);
             OutputStream os = new FileOutputStream(playlist)) {
            if (is == null) throw new Exception("打不开这个 m3u8 文件");
            copyStream(is, os);
        }
        try {
            M3u8.Progress mp = cb == null ? null : (pc, mg) -> cb.onProgress(pc, mg);
            File ts = M3u8.materialize(ctx, playlist.toURI().toString(), playlistDir, mp);
            p.uri = Uri.fromFile(ts);
            p.tmpDir = playlistDir;
            p.displayName = stripExt(p.displayName) + ".ts";
            return p;
        } catch (Exception e) {
            M3u8.deleteTree(playlistDir);
            throw e;
        }
    }

    private static boolean looksRemoteM3u8(String url) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                    new java.net.URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", NetSource.UA_MOBILE);
            c.setRequestProperty("Range", "bytes=0-511");
            int code = c.getResponseCode();
            if (code >= 400) {
                c.disconnect();
                return false;
            }
            InputStream is = c.getInputStream();
            byte[] b = new byte[512];
            int n = is.read(b);
            is.close();
            c.disconnect();
            if (n <= 0) return false;
            String head = new String(b, 0, n, "UTF-8").trim();
            return head.startsWith("#EXTM3U");
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean sniffLocalM3u8(Context ctx, Uri src) {
        try (InputStream is = ctx.getContentResolver().openInputStream(src)) {
            if (is == null) return false;
            byte[] b = new byte[16];
            int n = is.read(b);
            if (n < 7) return false;
            String head = new String(b, 0, n, "UTF-8").trim();
            return head.startsWith("#EXTM3U");
        } catch (Exception e) {
            return false;
        }
    }

    private static void copyStream(InputStream is, OutputStream os) throws Exception {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        os.flush();
    }

    private static String stripExt(String s) {
        if (s == null) return "";
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }

    private static String sanitize(String s) {
        if (s == null) return "";
        String v = s.trim()
                .replace('/', '_').replace('\\', '_').replace(':', '_')
                .replace('*', '_').replace('?', '_').replace('"', '_')
                .replace('<', '_').replace('>', '_').replace('|', '_');
        if (v.length() > 80) v = v.substring(0, 80);
        return v;
    }

    // ------------------------------------------------------------------ 解码 + 编码

    private static void decodeAndEncode(Context ctx, Uri src, File out, Progress cb, Options opt)
            throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(ctx, src, null);

        int trackIndex = -1;
        MediaFormat trackFmt = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                trackIndex = i;
                trackFmt = f;
                break;
            }
        }
        if (trackIndex < 0) {
            ex.release();
            throw new Exception("这个文件里没有音轨（可能是无声音的视频）");
        }
        ex.selectTrack(trackIndex);

        String mime = trackFmt.getString(MediaFormat.KEY_MIME);
        long durationUs = -1;
        try {
            durationUs = trackFmt.getLong(MediaFormat.KEY_DURATION);
        } catch (Exception ignore) {
        }

        MediaCodec dec = MediaCodec.createDecoderByType(mime);
        dec.configure(trackFmt, null, null, 0);
        dec.start();

        PcmRouter sink = null;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        boolean outputDone = false;
        int lastPct = -1;

        try {
            while (!outputDone) {
                checkCancel();
                if (!inputDone) {
                    int inIdx = dec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(inIdx);
                        int size = -1;
                        if (ib != null) {
                            ib.clear();
                            size = ex.readSampleData(ib, 0);
                        }
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long t = ex.getSampleTime();
                            dec.queueInputBuffer(inIdx, 0, size, t, 0);
                            ex.advance();
                            if (durationUs > 0 && cb != null) {
                                int pct = (int) (t * 100 / durationUs);
                                if (pct > 99) pct = 99;
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    cb.onProgress(pct, "正在提取音轨…（" + pct + "%）");
                                }
                            }
                        }
                    }
                }

                int outIdx = dec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    ByteBuffer ob = dec.getOutputBuffer(outIdx);
                    if (info.size > 0 && sink != null && ob != null) {
                        sink.feed(ob, info.offset, info.size);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                    dec.releaseOutputBuffer(outIdx, false);
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (sink == null) {
                        sink = new PcmRouter(ctx, cb, dec.getOutputFormat(), out, opt.fxMode, opt.outFormat);
                    }
                }
            }

            if (sink == null) throw new Exception("解码器没有输出任何音频数据");

            sink.finish();
        } finally {
            try {
                dec.stop();
            } catch (Exception ignore) {
            }
            try {
                dec.release();
            } catch (Exception ignore) {
            }
            ex.release();
        }
    }

    // ------------------------------------------------------------------ PCM → 目标格式

    /** 吃解码器 PCM：下混 →（降噪/分离）→ 必要时重采样 → 丢给对应的编码器 */
    private static class PcmRouter {
        private final Writer writer;
        private final int srcRate;
        private final int srcCh;
        private final int dstRate;
        private final int dstCh;
        private final boolean isFloat;
        private final long fx;

        // MDX 整段分离（档位 1=只留人声、2=只留背景）走独立路径：
        // 模型要 256 帧一块、且必须成段处理，没法边解边出，所以先攒满再算。
        private final int mdxKind;
        private float[] mdxBuf;
        private int mdxLen;
        private final Context mdxCtx;
        private final Progress mdxCb;

        private final short[] outBuf;
        private int outFrames;

        private final double step;
        private double phase;
        private final float[] lastFrame;

        PcmRouter(Context ctx, Progress cb, MediaFormat of, File out, int fxMode, String fmt) throws Exception {
            mdxCtx = ctx;
            mdxCb = cb;
            mdxKind = (fxMode == 1) ? MdxSep.VOC : (fxMode == 2) ? MdxSep.INST : -1;
            srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            srcCh = Math.max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT));

            int pcmEnc = android.media.AudioFormat.ENCODING_PCM_16BIT;
            if (Build.VERSION.SDK_INT >= 24 && of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                try {
                    pcmEnc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                } catch (Exception ignore) {
                }
            }
            isFloat = (pcmEnc == android.media.AudioFormat.ENCODING_PCM_FLOAT);

            dstCh = (srcCh >= 2 || mdxKind >= 0) ? 2 : 1;
            // MP3 的 LAME 只接受固定的一批采样率；其它格式原样保留
            dstRate = FMT_MP3.equals(fmt) ? pickRate(srcRate) : srcRate;

            writer = openWriter(out, fmt, dstRate, dstCh);

            outBuf = new short[8192 * dstCh];
            outFrames = 0;

            step = (double) srcRate / (double) dstRate;
            phase = 0.0;
            lastFrame = new float[dstCh];

            fx = (fxMode == 0) ? 0 : Core.fxCreate(fxMode, dstCh, srcRate);
        }

        void feed(ByteBuffer bb, int offset, int size) throws Exception {
            int bytesPerSample = isFloat ? 4 : 2;
            int frameBytes = bytesPerSample * srcCh;
            int frames = size / frameBytes;
            if (frames <= 0) return;

            bb.position(offset);
            bb.limit(offset + frames * frameBytes);

            float[] mixed = new float[frames * dstCh];

            if (isFloat) {
                FloatBuffer fb = bb.asFloatBuffer();
                for (int f = 0; f < frames; f++) {
                    int b = f * srcCh;
                    float l = fb.get(b);
                    if (dstCh == 1) {
                        mixed[f] = (srcCh == 1) ? l : (l + fb.get(b + 1)) * 0.5f;
                    } else {
                        mixed[f * 2] = l;
                        mixed[f * 2 + 1] = (srcCh >= 2) ? fb.get(b + 1) : l;
                    }
                }
            } else {
                ShortBuffer sb = bb.asShortBuffer();
                for (int f = 0; f < frames; f++) {
                    int b = f * srcCh;
                    float l = sb.get(b) / 32768f;
                    if (dstCh == 1) {
                        mixed[f] = (srcCh == 1) ? l : (l + sb.get(b + 1) / 32768f) * 0.5f;
                    } else {
                        mixed[f * 2] = l;
                        mixed[f * 2 + 1] = (srcCh >= 2) ? sb.get(b + 1) / 32768f : l;
                    }
                }
            }

            if (mdxKind >= 0) {
                // 单声道源在 mixed 里已经被复制成双声道（dstCh=2 分支）
                int need = mdxLen + frames * 2;
                if (mdxBuf == null) mdxBuf = new float[Math.max(1 << 20, need)];
                else if (need > mdxBuf.length) {
                    float[] nb = new float[Math.max(need, mdxBuf.length * 2)];
                    System.arraycopy(mdxBuf, 0, nb, 0, mdxLen);
                    mdxBuf = nb;
                }
                System.arraycopy(mixed, 0, mdxBuf, mdxLen, frames * 2);
                mdxLen += frames * 2;
                return;
            }

            if (fx != 0) {
                float[] p = Core.fxProcess(fx, mixed);
                if (p != null && p.length > 0) {
                    resampleAndPush(p, p.length / dstCh);
                }
            } else {
                resampleAndPush(mixed, frames);
            }
        }

        /** 线性插值重采样；srcRate==dstRate 时 step=1，等于原样输出 */
        private void resampleAndPush(float[] in, int frames) throws Exception {
            int total = frames + 1;
            float[] sig = new float[total * dstCh];
            System.arraycopy(lastFrame, 0, sig, 0, dstCh);
            System.arraycopy(in, 0, sig, dstCh, frames * dstCh);

            double p = phase;
            while (true) {
                int i0 = (int) p;
                if (i0 + 1 >= total) break;
                float w = (float) (p - i0);
                for (int c = 0; c < dstCh; c++) {
                    float s = sig[i0 * dstCh + c] * (1f - w) + sig[(i0 + 1) * dstCh + c] * w;
                    int v;
                    if (s >= 1f) v = 32767;
                    else if (s <= -1f) v = -32768;
                    else v = (int) (s * 32767f);
                    outBuf[outFrames * dstCh + c] = (short) v;
                }
                outFrames++;
                if (outFrames >= outBuf.length / dstCh) flushOut();
                p += step;
            }
            phase = p - (total - 1);
            System.arraycopy(sig, (total - 1) * dstCh, lastFrame, 0, dstCh);
        }

        /** 攒满的 PCM → 44.1k → 模型分离 → 重采样到目标率写出 */
        private void runMdx() throws Exception {
            int n = mdxLen / 2;
            if (n <= 0) return;
            float[] src44 = mdxBuf;
            int n44 = n;
            if (srcRate != 44100) {
                src44 = MdxSep.resampleLinear(mdxBuf, n, srcRate, 44100);
                n44 = src44.length / 2;
            }
            mdxBuf = null;
            MdxSep.Progress mp = null;
            if (mdxCb != null) {
                // 用户反馈「太慢」。除了真·提速（多线程 / NNAPI / 复用缓冲），
                // 还得让人知道要等多久，否则纯等待会显得更慢。
                // 用已完成的块估算：每块对应的音频时长是固定的（STEP*HOP 样本），
                // 所以「已用时 / 已完成块数 × 剩余块数」是可靠的剩余时间估计。
                final long[] t0 = {0L};
                mp = (done, total) -> {
                    // 模型一块要好几秒，取消必须在每块之间就能生效
                    checkCancel();
                    if (t0[0] == 0) t0[0] = System.currentTimeMillis();
                    String extra;
                    if (done > 0 && t0[0] > 0) {
                        long elapsed = System.currentTimeMillis() - t0[0];
                        long per = elapsed / done;
                        long left = per * Math.max(0, total - done);
                        extra = "，剩余约 " + fmtDur(left);
                    } else {
                        extra = "";
                    }
                    mdxCb.onProgress(
                            40 + (int) (done * 55L / Math.max(1, total)),
                            "AI 分离中…（" + done + "/" + total + extra + "）");
                };
            }
            if (mdxCb != null) mdxCb.onProgress(38, mdxKind == MdxSep.VOC ? "正在提取人声…" : "正在提取伴奏…");
            float[][] sep = MdxSep.separate(mdxCtx, src44, n44, mdxKind, mp);
            MdxSep.closeQuietly();

            // 模型只优化分离质量、不管响度：人声干声天然比原曲小 10~15 LU，
            // 以前按峰值还原，一个鼓点就顶住、整体音量小得离谱。
            // 这里按积分响度对齐（人声 -16 LUFS，伴奏 -14 LUFS），只用不削波的最大增益。
            if (mdxCb != null) mdxCb.onProgress(96, "正在校正音量…");
            float target = (mdxKind == MdxSep.VOC) ? Loudness.TARGET_VOCAL : Loudness.TARGET_MUSIC;
            Loudness.normalize(sep[0], sep[1], n44, 44100, target);

            writeResampled(sep[0], sep[1], n44, 44100);
        }

        private static String fmtDur(long ms) {
            long s = Math.max(1, ms / 1000);
            if (s < 60) return s + " 秒";
            return (s / 60) + " 分 " + (s % 60) + " 秒";
        }

        /** 44.1k 立体声 → dstRate，直接写 outBuf */
        private void writeResampled(float[] L, float[] R, int n, int fromRate) throws Exception {
            if (n <= 1) return;
            double st = (double) fromRate / (double) dstRate;
            int outN = (int) (n / st);
            for (int i = 0; i < outN; i++) {
                double p = i * st;
                int i0 = (int) p;
                if (i0 >= n - 1) i0 = n - 2;
                float w = (float) (p - i0);
                float l = L[i0] * (1f - w) + L[i0 + 1] * w;
                float r = R[i0] * (1f - w) + R[i0 + 1] * w;
                outBuf[outFrames * 2] = clip16(l);
                outBuf[outFrames * 2 + 1] = clip16(r);
                outFrames++;
                if (outFrames >= outBuf.length / 2) flushOut();
            }
        }

        private static short clip16(float s) {
            if (s >= 1f) return 32767;
            if (s <= -1f) return -32768;
            return (short) (int) (s * 32767f);
        }

        private void flushOut() throws Exception {
            if (outFrames == 0) return;
            writer.write(outBuf, outFrames * dstCh);
            outFrames = 0;
        }

        void finish() throws Exception {
            if (mdxKind >= 0) {
                runMdx();
                flushOut();
                writer.finish();
                return;
            }
            if (fx != 0) {
                float[] tail = Core.fxFlush(fx);
                Core.fxFree(fx);
                if (tail != null && tail.length > 0) {
                    resampleAndPush(tail, tail.length / dstCh);
                }
            }
            flushOut();
            writer.finish();
        }
    }

    private static int pickRate(int srcRate) {
        for (int r : OK_RATES) {
            if (r == srcRate) return srcRate;
        }
        return 44100;
    }

    // ------------------------------------------------------------------ 各格式编码器

    private static abstract class Writer {
        /** pcm 是交错的 16bit 小端采样，len = 帧数 × 声道数 */
        abstract void write(short[] pcm, int len) throws Exception;

        abstract void finish() throws Exception;
    }

    private static Writer openWriter(File out, String fmt, int rate, int ch) throws Exception {
        if (FMT_WAV.equals(fmt)) return new WavWriter(out, rate, ch);
        if (FMT_M4A.equals(fmt)) return new AacWriter(out, rate, ch, true);
        if (FMT_AAC.equals(fmt)) return new AacWriter(out, rate, ch, false);
        return new Mp3Writer(out, rate, ch);
    }

    /** MP3：jump3r（纯 Java 的 LAME） */
    private static class Mp3Writer extends Writer {
        private final LameEncoder enc;
        private final byte[] mp3Buf;
        private final byte[] pcmBuf;
        private final FileOutputStream fos;
        private final int ch;

        Mp3Writer(File out, int rate, int ch) throws Exception {
            this.ch = ch;
            AudioFormat af = new AudioFormat((float) rate, 16, ch, true, false);
            int mode = (ch == 1) ? LameEncoder.CHANNEL_MODE_MONO : LameEncoder.CHANNEL_MODE_JOINT_STEREO;
            int bitRate = (ch == 1) ? 96 : 160;
            enc = new LameEncoder(af, bitRate, mode, LameEncoder.QUALITY_MIDDLE, false);
            mp3Buf = new byte[Math.max(4096, enc.getMP3BufferSize())];
            pcmBuf = new byte[Math.max(4096, enc.getPCMBufferSize())];
            fos = new FileOutputStream(out);
        }

        void write(short[] pcm, int len) throws Exception {
            int i = 0;
            while (i < len) {
                int chunk = Math.min(pcmBuf.length / 2, len - i);
                for (int k = 0; k < chunk; k++) {
                    short s = pcm[i + k];
                    pcmBuf[k * 2] = (byte) (s & 0xFF);
                    pcmBuf[k * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                }
                int n = enc.encodeBuffer(pcmBuf, 0, chunk * 2, mp3Buf);
                if (n > 0) fos.write(mp3Buf, 0, n);
                i += chunk;
            }
        }

        void finish() throws Exception {
            int n = enc.encodeFinish(mp3Buf);
            if (n > 0) fos.write(mp3Buf, 0, n);
            enc.close();
            fos.flush();
            fos.close();
        }
    }

    /** WAV：不压缩，直接写 RIFF + PCM，最后回填长度 */
    private static class WavWriter extends Writer {
        private final RandomAccessFile raf;
        private final int ch;
        private final int rate;
        private long dataBytes = 0;
        private final byte[] tmp = new byte[4096];

        WavWriter(File out, int rate, int ch) throws Exception {
            this.ch = ch;
            this.rate = rate;
            raf = new RandomAccessFile(out, "rw");
            raf.setLength(0);
            writeHeader(0);
        }

        private void writeHeader(long dataLen) throws Exception {
            int byteRate = rate * ch * 2;
            int blockAlign = ch * 2;
            ByteBuffer h = ByteBuffer.allocate(44);
            h.order(java.nio.ByteOrder.LITTLE_ENDIAN);   // WAV 头必须小端，默认大端会把文件写坏
            h.put("RIFF".getBytes("US-ASCII"));
            h.putInt((int) (36 + dataLen));
            h.put("WAVE".getBytes("US-ASCII"));
            h.put("fmt ".getBytes("US-ASCII"));
            h.putInt(16);                    // PCM 头长度
            h.putShort((short) 1);           // PCM
            h.putShort((short) ch);
            h.putInt(rate);
            h.putInt(byteRate);
            h.putShort((short) blockAlign);
            h.putShort((short) 16);          // 位深
            h.put("data".getBytes("US-ASCII"));
            h.putInt((int) dataLen);
            raf.seek(0);
            raf.write(h.array());
        }

        void write(short[] pcm, int len) throws Exception {
            int i = 0;
            while (i < len) {
                int chunk = Math.min(tmp.length / 2, len - i);
                for (int k = 0; k < chunk; k++) {
                    short s = pcm[i + k];
                    tmp[k * 2] = (byte) (s & 0xFF);
                    tmp[k * 2 + 1] = (byte) ((s >> 8) & 0xFF);
                }
                raf.write(tmp, 0, chunk * 2);
                dataBytes += chunk * 2;
                i += chunk;
            }
        }

        void finish() throws Exception {
            writeHeader(dataBytes);
            raf.close();
        }
    }

    /**
     * AAC：MediaCodec 硬件/软件编码器。
     * mux=true 封装成 .m4a（MediaMuxer），false 输出 ADTS 裸流（.aac）。
     */
    private static class AacWriter extends Writer {
        private final MediaCodec enc;
        private MediaMuxer mux;
        private final FileOutputStream fos;
        private final int track;
        private int muxTrack = -1;
        private boolean muxStarted = false;
        private final boolean useMuxer;
        private final int rate;
        private final int ch;
        private long totalFrames = 0;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private boolean inputDone = false;
        private final File rawOut;

        AacWriter(File out, int rate, int ch, boolean useMuxer) throws Exception {
            this.useMuxer = useMuxer;
            this.rate = rate;
            this.ch = ch;
            this.rawOut = out;

            MediaFormat f = MediaFormat.createAudioFormat("audio/mp4a-latm", rate, ch);
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            f.setInteger(MediaFormat.KEY_BIT_RATE, ch >= 2 ? 192000 : 96000);
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536);

            enc = MediaCodec.createEncoderByType("audio/mp4a-latm");
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();

            if (useMuxer) {
                mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                track = -1;
                fos = null;
            } else {
                mux = null;
                track = -1;
                fos = new FileOutputStream(out);
            }
        }

        void write(short[] pcm, int len) throws Exception {
            int idx = 0;
            while (idx < len) {
                int inIdx = enc.dequeueInputBuffer(10000);
                if (inIdx >= 0) {
                    ByteBuffer buf = enc.getInputBuffer(inIdx);
                    if (buf != null) {
                        buf.clear();
                        int cap = buf.remaining() / 2;
                        int take = Math.min(cap, len - idx);
                        for (int k = 0; k < take; k++) buf.putShort(pcm[idx + k]);
                        long pts = totalFrames * 1000000L / rate;
                        enc.queueInputBuffer(inIdx, 0, take * 2, pts, 0);
                        totalFrames += take / ch;
                        idx += take;
                    }
                }
                drain(false);
            }
        }

        private void drain(boolean endOfStream) throws Exception {
            while (true) {
                int outIdx = enc.dequeueOutputBuffer(info, 0);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (endOfStream) return;
                    return;
                }
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (useMuxer && !muxStarted) {
                        muxTrack = mux.addTrack(enc.getOutputFormat());
                        mux.start();
                        muxStarted = true;
                    }
                    continue;
                }
                if (outIdx < 0) continue;

                ByteBuffer buf = enc.getOutputBuffer(outIdx);
                if (buf != null && info.size > 0
                        && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    buf.position(info.offset);
                    buf.limit(info.offset + info.size);
                    if (useMuxer) {
                        if (muxStarted) mux.writeSampleData(muxTrack, buf, info);
                    } else {
                        writeAdts(buf, info.size);
                    }
                }
                enc.releaseOutputBuffer(outIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            }
        }

        private static final int[] FREQ_IDX = {96000, 88200, 64000, 48000, 44100, 32000,
                24000, 22050, 16000, 12000, 11025, 8000, 7350};

        private void writeAdts(ByteBuffer buf, int size) throws Exception {
            int freqIdx = 4;
            for (int i = 0; i < FREQ_IDX.length; i++) {
                if (FREQ_IDX[i] == rate) {
                    freqIdx = i;
                    break;
                }
            }
            int chanCfg = ch;
            int frameLen = size + 7;
            byte[] h = new byte[7];
            h[0] = (byte) 0xFF;
            h[1] = (byte) 0xF1;                        // MPEG-4, no CRC
            h[2] = (byte) ((1 << 6) | (freqIdx << 2) | ((chanCfg >> 2) & 1));
            h[3] = (byte) (((chanCfg & 3) << 6) | ((frameLen >> 11) & 3));
            h[4] = (byte) ((frameLen >> 3) & 0xFF);
            h[5] = (byte) (((frameLen & 7) << 5) | 0x1F);
            h[6] = (byte) 0xFC;
            fos.write(h);
            byte[] body = new byte[size];
            buf.get(body, 0, size);
            fos.write(body);
        }

        void finish() throws Exception {
            int inIdx = enc.dequeueInputBuffer(20000);
            if (inIdx >= 0) {
                enc.queueInputBuffer(inIdx, 0, 0, totalFrames * 1000000L / rate,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }
            // 把剩下的输出全部取出来
            for (int i = 0; i < 400; i++) {
                int outIdx = enc.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (useMuxer && !muxStarted) {
                        muxTrack = mux.addTrack(enc.getOutputFormat());
                        mux.start();
                        muxStarted = true;
                    }
                    continue;
                }
                if (outIdx < 0) continue;
                ByteBuffer buf = enc.getOutputBuffer(outIdx);
                if (buf != null && info.size > 0
                        && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    buf.position(info.offset);
                    buf.limit(info.offset + info.size);
                    if (useMuxer) {
                        if (muxStarted) mux.writeSampleData(muxTrack, buf, info);
                    } else {
                        writeAdts(buf, info.size);
                    }
                }
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                enc.releaseOutputBuffer(outIdx, false);
                if (eos) break;
            }

            try {
                enc.stop();
            } catch (Exception ignore) {
            }
            enc.release();

            if (useMuxer && mux != null) {
                if (!muxStarted) {
                    // 一个样本都没出：删掉空文件，明说失败
                    try {
                        mux.stop();
                    } catch (Exception ignore) {
                    }
                    mux.release();
                    throw new Exception("AAC 编码器没有输出数据，换 MP3 试试");
                }
                mux.stop();
                mux.release();
            }
            if (fos != null) {
                fos.flush();
                fos.close();
            }
        }
    }

    // ------------------------------------------------------------------ 保存

    private static Result save(Context ctx, File src, String fileName, Options opt) throws Exception {
        Result r = new Result();
        r.name = fileName;
        String fmt = opt.outFormat == null ? FMT_MP3 : opt.outFormat;
        String mime = mimeOf(fmt);
        boolean canCover = FMT_MP3.equals(fmt) && opt.cover != null;

        if (opt.outDir != null) {
            Uri doc = createInTree(ctx, opt.outDir, fileName, mime);
            if (doc != null) {
                try (OutputStream os = ctx.getContentResolver().openOutputStream(doc)) {
                    if (os == null) throw new Exception("打不开目标文件");
                    if (canCover) Id3.writeHeader(os, opt.cover);
                    copy(src, os);
                }
                r.uri = doc;
                r.display = "自定义目录/" + fileName;
                return r;
            }
            // 自定义目录失败就退回默认位置，不让用户白等一场
        }

        ContentResolver cr = ctx.getContentResolver();
        String rel = Environment.DIRECTORY_MUSIC + "/音乐盒";

        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Audio.Media.DISPLAY_NAME, fileName);
            cv.put(MediaStore.Audio.Media.MIME_TYPE, mime);
            cv.put(MediaStore.Audio.Media.RELATIVE_PATH, rel);
            cv.put(MediaStore.Audio.Media.IS_PENDING, 1);

            Uri item = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv);
            if (item == null) throw new Exception("系统拒绝了在 Music 目录里创建文件");

            try (OutputStream os = cr.openOutputStream(item)) {
                if (os == null) throw new Exception("打不开目标文件");
                if (canCover) Id3.writeHeader(os, opt.cover);
                copy(src, os);
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.Audio.Media.IS_PENDING, 0);
            cr.update(item, done, null, null);

            r.uri = item;
            r.display = rel + "/" + fileName;
            return r;
        }

        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "音乐盒");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("建不了目录：" + dir.getAbsolutePath());

        File target = uniqueFile(dir, fileName, extOf(fmt));
        try (OutputStream os = new FileOutputStream(target)) {
            if (canCover) Id3.writeHeader(os, opt.cover);
            copy(src, os);
        }
        MediaScannerConnection.scanFile(ctx, new String[]{target.getAbsolutePath()}, null, null);

        r.uri = Uri.fromFile(target);
        r.name = target.getName();
        r.display = "Music/音乐盒/" + target.getName();
        return r;
    }

    private static File uniqueFile(File dir, String fileName, String ext) {
        String base = stripExt(fileName);
        File target = new File(dir, fileName);
        int i = 1;
        while (target.exists()) {
            target = new File(dir, base + "(" + (i++) + ")" + ext);
        }
        return target;
    }

    /** 在 SAF 目录里建文件；文件名冲突时自动加 (1)(2)… */
    private static Uri createInTree(Context ctx, Uri tree, String fileName, String mime) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            String docId = DocumentsContract.getTreeDocumentId(tree);
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, docId);

            String base = stripExt(fileName);
            String ext = extOf(mimeToFmt(mime));
            String name = fileName;
            Uri doc = null;
            for (int i = 0; i < 60; i++) {
                doc = DocumentsContract.createDocument(cr, parent, mime, name);
                if (doc != null) break;
                name = base + "(" + i + ")" + ext;
            }
            return doc;
        } catch (Exception e) {
            return null;
        }
    }

    private static String mimeToFmt(String mime) {
        if ("audio/mp4".equals(mime)) return FMT_M4A;
        if ("audio/aac".equals(mime)) return FMT_AAC;
        if ("audio/wav".equals(mime)) return FMT_WAV;
        return FMT_MP3;
    }

    /** 删源文件：能删就删，删不掉返回 false（绝不静默假装成功） */
    public static boolean tryDeleteSource(Context ctx, Uri uri) {
        if (uri == null) return false;
        try {
            // 曲库里的记录是 MediaStore 的 DATA 字段，也就是纯绝对路径（没有 scheme）。
            // 以前这里直接甩给 ContentResolver，抛异常返回 false，界面就说「没权限」。
            String sch = uri.getScheme();
            if (sch == null || sch.isEmpty()) {
                File f = new File(uri.toString());
                return f.exists() && f.delete();
            }
            if ("file".equals(sch)) {
                File f = new File(uri.getPath());
                return f.exists() && f.delete();
            }
            if (Build.VERSION.SDK_INT >= 19 && DocumentsContract.isDocumentUri(ctx, uri)) {
                return DocumentsContract.deleteDocument(ctx.getContentResolver(), uri);
            }
            return ctx.getContentResolver().delete(uri, null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void copy(File src, OutputStream os) throws Exception {
        try (InputStream is = new FileInputStream(src)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        }
        os.flush();
    }

    // ------------------------------------------------------------------ 工具

    public static String queryDisplayName(Context ctx, Uri uri) {
        String name = null;
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignore) {
        }
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.trim().isEmpty()) name = "audio";
        return name;
    }

    /** 读一张图，转成能塞进 APIC 的字节（只接受 JPEG；其它格式返回 null） */
    public static byte[] readCover(Context ctx, Uri uri) {
        if (uri == null) return null;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16 * 1024];
            int n;
            while ((n = is.read(b)) > 0) {
                bo.write(b, 0, n);
                if (bo.size() > 8 * 1024 * 1024) return null;
            }
            byte[] all = bo.toByteArray();
            return Id3.looksLikeJpeg(all) ? all : null;
        } catch (Exception e) {
            return null;
        }
    }
}
