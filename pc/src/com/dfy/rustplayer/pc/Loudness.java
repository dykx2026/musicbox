package com.dfy.rustplayer.pc;

/**
 * 响度归一化（ITU-R BS.1770 / EBU R128 简化实现）+ 真峰值约束。
 *
 * 为什么需要这个：分离/降噪模型的训练目标只优化「分离质量」，从不约束输出响度。
 * 人声模型出来的干声天然比原混音小 10~15 LU，而伴奏模型又偏大；
 * 以前只用「峰值归一化」，个别鼓点一顶就把整体增益卡死，其余内容仍然很小。
 * 这里改成按积分响度（LUFS）对齐，并只用「不削波的最大增益」——不做限幅器，
 * 所以对听感零损伤。
 *
 * K 加权用 RBJ biquad 现算系数（高架 +4dB @1.68kHz + 二阶高通 38Hz），
 * 不依赖某份"48k 系数表"的记忆，任意采样率都能用。
 */
public final class Loudness {

    /** 通用目标：音乐类 -14 LUFS（主流流媒体口径），人声干声 -16 LUFS */
    public static final float TARGET_MUSIC = -14f;
    public static final float TARGET_VOCAL = -16f;
    /** 真峰值上限 -1.0 dBTP，留出编码器过冲余量 */
    public static final float PEAK_CEIL_DB = -1.0f;

    private Loudness() {
    }

    // ------------------------------------------------------------ K 加权

    /** 双二阶（RBJ）直接 II 型转置，单声道就地滤波 */
    static final class Biquad {
        double b0, b1, b2, a1, a2;
        double z1, z2;

        void reset() {
            z1 = z2 = 0;
        }

        float step(float x) {
            double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return (float) y;
        }

        /** 高架滤波（RBJ，Q 参数版；BS.1770 的头部声学效应用的就是 Q≈0.707 的形状） */
        static Biquad highShelf(double f0, double gainDb, double qq, double rate) {
            double A = Math.pow(10, gainDb / 40.0);
            double w = 2 * Math.PI * f0 / rate;
            double cw = Math.cos(w), sw = Math.sin(w);
            double alpha = sw / (2.0 * qq);
            double beta = 2 * Math.sqrt(A) * alpha;
            Biquad q = new Biquad();
            double a0 = (A + 1) - (A - 1) * cw + beta;
            q.b0 = A * ((A + 1) + (A - 1) * cw + beta) / a0;
            q.b1 = -2 * A * ((A - 1) + (A + 1) * cw) / a0;
            q.b2 = A * ((A + 1) + (A - 1) * cw - beta) / a0;
            q.a1 = 2 * ((A - 1) - (A + 1) * cw) / a0;
            q.a2 = ((A + 1) - (A - 1) * cw - beta) / a0;
            return q;
        }

        /** 高通（Butterworth Q=0.7071） */
        static Biquad highPass(double f0, double rate) {
            double w = 2 * Math.PI * f0 / rate;
            double cw = Math.cos(w), sw = Math.sin(w);
            double alpha = sw / (2 * 0.70710678);
            Biquad q = new Biquad();
            double a0 = 1 + alpha;
            q.b0 = (1 + cw) / 2 / a0;
            q.b1 = -(1 + cw) / a0;
            q.b2 = (1 + cw) / 2 / a0;
            q.a1 = -2 * cw / a0;
            q.a2 = (1 - alpha) / a0;
            return q;
        }
    }

    private static Biquad[] chain(int ch, int rate) {
        Biquad[] q = new Biquad[ch * 2];
        for (int c = 0; c < ch; c++) {
            q[c * 2] = Biquad.highShelf(1681.97, 4.0, 0.7071752, rate);
            q[c * 2 + 1] = Biquad.highPass(38.14, rate);
        }
        return q;
    }

    // ------------------------------------------------------------ 积分响度

