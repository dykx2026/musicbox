package com.dfy.rustplayer;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * Android 侧封装：从 assets 读 UVR 官方 MDX 模型，用 ONNX Runtime 跑推理。
 * 数学部分全在 MdxCore（电脑上已验证过），这里只负责模型加载与生命周期。
 *
 * 模型文件（assets/mdx/）：
 *   VOC  : UVR-MDX-NET-Voc_FT.onnx    66.8MB  n_fft 7680 dim_f 3072 comp 1.021
 *   INST : UVR-MDX-NET-Inst_HQ_4.onnx 59.1MB  n_fft 5120 dim_f 2560 comp 1.019
 *
 * 内存注意：一个 session 加载后常驻 150MB 上下，两个同时开会把中低端机拖死。
 * 所以这里只缓存「最近用过的那个」，换档位时把旧的关掉。
 */
public final class MdxSep {

    public static final int VOC = 0;    // 只留人声
    public static final int INST = 1;   // 只留背景（伴奏）

    private static final String[] FILES = {
            "mdx/UVR-MDX-NET-Voc_FT.onnx",
            "mdx/UVR-MDX-NET-Inst_HQ_4.onnx",
    };
    private static final int[] NFFT = {7680, 5120};
    private static final int[] DIMF = {3072, 2560};
    private static final float[] COMP = {1.021f, 1.019f};

    private static OrtEnvironment env;
    private static OrtSession sess;
    private static int sessKind = -1;

    private MdxSep() {}

    public static boolean available() {
        return android.os.Build.SUPPORTED_64_BIT_ABIS.length > 0;
    }

    private static synchronized OrtSession session(Context ctx, int kind) throws Exception {
        if (sess != null && sessKind == kind) return sess;
        closeQuietly();
        if (env == null) env = OrtEnvironment.getEnvironment();
        byte[] model = readAsset(ctx, FILES[kind]);
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        // 模型是算力密集型，之前只给到 min(4, n/2)，实测 PC 上 4→8 线程还有 17% 收益，
        // 手机上核心数更多，给到 n-1（留一个给界面和音频播放，避免卡顿）。
        int n = Runtime.getRuntime().availableProcessors();
        int threads = Math.max(2, Math.min(8, n - 1));
        so.setIntraOpNumThreads(threads);
        so.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        // NNAPI：能用则用（走 DSP/NPU），不支持的话 ORT 会自动回退到 CPU，不会失败。
        // 放在这里而不是全局，是因为部分机型 NNAPI 对 Conv2d 的支持不完整，回退后会多一层包装。
        try {
            so.addNnapi();
        } catch (Throwable ignore) {
            // 没有 NNAPI 或版本不匹配都无所谓
        }
        sess = env.createSession(model, so);
        sessKind = kind;
        model = null;
        return sess;
    }

    public static synchronized void closeQuietly() {
        if (sess != null) {
            try { sess.close(); } catch (Throwable ignored) {}
            sess = null;
            sessKind = -1;
        }
    }

    private static byte[] readAsset(Context ctx, String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(70 * 1024 * 1024);
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            return bo.toByteArray();
        }
    }

    /**
     * 分离主流程。pcm 是交错立体声 float，返回 {L, R}。
     * kind = VOC 得人声，kind = INST 得伴奏。
     */
    public static float[][] separate(Context ctx, float[] pcm, int len, int kind,
                                     final Progress cb) throws Exception {
        final OrtSession s = session(ctx, kind);
        final int dimF = DIMF[kind];
        final MdxCore.Separator sep = new MdxCore.Separator(NFFT[kind], dimF, COMP[kind]);
        return sep.run(pcm, len, new MdxCore.Infer() {
            @Override
            public float[] run(float[] input) throws Exception {
                long[] shape = {1, 4, dimF, MdxCore.DIM_T};
                try (OnnxTensor t = OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(input), shape);
                     OrtSession.Result r = s.run(java.util.Collections.singletonMap("input", t))) {
                    OnnxTensor ot = (OnnxTensor) r.get(0);
                    float[] out = new float[input.length];
                    ot.getFloatBuffer().get(out);
                    return out;
                }
            }
        }, new MdxCore.Progress() {
            @Override
            public void onProgress(int done, int total) {
                if (cb != null) cb.onProgress(done, total);
            }
        });
    }

    /** 交错立体声线性重采样（模型固定吃 44.1k） */
    public static float[] resampleLinear(float[] in, int frames, int fromRate, int toRate) {
        if (fromRate == toRate) return in;
        double st = (double) fromRate / (double) toRate;
        int outN = (int) (frames / st);
        float[] out = new float[outN * 2];
        for (int i = 0; i < outN; i++) {
            double p = i * st;
            int i0 = (int) p;
            if (i0 >= frames - 1) i0 = Math.max(0, frames - 2);
            float w = (float) (p - i0);
            for (int c = 0; c < 2; c++) {
                float a = in[i0 * 2 + c], b = in[(i0 + 1) * 2 + c];
                out[i * 2 + c] = a * (1f - w) + b * w;
            }
        }
        return out;
    }

    public interface Progress { void onProgress(int done, int total); }
}
