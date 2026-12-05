package com.dfy.rustplayer.pc;

/**
 * MDX-Net 音源分离核心（纯 Java，不依赖 Android，可在电脑上直接跑）。
 *
 * 模型是 UVR 官方权重：
 *   voc  : UVR-MDX-NET-Voc_FT.onnx    n_fft=7680  dim_f=3072  compensate=1.021
 *   inst : UVR-MDX-NET-Inst_HQ_4.onnx n_fft=5120  dim_f=2560  compensate=1.019
 *
 * 参数不是猜的：电脑上用 numpy + onnxruntime 跑过参考实现，实测
 *   人声三频段保留 0.0 dB、贝斯压掉 71.7 dB、镲片压掉 41.2 dB。
 *
 * STFT 规范（UVR mdx_separator.py）：hop=1024、hann 窗、两侧各补 n_fft/2 个零、
 *   只取前 dim_f 个 bin、4 个平面顺序 [L实, L虚, R实, R虚]、
 *   chunk 256 帧 / 步进 128 帧、模型给 target stem，另一路 = 原信号 − stem×compensate。
 *
 * 关键点：hann(256) 满足 w[i] + w[i+128] = 1，所以相邻 chunk 重叠区的两帧权重和恒为 1，
 * 直接把「谱×权重」累加即可；只被覆盖一次的帧（首块前 128、末块后 128）权重取 1。
 *
 * n_fft 都不是 2 的幂（7680=15·2^9，5120=5·2^10），所以自己写混合基 FFT。
 */
public final class MdxCore {

    public static final int HOP = 1024;
    public static final int DIM_T = 256;
    public static final int STEP = DIM_T / 2;

    private MdxCore() {}

    // ------------------------------------------------------------ FFT

    /** N = M · 2^k，返回 {M, k} */
    static int[] splitFactor(int n) {
        int k = 0, m = n;
        while ((m & 1) == 0 && m > 1) { m >>= 1; k++; }
        if (m * (1 << k) != n) throw new IllegalArgumentException("n_fft 不是 M·2^k: " + n);
        return new int[]{m, k};
    }

