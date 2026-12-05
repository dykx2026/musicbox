package com.dfy.rustplayer.pc;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 电脑版人声分离：直接跑 UVR 官方 MDX-Net 模型（和 UVR5 桌面软件同一批权重）。
 *
 * 手机端那套 MdxSep 是「从 Android assets 读模型」，这里换成「从磁盘文件读」，
 * 数学部分一行没改——还是同一个 MdxCore（混合基 FFT + STFT + OLA），
 * 只在外面套一层 ONNX Runtime 的推理实现。
 *
 * 模型（放在程序目录 models/ 下）：
 *   VOC  : UVR-MDX-NET-Voc_FT.onnx    66.8MB  n_fft 7680 dim_f 3072 comp 1.021
 *   INST : UVR-MDX-NET-Inst_HQ_4.onnx 59.1MB  n_fft 5120 dim_f 2560 comp 1.019
 *
 * 流程：ffmpeg 解码成 44.1k 立体声 float → 分离 → 响度对齐 → 写临时 WAV 交给编码器。
 */
public final class PcMdx {

    public static final int VOC = 0;    // 只留人声
    public static final int INST = 1;   // 只留背景（伴奏）

    private static final String[] FILES = {
            "UVR-MDX-NET-Voc_FT.onnx",
            "UVR-MDX-NET-Inst_HQ_4.onnx",
    };
    private static final int[] NFFT = {7680, 5120};
    private static final int[] DIMF = {3072, 2560};
    private static final float[] COMP = {1.021f, 1.019f};

    private static OrtEnvironment env;
    private static OrtSession sess;
    private static int sessKind = -1;

    private PcMdx() {
    }

    public interface Progress {
        /** pct 0~100 是本阶段内部的百分比，msg 直接给人看 */
        void on(int pct, String msg);

        /** 允许长任务中途取消 */
        boolean cancelled();
    }

    // ------------------------------------------------------------ 模型位置

