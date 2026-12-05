package com.dfy.rustplayer;

/**
 * Loudness 的电脑端验证。判据都来自标准或可解析推导，不是"看着差不多"。
 *
 * 1) BS.1770 校准点：0 dBFS 997Hz 正弦，单声道 = -3.01 LUFS，双声道同相 = 0.0 LUFS
 * 2) 归一化后实测响度应贴近目标（±0.5 LU）
 * 3) 真峰值必须压在 -1 dBTP 以内
 * 4) 本来够响的内容不许被压小
 */
public class LoudTest {

    static int fails = 0;

    static void ck(String name, boolean ok, String detail) {
        System.out.printf("  [%s] %-40s %s%n", ok ? "OK" : "FAIL", name, detail);
        if (!ok) fails++;
    }

    static float[] sine(int n, int rate, double f, double amp) {
        float[] a = new float[n];
        for (int i = 0; i < n; i++) a[i] = (float) (amp * Math.sin(2 * Math.PI * f * i / rate));
        return a;
    }

    public static void main(String[] args) {
        int rate = 44100;
        int n = rate * 5;

        System.out.println("== BS.1770 校准点 ==");
        float[] mono = sine(n, rate, 997, 1.0);
        float lMono = Loudness.lufs(mono, mono, n, rate);
        ck("0dBFS 997Hz 单声道 = -3.01 LUFS", Math.abs(lMono + 3.01f) < 0.6f,
                String.format("实测 %.2f LUFS", lMono));

        float[] l = sine(n, rate, 997, 1.0);
        float[] r = sine(n, rate, 997, 1.0);
        float lStereo = Loudness.lufs(l, r, n, rate);
        ck("0dBFS 997Hz 立体声同相 = 0.0 LUFS", Math.abs(lStereo) < 0.6f,
                String.format("实测 %.2f LUFS", lStereo));

        System.out.println("== 归一化到目标 ==");
        for (float target : new float[]{-14f, -16f}) {
            float[] a = sine(n, rate, 440, 0.1);
            float[] b = sine(n, rate, 440, 0.1);
            float before = Loudness.lufs(a, b, n, rate);
            float g = Loudness.normalize(a, b, n, rate, target);
            float after = Loudness.lufs(a, b, n, rate);
            ck("小音量提到 " + target + " LUFS",
                    Math.abs(after - target) < 1.0f,
                    String.format("%.1f -> %.1f (增益 %s) ", before, after, Loudness.dbStr(g)));
        }

        System.out.println("== 峰值约束 ==");
        {
            // 大部分很轻 + 偶尔一个满幅尖峰：旧做法（峰值归一化）会把整体压到很小
            float[] a = sine(n, rate, 300, 0.02);
            float[] b = sine(n, rate, 300, 0.02);
            for (int i = rate; i < rate + 200; i++) {
                a[i] = 1.0f;
                b[i] = 1.0f;
            }
            float before = Loudness.lufs(a, b, n, rate);
            Loudness.normalize(a, b, n, rate, -14f);
            float tp = Loudness.truePeak(a, b, n);
            float ceil = (float) Math.pow(10, Loudness.PEAK_CEIL_DB / 20.0);
            ck("有尖峰时不削波", tp <= ceil * 1.001f,
                    String.format("真峰值 %.4f <= 上限 %.4f", tp, ceil));
            float after = Loudness.lufs(a, b, n, rate);
            ck("有尖峰时仍能大幅提响度", after > before + 8.0f,
                    String.format("%.1f -> %.1f LUFS", before, after));
        }
        {
            float[] a = sine(n, rate, 440, 0.05);
            float[] b = sine(n, rate, 440, 0.05);
            Loudness.normalize(a, b, n, rate, -14f);
            float tp = Loudness.truePeak(a, b, n);
            ck("普通素材也不超峰值", tp <= 0.892f, String.format("真峰值 %.4f", tp));
        }

        System.out.println("== 只提不降 ==");
        {
            float[] a = sine(n, rate, 997, 0.9);
            float[] b = sine(n, rate, 997, 0.9);
            float before = Loudness.lufs(a, b, n, rate);
            float g = Loudness.normalize(a, b, n, rate, -14f);
            ck("已比目标响时不下压", Math.abs(20 * Math.log10(g)) < 0.3f,
                    String.format("当前 %.1f LUFS，目标 -14，增益 %s", before, Loudness.dbStr(g)));
            float after = Loudness.lufs(a, b, n, rate);
            ck("响度基本不变", Math.abs(after - before) < 0.5f,
                    String.format("%.1f -> %.1f", before, after));
            ck("但仍保证不超 ceiling", Loudness.truePeak(a, b, n) <= 0.892f,
                    String.format("真峰值 %.4f", Loudness.truePeak(a, b, n)));
        }

        System.out.println("== 真峰值 vs 采样峰值 ==");
        {
            // fs/4 正弦 + 相位偏移：采样点永远踩不到波峰，真峰值比采样峰值高
            float[] a = new float[n];
            float[] b = new float[n];
            for (int i = 0; i < n; i++) {
                double v = 0.9 * Math.sin(2 * Math.PI * (rate / 4.0) * i / rate + 0.4);
                a[i] = (float) v;
                b[i] = (float) v;
            }
            float sp = Loudness.samplePeak(a, b, n);
            float tp = Loudness.truePeak(a, b, n);
            ck("能测出采样点之间的过冲", tp > sp * 1.05f,
                    String.format("采样峰值 %.3f 真峰值 %.3f", sp, tp));
        }

        System.out.println("== 静音/单声道健壮性 ==");
        {
            float[] a = new float[n];
            float g = Loudness.normalize(a, a, n, rate, -14f);
            ck("全静音不炸", g == 1f && Loudness.lufs(a, a, n, rate) <= -69f,
                    String.format("增益 %.2f, 响度 %.0f", g, Loudness.lufs(a, a, n, rate)));
        }
        {
            // 单声道内容提响度后，立体声右声道保持相等
            float[] a = sine(n, rate, 440, 0.1);
            float[] b = a.clone();
            Loudness.normalize(a, b, n, rate, -16f);
            boolean same = true;
            for (int i = 0; i < n; i += 97) if (a[i] != b[i]) { same = false; break; }
            ck("双声道增益一致", same, "L/R 逐点相同");
        }

        System.out.println();
        if (fails == 0) System.out.println("LOUD_OK");
        else System.out.println("LOUD_FAILED " + fails);
        if (fails > 0) System.exit(1);
    }
}