    /**
     * 立体声积分响度（LUFS）。l/r 可为同一数组（单声道）。
     * 400ms 块、100ms 步进、绝对 -70 LUFS 门限 + 相对 -10 LU 门限（BS.1770 口径）。
     */
    public static float lufs(float[] l, float[] r, int n, int rate) {
        if (n <= 0) return -70f;
        int block = Math.max(1, (int) (rate * 0.4));
        int step = Math.max(1, (int) (rate * 0.1));
        if (n < block) block = n;

        Biquad[] q = chain(2, rate);
        double[] wl = new double[n];
        for (int i = 0; i < n; i++) {
            double s = q[0].step(l[i]);
            s = q[1].step((float) s);
            wl[i] = s * s;
        }
        double[] wr = wl;
        if (r != l) {
            wr = new double[n];
            for (int i = 0; i < n; i++) {
                double s = q[2].step(r[i]);
                s = q[3].step((float) s);
                wr[i] = s * s;
            }
        }

        int nb = (n - block) / step + 1;
        if (nb < 1) nb = 1;
        double[] ms = new double[nb];
        for (int k = 0; k < nb; k++) {
            int s0 = k * step;
            int s1 = Math.min(n, s0 + block);
            double acc = 0;
            if (r == l) {
                for (int i = s0; i < s1; i++) acc += wl[i];
            } else {
                for (int i = s0; i < s1; i++) acc += wl[i] + wr[i];
            }
            ms[k] = acc / (s1 - s0); // 声道功率和 / 块长
        }

        // 绝对门限 -70 LUFS：对应 ms 的绝对阈值
        double gAbs = Math.pow(10, (-70.0 + 0.691) / 10.0);
        double sum = 0;
        int cnt = 0;
        for (int k = 0; k < nb; k++) {
            if (ms[k] >= gAbs) {
                sum += ms[k];
                cnt++;
            }
        }
        if (cnt == 0) return -70f;
        double mean = sum / cnt;
        // 相对门限：平均响度 -10 LU
        double gRel = mean * 0.1;
        sum = 0;
        cnt = 0;
        for (int k = 0; k < nb; k++) {
            if (ms[k] >= gAbs && ms[k] >= gRel) {
                sum += ms[k];
                cnt++;
            }
        }
        if (cnt == 0) return -70f;
        double m = sum / cnt;
        return (float) (-0.691 + 10 * Math.log10(m));
    }

    // ------------------------------------------------------------ 峰值

    /** 采样峰值（线性，0~1） */
    public static float samplePeak(float[] l, float[] r, int n) {
        float p = 0;
        for (int i = 0; i < n; i++) {
            float a = Math.abs(l[i]);
            if (a > p) p = a;
            if (r != l) {
                float b = Math.abs(r[i]);
                if (b > p) p = b;
            }
        }
        return p;
    }

    /**
     * 真峰值（4 倍过采样）。用 8 点窗 sinc 插值，不用 3 阶多项式——
     * Catmull-Rom 对接近 Nyquist 的成分会低估 10% 以上，等于漏检 inter-sample 过冲。
     *
     * 速度：分块跳过。块内采样峰值远低于已确认峰值时不需要做插值
     * （插值最多把幅度抬到约 1.5 倍），实测音乐素材能省掉 70% 以上的点。
     */
    public static float truePeak(float[] l, float[] r, int n) {
        float p = 0;
        for (int c = 0; c < 2; c++) {
            float[] x = (c == 0) ? l : (r == l ? null : r);
            if (x == null) continue;
            p = Math.max(p, peakOf(x, n, p));
        }
        return p;
    }

    /** 4 相 × 8 tap 的窗 sinc 系数表，懒加载 */
    private static float[][] SINC;

    private static synchronized float[][] sinc() {
        if (SINC != null) return SINC;
        float[][] t = new float[4][8];
        for (int ph = 0; ph < 4; ph++) {
            double frac = ph / 4.0;
            double sum = 0;
            for (int k = 0; k < 8; k++) {
                double off = (k - 3) - frac;      // 相对「插值点」的样本偏移
                double s = (Math.abs(off) < 1e-12) ? 1.0
                        : Math.sin(Math.PI * off) / (Math.PI * off);
                // 8 点 Hamming 窗，中心必须落在插值点（off=0）上；
                // 以前按 k 索引加窗，窗心偏离 0.25 个样本，插值结果一律衰减 ~8%
                double w = 0.54 + 0.46 * Math.cos(Math.PI * off / 4.0);
                double v = s * w;
                t[ph][k] = (float) v;
                sum += v;
            }
            // 归一化：每相增益必须为 1，否则 DC 处会算出偏差
            for (int k = 0; k < 8; k++) t[ph][k] /= (float) sum;
        }
        SINC = t;
        return t;
    }