    static void radix2(float[] re, float[] im, int n, float[] twRe, float[] twIm) {
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                float t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >> 1, st = n / len;
            for (int i = 0; i < n; i += len) {
                for (int j = 0; j < half; j++) {
                    float wr = twRe[j * st], wi = twIm[j * st];
                    int a = i + j, b = a + half;
                    float xr = re[b] * wr - im[b] * wi;
                    float xi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr;        im[a] += xi;
                }
            }
        }
    }

    static void fft(float[] re, float[] im, int n, int[] plan, float[][] tw) {
        int m = plan[0], p = 1 << plan[1];
        if (m == 1) { radix2(re, im, n, tw[0], tw[1]); return; }

        float[] tR = new float[p], tI = new float[p];
        float[] sR = new float[n], sI = new float[n];
        for (int n1 = 0; n1 < m; n1++) {
            for (int n2 = 0; n2 < p; n2++) { tR[n2] = re[n1 + m * n2]; tI[n2] = im[n1 + m * n2]; }
            radix2(tR, tI, p, tw[0], tw[1]);
            System.arraycopy(tR, 0, sR, n1 * p, p);
            System.arraycopy(tI, 0, sI, n1 * p, p);
        }
        for (int n1 = 0; n1 < m; n1++) {
            for (int k1 = 0; k1 < p; k1++) {
                int a = n1 * p + k1, t = a * 2;
                float wr = tw[2][t], wi = tw[2][t + 1];
                float ar = sR[a], ai = sI[a];
                sR[a] = ar * wr - ai * wi;
                sI[a] = ar * wi + ai * wr;
            }
        }
        float[] yr = new float[m], yi = new float[m];
        for (int k1 = 0; k1 < p; k1++) {
            for (int n1 = 0; n1 < m; n1++) { yr[n1] = sR[n1 * p + k1]; yi[n1] = sI[n1 * p + k1]; }
            for (int k2 = 0; k2 < m; k2++) {
                float ar = 0, ai = 0;
                for (int n1 = 0; n1 < m; n1++) {
                    int idx = (int) (((long) n1 * k2) % m) * 2;
                    float wr = tw[4][idx], wi = tw[4][idx + 1];
                    float xr = yr[n1], xi = yi[n1];
                    ar += xr * wr - xi * wi;
                    ai += xr * wi + xi * wr;
                }
                int o = k1 + p * k2;
                re[o] = ar; im[o] = ai;
            }
        }
    }

    static void ifft(float[] re, float[] im, int n, int[] plan, float[][] tw) {
        for (int i = 0; i < n; i++) im[i] = -im[i];
        fft(re, im, n, plan, tw);
        float inv = 1f / n;
        for (int i = 0; i < n; i++) { re[i] *= inv; im[i] = -im[i] * inv; }
    }

    static float[][] makeTwiddles(int n, int[] plan) {
        int p = 1 << plan[1], m = plan[0];
        float[] r2re = new float[Math.max(1, p / 2)], r2im = new float[Math.max(1, p / 2)];
        for (int i = 0; i < p / 2; i++) {
            double a = -2 * Math.PI * i / p;
            r2re[i] = (float) Math.cos(a); r2im[i] = (float) Math.sin(a);
        }
        float[] mix = new float[n * 2];
        for (int n1 = 0; n1 < m; n1++) {
            for (int k1 = 0; k1 < p; k1++) {
                double a = -2 * Math.PI * ((double) n1 * k1 % n) / n;
                int idx = (n1 * p + k1) * 2;
                mix[idx] = (float) Math.cos(a); mix[idx + 1] = (float) Math.sin(a);
            }
        }
        float[] mt = new float[m * 2];
        for (int i = 0; i < m; i++) {
            double a = -2 * Math.PI * i / m;
            mt[i * 2] = (float) Math.cos(a); mt[i * 2 + 1] = (float) Math.sin(a);
        }
        return new float[][]{r2re, r2im, mix, mix, mt};
    }

    static float[] hann(int n) {
        float[] w = new float[n];
        for (int i = 0; i < n; i++) w[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / n));
        return w;
    }

    // ------------------------------------------------------------ 推理抽象

    /** 一次模型调用：in/out 都是 [4 × dimF × 256] 连续 float */
    public interface Infer { float[] run(float[] input) throws Exception; }

    public interface Progress { void onProgress(int done, int total); }

    // ------------------------------------------------------------ 分离器

    public static final class Separator {
        public final int nFft, dimF;
        public final float compensate;
        final int[] plan;
        final float[][] tw;
        final float[] win, winT;
        final float[] fr, fi;
        // 每块要提取两路 [dimF×DIM_T×2] 的谱，单块 6MB 上下；
        // 原来每块 new 两次，一首歌下来几十次大对象分配，GC 抖动明显。这里复用。
        float[] bufL, bufR;

        public Separator(int nFft, int dimF, float compensate) {
            this.nFft = nFft; this.dimF = dimF; this.compensate = compensate;
            this.plan = splitFactor(nFft);
            this.tw = makeTwiddles(nFft, plan);
            this.win = hann(nFft);
            this.winT = hann(DIM_T);
            this.fr = new float[nFft];
            this.fi = new float[nFft];
        }

        /**
         * pcm 交错立体声 [len*2]，返回 {L,R}。整段按峰值归一化后处理，
         * 结果乘 compensate 与峰值还原（UVR 的做法）。
         */
        public float[][] run(float[] pcm, int len, Infer infer, Progress cb) throws Exception {
            float peak = 0;
            for (int i = 0; i < len * 2; i++) peak = Math.max(peak, Math.abs(pcm[i]));
            float norm = peak > 1.0f ? 1.0f / peak : 1.0f;

            int pad = nFft / 2;
            int total = len + nFft;
            float[] outL = new float[total], outR = new float[total];

            int nfr = 1 + len / HOP;
            int nChunk = Math.max(1, (nfr + STEP - 1) / STEP);
            float[] pendL = null, pendR = null;
            int pendBase = 0;

            if (bufL == null) {
                bufL = new float[dimF * DIM_T * 2];
                bufR = new float[dimF * DIM_T * 2];
            }

            for (int k = 0; k < nChunk; k++) {
                int st = k * STEP;
                float[] inp = analyze(pcm, len, st, norm);
                float[] outp = infer.run(inp);
                float[] curL = extract(outp, 0, bufL);
                float[] curR = (outp.length >= 4 * dimF * DIM_T) ? extract(outp, 2, bufR) : curL;

                if (k == 0) {
                    for (int f = 0; f < STEP; f++) {
                        synth(curL, DIM_T, f, 1f, f, outL);
                        synth(curR, DIM_T, f, 1f, f, outR);
                    }
                } else {
                    for (int f = 0; f < STEP; f++) {
                        int gf = pendBase + f;
                        if (gf >= nfr) break;
                        float wPrev = winT[STEP + f], wCur = winT[f];
                        synth(pendL, STEP, f, wPrev, gf, outL);
                        synth(pendR, STEP, f, wPrev, gf, outR);
                        synth(curL, DIM_T, f, wCur, gf, outL);
                        synth(curR, DIM_T, f, wCur, gf, outR);
                    }
                }
                if (pendL == null) { pendL = new float[dimF * STEP * 2]; pendR = new float[dimF * STEP * 2]; }
                for (int f = 0; f < STEP; f++) {
                    copyFrame(curL, STEP + f, pendL, f);
                    copyFrame(curR, STEP + f, pendR, f);
                }
                pendBase = st + STEP;
                if (cb != null) cb.onProgress(k + 1, nChunk);
            }
            if (pendL != null) {
                for (int f = 0; f < STEP; f++) {
                    int gf = pendBase + f;
                    if (gf >= nfr) break;
                    synth(pendL, STEP, f, 1f, gf, outL);
                    synth(pendR, STEP, f, 1f, gf, outR);
                }
            }

            // 样本级归一化：win² 的重叠和只跟帧位置有关，两个声道一样，独立算一遍
            float[] ws = new float[total];
            for (int g = 0; g < nfr; g++) {
                long s0 = (long) g * HOP;
                for (int i = 0; i < nFft; i++) {
                    long p = s0 + i;
                    if (p >= 0 && p < total) ws[(int) p] += win[i] * win[i];
                }
            }

            float[] rl = new float[len], rr = new float[len];
            float g = (peak > 1.0f ? peak : 1.0f) * compensate;
            for (int i = 0; i < len; i++) {
                int p = i + pad;
                float w = ws[p];
                if (w < 1e-6f) w = 1e-6f;
                rl[i] = outL[p] / w * g;
                rr[i] = outR[p] / w * g;
            }
            return new float[][]{rl, rr};
        }

        float[] analyze(float[] pcm, int len, int startFrame, float norm) {
            float[] dst = new float[4 * dimF * DIM_T];
            for (int f = 0; f < DIM_T; f++) {
                long s0 = (long) (startFrame + f) * HOP - (long) (nFft / 2);
                for (int ch = 0; ch < 2; ch++) {
                    for (int i = 0; i < nFft; i++) {
                        long p = s0 + i;
                        float v = (p >= 0 && p < len) ? pcm[(int) p * 2 + ch] * norm : 0f;
                        fr[i] = (float) (v * win[i]);
                        fi[i] = 0f;
                    }
                    fft(fr, fi, nFft, plan, tw);
                    int br = (ch * 2) * dimF * DIM_T, bi = (ch * 2 + 1) * dimF * DIM_T;
                    for (int b = 0; b < dimF; b++) {
                        dst[br + b * DIM_T + f] = fr[b];
                        dst[bi + b * DIM_T + f] = fi[b];
                    }
                }
            }
            return dst;
        }

        /** plane=0 取 L、plane=2 取 R；结果写进外部缓冲（避免每块分配 6MB） */
        float[] extract(float[] src, int plane, float[] o) {
            if (plane + 1 >= 4) return null;
            if (o.length < dimF * DIM_T * 2) return null;
            int br = plane * dimF * DIM_T, bi = (plane + 1) * dimF * DIM_T;
            for (int b = 0; b < dimF; b++) {
                for (int f = 0; f < DIM_T; f++) {
                    int d = (b * DIM_T + f) * 2;
                    o[d] = src[br + b * DIM_T + f];
                    o[d + 1] = src[bi + b * DIM_T + f];
                }
            }
            return o;
        }

        void copyFrame(float[] src, int f, float[] dst, int dIdx) {
            for (int b = 0; b < dimF; b++) {
                int s = (b * DIM_T + f) * 2, d = (b * STEP + dIdx) * 2;
                dst[d] = src[s]; dst[d + 1] = src[s + 1];
            }
        }

        /** 取第 f 帧谱 × weight，IFFT 后 OLA 到 globalFrame */
        void synth(float[] spec, int stride, int f, float weight, int globalFrame, float[] out) {
            java.util.Arrays.fill(fr, 0f);
            java.util.Arrays.fill(fi, 0f);
            int half = nFft / 2;
            for (int b = 0; b < dimF; b++) {
                int s = (b * stride + f) * 2;
                float r = spec[s] * weight, i = spec[s + 1] * weight;
                fr[b] = r;
                fi[b] = i;
                if (b > 0 && b < half) { fr[nFft - b] = r; fi[nFft - b] = -i; }
            }
            fi[0] = 0f;
            ifft(fr, fi, nFft, plan, tw);
            long s0 = (long) globalFrame * HOP;
            for (int i = 0; i < nFft; i++) {
                long p = s0 + i;
                if (p < 0 || p >= out.length) continue;
                out[(int) p] += fr[i] * win[i];
            }
        }
    }
}
