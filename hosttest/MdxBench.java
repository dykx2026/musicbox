package com.dfy.rustplayer;

import ai.onnxruntime.*;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;

/**
 * 基准：把 MDX 一次处理的时间拆成「模型推理」和「FFT/OLA」两部分，
 * 用来决定提速该往哪边使劲。纯电脑端，不涉及手机。
 *
 * 用法：java MdxBench <模型> <nFft> <dimF> <comp> <音频秒数>
 */
public class MdxBench {

    public static void main(String[] a) throws Exception {
        String model = a[0];
        int nFft = Integer.parseInt(a[1]);
        int dimF = Integer.parseInt(a[2]);
        float comp = Float.parseFloat(a[3]);
        double seconds = Double.parseDouble(a[4]);

        int len = (int) (44100 * seconds);
        float[] pcm = music(len);

        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        int th = Integer.parseInt(System.getProperty("threads", "4"));
        so.setIntraOpNumThreads(th);
        so.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        OrtSession sess = env.createSession(Files.readAllBytes(Paths.get(model)), so);

        int nfr = 1 + len / MdxCore.HOP;
        int nChunk = Math.max(1, (nfr + MdxCore.STEP - 1) / MdxCore.STEP);
        System.out.printf("len=%.1fs  frames=%d  chunks=%d  threads=%d  nFft=%d dimF=%d%n",
                seconds, nfr, nChunk, th, nFft, dimF);

        // ---- 1) 纯推理：单块耗时（跑 5 次取平均）
        float[] in = new float[4 * dimF * MdxCore.DIM_T];
        for (int i = 0; i < in.length; i++) in[i] = (float) Math.sin(i * 0.001) * 0.1f;
        long[] shape = {1, 4, dimF, MdxCore.DIM_T};
        MdxCore.Infer infer = new MdxCore.Infer() {
            public float[] run(float[] x) throws Exception {
                try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), shape);
                     OrtSession.Result r = sess.run(Collections.singletonMap("input", t))) {
                    OnnxTensor ot = (OnnxTensor) r.get(0);
                    float[] o = new float[x.length];
                    ot.getFloatBuffer().get(o);
                    return o;
                }
            }
        };
        infer.run(in); // warmup
        long t = System.nanoTime();
        int n = 5;
        for (int i = 0; i < n; i++) infer.run(in);
        double inferMs = (System.nanoTime() - t) / 1e6 / n;
        System.out.printf("infer : %8.1f ms/chunk%n", inferMs);

        // ---- 2) 纯 FFT/OLA：恒等推理，完全不碰模型
        MdxCore.Separator sep = new MdxCore.Separator(nFft, dimF, comp);
        MdxCore.Infer ident = new MdxCore.Infer() {
            public float[] run(float[] x) { return x.clone(); }
        };
        sep.run(pcm, Math.min(len, 44100 * 5), ident, null); // warmup，短一点
        long t2 = System.nanoTime();
        sep.run(pcm, len, ident, null);
        double dspMs = (System.nanoTime() - t2) / 1e6;
        System.out.printf("dsp   : %8.1f ms total  (%.1f ms/chunk)%n", dspMs, dspMs / nChunk);

        // ---- 3) 整段真实处理
        long t3 = System.nanoTime();
        sep.run(pcm, len, infer, null);
        double allMs = (System.nanoTime() - t3) / 1e6;
        System.out.printf("total : %8.1f ms  -> %.2fs 音频用 %.2fs（%.2fx 实时）%n",
                allMs, seconds, allMs / 1000.0, seconds / (allMs / 1000.0));
        System.out.printf("占比  : 推理 %.0f%%   DSP %.0f%%%n",
                inferMs * nChunk / allMs * 100, dspMs / allMs * 100);
    }

    /** 造一段类音乐信号：和弦 + 节奏 + 噪声底，避免纯正弦被模型当噪声 */
    static float[] music(int len) {
        float[] p = new float[len * 2];
        double[] f = {110, 220, 277, 330, 440, 880, 1760, 3520};
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < len; i++) {
            double t = i / 44100.0;
            double env = 0.55 + 0.45 * Math.sin(2 * Math.PI * 1.7 * t);
            double s = 0;
            for (int k = 0; k < f.length; k++) {
                s += Math.sin(2 * Math.PI * f[k] * t + k) * (0.9 / (k + 1));
            }
            s *= env * 0.12;
            s += (rnd.nextDouble() - 0.5) * 0.01;
            p[i * 2] = (float) s;
            p[i * 2 + 1] = (float) (s * 0.92 + Math.sin(2 * Math.PI * 660 * t) * 0.02);
        }
        return p;
    }

}