    /**
     * 找 models 目录。查找顺序和 ffmpeg 那套保持一致，便携包放到 exe 同级即可：
     *   1) -Dapp.models=...   （测试用）
     *   2) jar/exe 同级的 models、上一级的 models
     *   3) 当前目录 models
     *   4) 开发机固定路径
     */
    public static File modelDir() {
        String prop = System.getProperty("app.models");
        if (prop != null && !prop.isEmpty()) {
            File f = new File(prop);
            if (f.isDirectory()) return f;
        }
        try {
            File self = new File(
                    PcMdx.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            File dir = self.isDirectory() ? self : self.getParentFile();
            File up = dir.getParentFile();
            File[] cands = {
                    new File(dir, "models"),
                    up == null ? null : new File(up, "models"),
                    up == null || up.getParentFile() == null ? null : new File(up.getParentFile(), "models"),
            };
            for (File f : cands) {
                if (f != null && f.isDirectory()) return f;
            }
        } catch (Exception ignore) {
        }
        File local = new File("models");
        if (local.isDirectory()) return local;
        File dev = new File("D:/Apps/_apkbuild/rustplayer/models");
        if (dev.isDirectory()) return dev;
        return local;
    }

    public static File modelFile(int kind) {
        return new File(modelDir(), FILES[kind]);
    }

    /** 两个模型都在才算可用（只缺一个也允许跑，看具体用哪个） */
    public static boolean available(int kind) {
        File f = modelFile(kind);
        return f.isFile() && f.length() > 1_000_000;
    }

    public static String missingHint(int kind) {
        File f = modelFile(kind);
        return "找不到 AI 模型：" + f.getAbsolutePath()
                + "（把 " + FILES[kind] + " 放进程序目录的 models/ 文件夹）";
    }

    // ------------------------------------------------------------ 会话

    private static synchronized OrtSession session(int kind) throws Exception {
        if (sess != null && sessKind == kind) return sess;
        closeQuietly();
        if (!available(kind)) throw new Exception(missingHint(kind));
        if (env == null) env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        // 和手机端同一套线程口径：PC 实测 4→8 还有 17% 收益，给到 n-1（留一个给界面和音频）
        int n = Runtime.getRuntime().availableProcessors();
        int threads = Math.max(2, Math.min(8, n - 1));
        so.setIntraOpNumThreads(threads);
        sess = env.createSession(modelFile(kind).getAbsolutePath(), so);
        sessKind = kind;
        return sess;
    }

    public static synchronized void closeQuietly() {
        if (sess != null) {
            try {
                sess.close();
            } catch (Throwable ignored) {
            }
            sess = null;
            sessKind = -1;
        }
    }

    // ------------------------------------------------------------ 主流程

    /**
     * 从任意音视频文件里分离出一条轨，写成 44.1k / 16bit / 立体声的临时 WAV。
     * 调用方用完负责 delete()。
     */
    public static File separateToWav(File src, int kind, Progress cb) throws Exception {
        if (!available(kind)) throw new Exception(missingHint(kind));
        if (cb != null) cb.on(0, kind == VOC ? "正在解码音频…" : "正在解码音频…");

        // 1) 解码成 44.1k 立体声 float（模型固定吃 44.1k）
        float[] pcm = decode44(src);
        int frames = pcm.length / 2;
        if (frames < 1) throw new Exception("这个文件里解不出音频");
        if (cb != null) cb.on(6, "载入 AI 模型…");

        // 2) 分离
        OrtSession s = session(kind);
        final int dimF = DIMF[kind];
        final MdxCore.Separator sep = new MdxCore.Separator(NFFT[kind], dimF, COMP[kind]);
        final long[] t0 = {0L};
        MdxCore.Progress mp = new MdxCore.Progress() {
            @Override
            public void onProgress(int done, int total) {
                if (cb == null) return;
                if (cb.cancelled()) throw new Cancelled();
                if (t0[0] == 0) t0[0] = System.currentTimeMillis();
                String extra = "";
                if (done > 0) {
                    long per = (System.currentTimeMillis() - t0[0]) / done;
                    long left = per * Math.max(0, total - done);
                    long sec = Math.max(1, left / 1000);
                    extra = sec < 60 ? ("，剩余约 " + sec + " 秒")
                            : ("，剩余约 " + (sec / 60) + " 分 " + (sec % 60) + " 秒");
                }
                int pct = 8 + (int) (done * 76L / Math.max(1, total));
                cb.on(pct, "AI 分离中…（" + done + "/" + total + extra + "）");
            }
        };

        float[][] out = sep.run(pcm, frames, new MdxCore.Infer() {
            @Override
            public float[] run(float[] input) throws Exception {
                long[] shape = {1, 4, dimF, MdxCore.DIM_T};
                try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape);
                     OrtSession.Result r = s.run(Collections.singletonMap("input", t))) {
                    OnnxTensor ot = (OnnxTensor) r.get(0);
                    float[] o = new float[input.length];
                    ot.getFloatBuffer().get(o);
                    return o;
                }
            }
        }, mp);

        if (cb != null) {
            if (cb.cancelled()) throw new Cancelled();
            // 模型只优化分离质量、不管响度：人声干声天然比原曲小 10~15 LU，
            // 按峰值还原会被一个鼓点顶住、整体小得离谱。按积分响度对齐。
            cb.on(88, "正在校正音量…");
        }
        float target = (kind == VOC) ? Loudness.TARGET_VOCAL : Loudness.TARGET_MUSIC;
        Loudness.normalize(out[0], out[1], frames, 44100, target);

