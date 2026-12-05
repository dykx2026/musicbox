package com.dfy.rustplayer;

/**
 * 电脑端验证 MdxCore 的数学部分。
 *   1) FFT 解析解（输入 cos，峰值必须落在正确 bin 且幅度 = N/2）
 *   2) 整条 STFT→(恒等推理)→iSTFT 链路的还原度
 * 这两关不过，后面接真模型只会得到垃圾。
 */
public class MdxCoreTest {

    static int pass = 0, fail = 0;
    static void ok(boolean c, String msg) {
        if (c) { pass++; System.out.println("  [OK]   " + msg); }
        else { fail++; System.out.println("  [FAIL] " + msg); }
    }

    public static void main(String[] a) throws Exception {
        System.out.println("== 1. FFT 解析解");
        for (int n : new int[]{1024, 5120, 7680}) {
            int[] plan = MdxCore.splitFactor(n);
            float[][] tw = MdxCore.makeTwiddles(n, plan);
            System.out.println("  n_fft=" + n + "  M=" + plan[0] + ", 2^" + plan[1]);
            for (int k0 : new int[]{1, 7, 100, n / 2 - 1}) {
                float[] re = new float[n], im = new float[n];
                for (int i = 0; i < n; i++) re[i] = (float) Math.cos(2 * Math.PI * k0 * i / n);
                MdxCore.fft(re, im, n, plan, tw);
                double m1 = Math.hypot(re[k0], im[k0]) / (n / 2.0);
                double m2 = Math.hypot(re[n - k0], im[n - k0]) / (n / 2.0);
                double sp = 0;
                for (int k = 0; k < n; k++) {
                    if (k == k0 || k == n - k0) continue;
                    sp = Math.max(sp, Math.hypot(re[k], im[k]) / (n / 2.0));
                }
                ok(Math.abs(m1 - 1) < 1e-3 && Math.abs(m2 - 1) < 1e-3 && sp < 3e-2,
                        String.format("n=%d k0=%d 峰=%.5f/%.5f 杂散=%.1e", n, k0, m1, m2, sp));
            }
            float[] re = new float[n], im = new float[n], orig = new float[n];
            java.util.Random r = new java.util.Random(42);
            for (int i = 0; i < n; i++) { re[i] = r.nextFloat() * 2 - 1; orig[i] = re[i]; }
            MdxCore.fft(re, im, n, plan, tw);
            MdxCore.ifft(re, im, n, plan, tw);
            double e = 0;
            for (int i = 0; i < n; i++) e = Math.max(e, Math.abs(re[i] - orig[i]));
            ok(e < 1e-4, String.format("n=%d FFT→IFFT 往返误差 %.1e", n, e));
        }

        System.out.println("== 2. STFT → 恒等推理 → iSTFT 还原");
        for (int[] cfg : new int[][]{{7680, 3072, 44100}, {5120, 2560, 44100}}) {
            int nFft = cfg[0], dimF = cfg[1], sr = cfg[2];
            int len = sr * 5;                       // 5 秒，够跨好几个 chunk
            float[] pcm = new float[len * 2];
            for (int i = 0; i < len; i++) {
                double t = (double) i / sr;
                float v = (float) (0.35 * Math.sin(2 * Math.PI * 440 * t)
                        + 0.15 * Math.sin(2 * Math.PI * 60 * t)
                        + 0.05 * Math.sin(2 * Math.PI * 3000 * t));
                pcm[i * 2] = v;
                pcm[i * 2 + 1] = v * 0.8f;
            }
            MdxCore.Separator sep = new MdxCore.Separator(nFft, dimF, 1.0f);  // compensate=1 便于比较
            long t0 = System.currentTimeMillis();
            float[][] out = sep.run(pcm, len, in -> in, null);
            long dt = System.currentTimeMillis() - t0;
            double err = 0, ref = 0;
            for (int i = 0; i < len; i++) {
                err = Math.max(err, Math.abs(out[0][i] - pcm[i * 2]));
                err = Math.max(err, Math.abs(out[1][i] - pcm[i * 2 + 1]));
                ref = Math.max(ref, Math.abs(pcm[i * 2]));
            }
            // 边缘 n_fft 内的样本受零填充影响，单独看中间段
            double errMid = 0;
            for (int i = nFft; i < len - nFft; i++) {
                errMid = Math.max(errMid, Math.abs(out[0][i] - pcm[i * 2]));
                errMid = Math.max(errMid, Math.abs(out[1][i] - pcm[i * 2 + 1]));
            }
            System.out.printf("  n_fft=%d dim_f=%d  %dms%n", nFft, dimF, dt);
            ok(errMid < 2e-3 * ref, String.format("中段还原误差 %.2e（峰值 %.3f，耗时 %dms）", errMid, ref, dt));
            ok(err < 0.35 * ref, String.format("整段误差 %.2e（含零填充边缘）", err));
        }

        System.out.println();
        System.out.println(fail == 0 ? ("ALL_PASS (" + pass + " 项)") : ("FAILED " + fail + "/" + (pass + fail)));
        if (fail != 0) System.exit(1);
    }
}