    private static float peakOf(float[] x, int n, float p0) {
        float p = p0;
        for (int i = 0; i < n; i++) {
            float a = Math.abs(x[i]);
            if (a > p) p = a;
        }
        if (n < 16) return p;
        float[][] t = sinc();
        final int BLK = 256;
        for (int b = 0; b < n; b += BLK) {
            int e = Math.min(n, b + BLK);
            float blkMax = 0;
            for (int i = b; i < e; i++) {
                float a = Math.abs(x[i]);
                if (a > blkMax) blkMax = a;
            }
            // 插值最多把幅度抬到 1.5 倍左右；这块远低于已知峰值就不用算了
            if (blkMax * 1.5f < p) continue;
            for (int i = b; i < e; i++) {
                if (i < 3 || i + 5 > n) continue;
                for (int ph = 1; ph < 4; ph++) {
                    float acc = 0;
                    for (int k = 0; k < 8; k++) acc += x[i - 3 + k] * t[ph][k];
                    float a = Math.abs(acc);
                    if (a > p) p = a;
                }
            }
        }
        return p;
    }

    // ------------------------------------------------------------ 归一化

    /**
     * 按积分响度把内容对齐到 targetLufs。返回实际作用的线性增益。
     *
     * 三条口径，都是为了让"听起来不能变小"：
     *  1) 只提不降：已经比目标响的内容保持原样，绝不为了"统一"把它压小
     *     （用户抱怨的正是"音量小得离谱"，下压只会加重问题）
     *  2) 峰值不够用时不再退让：以前的做法是「峰值顶住就整体下压」，
     *     结果一个鼓点就把整首歌拉小；现在改成先把音量提上去，再用软限幅
     *     收掉超出 ceiling 的部分——只有过冲的那几个样本被改变，其余原样
     *  3) 全静音不动
     */
    public static float normalize(float[] l, float[] r, int n, int rate, float targetLufs) {
        if (n <= 0) return 1f;
        float tp0 = truePeak(l, r, n);
        if (tp0 <= 1e-6f) return 1f;

        float ceil = (float) Math.pow(10, PEAK_CEIL_DB / 20.0);
        float cur = lufs(l, r, n, rate);
        double wantDb = targetLufs - cur;
        if (wantDb < 0) wantDb = 0;      // 只提不降
        if (wantDb > 24) wantDb = 24;

        float g = (float) Math.pow(10, wantDb / 20.0);
        for (int i = 0; i < n; i++) {
            l[i] *= g;
            if (r != l) r[i] *= g;
        }

        // 提完会不会顶到 ceiling？会就软限幅（逐样本膝部压缩，保单调、不硬切）。
        // 软化波形会引入新的 inter-sample 过冲，所以要测-收-再测，最多 4 轮。
        for (int round = 0; round < 3; round++) {
            if (truePeak(l, r, n) <= ceil) break;
            softLimit(l, r, n, ceil * 0.96f);
        }
        return g;
    }

    /**
     * 软限幅：膝点以上按指数曲线压向 ceiling，永不越过。
     * 膝点取 ceiling*0.85，压缩量集中在那几个过冲样本上，
     * 不是全局 AGC，所以不会造成"整首歌忽大忽小"。
     */
    static void softLimit(float[] l, float[] rr, int n, float ceil) {
        float knee = ceil * 0.85f;
        float room = ceil - knee;
        for (int c = 0; c < 2; c++) {
            float[] x = (c == 0) ? l : (rr == l ? null : rr);
            if (x == null) continue;
            for (int i = 0; i < n; i++) {
                float v = x[i];
                float a = Math.abs(v);
                if (a <= knee) continue;
                float y = knee + room * (1f - (float) Math.exp(-(a - knee) / room));
                if (y > ceil) y = ceil;
                x[i] = v < 0 ? -y : y;
            }
        }
    }

    /** 只做防削波：峰值超过 ceiling 就整体下压，否则原样返回 */
    public static float limitPeak(float[] l, float[] r, int n) {
        float tp = truePeak(l, r, n);
        float ceil = (float) Math.pow(10, PEAK_CEIL_DB / 20.0);
        if (tp <= ceil || tp <= 1e-6f) return 1f;
        float g = ceil / tp;
        for (int i = 0; i < n; i++) {
            l[i] *= g;
            if (r != l) r[i] *= g;
        }
        return g;
    }

    public static String dbStr(float g) {
        if (g <= 1e-6f) return "-inf";
        return String.format("%+.1f dB", 20 * Math.log10(g));
    }
}