        // 3) 写临时 WAV
        if (cb != null) {
            if (cb.cancelled()) throw new Cancelled();
            cb.on(94, "正在写出分离结果…");
        }
        File tmp = File.createTempFile("musicbox_mdx_", ".wav");
        tmp.deleteOnExit();
        writeWav16(tmp, out[0], out[1], frames, 44100);
        return tmp;
    }

    public static final class Cancelled extends RuntimeException {
        public Cancelled() {
            super("已取消");
        }
    }

    // ------------------------------------------------------------ 解码

    private static float[] decode44(File src) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(PcConverter.ffmpegPath());
        cmd.add("-v");
        cmd.add("error");
        cmd.add("-nostdin");
        cmd.add("-i");
        cmd.add(src.getAbsolutePath());
        cmd.add("-vn");
        cmd.add("-f");
        cmd.add("f32le");
        cmd.add("-acodec");
        cmd.add("pcm_f32le");
        cmd.add("-ac");
        cmd.add("2");
        cmd.add("-ar");
        cmd.add("44100");
        cmd.add("pipe:1");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(false);
        Process p = pb.start();

        ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 22);
        byte[] buf = new byte[1 << 16];
        try (InputStream is = p.getInputStream()) {
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        }
        int code = p.waitFor();

        byte[] raw = bo.toByteArray();
        // 留一点余量：ffmpeg 有时会因容器尾部异常返回非 0，但有数据就不算失败
        if (raw.length < 8) {
            String err = "";
            try {
                err = new String(readAll(p.getErrorStream()), "UTF-8").trim();
            } catch (Exception ignore) {
            }
            throw new Exception("解码失败（ffmpeg 退出码 " + code + "）："
                    + (err.length() > 300 ? err.substring(err.length() - 300) : err));
        }
        float[] out = new float[raw.length / 4];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.asFloatBuffer().get(out);
        return out;
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = is.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    // ------------------------------------------------------------ 写 WAV

    /**
     * 16bit / 立体声 WAV。**必须小端**：WAV 规范是小端，
     * Java 的 DataOutputStream 写的是大端，以前用它会写出「文件已损坏」的头。
     */
    private static void writeWav16(File out, float[] L, float[] R, int frames, int rate)
            throws IOException {
        long dataBytes = (long) frames * 2 * 2;
        if (dataBytes > 0xFFFFFFFFL - 64) throw new IOException("音频太长，超过 WAV 4GB 上限");
        try (OutputStream o = new java.io.BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            o.write("RIFF".getBytes("US-ASCII"));
            le(o, (int) (36 + dataBytes), 4);
            o.write("WAVE".getBytes("US-ASCII"));
            o.write("fmt ".getBytes("US-ASCII"));
            le(o, 16, 4);          // fmt 块长度
            le(o, 1, 2);           // PCM
            le(o, 2, 2);           // 声道数
            le(o, rate, 4);        // 采样率
            le(o, rate * 2 * 2, 4); // 字节率
            le(o, 4, 2);           // 块对齐
            le(o, 16, 2);          // 位深
            o.write("data".getBytes("US-ASCII"));
            le(o, (int) dataBytes, 4);

            byte[] block = new byte[2 * 2 * 4096];
            int i = 0;
            while (i < frames) {
                int cnt = Math.min(4096, frames - i);
                int b = 0;
                for (int k = 0; k < cnt; k++) {
                    int l = clamp(L[i + k]);
                    int r = clamp(R[i + k]);
                    block[b++] = (byte) (l & 0xFF);
                    block[b++] = (byte) ((l >> 8) & 0xFF);
                    block[b++] = (byte) (r & 0xFF);
                    block[b++] = (byte) ((r >> 8) & 0xFF);
                }
                o.write(block, 0, b);
                i += cnt;
            }
        }
    }

    private static int clamp(float v) {
        int x = Math.round(v * 32767f);
        if (x > 32767) return 32767;
        if (x < -32768) return -32768;
        return x;
    }

    private static void le(OutputStream o, int v, int n) throws IOException {
        for (int i = 0; i < n; i++) {
            o.write(v & 0xFF);
            v >>>= 8;
        }
    }
}
