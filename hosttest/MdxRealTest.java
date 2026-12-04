package com.dfy.rustplayer;

import ai.onnxruntime.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

/**
 * 电脑端端到端验证：真模型 + MdxCore + 真实音频。
 * 用法：java ... MdxRealTest <模型路径> <nFft> <dimF> <comp> <输入wav> <输出wav>
 */
public class MdxRealTest {

    static float[] readWav(String p, int[] lenOut) throws Exception {
        byte[] b = Files.readAllBytes(Paths.get(p));
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 12, ch = 2, sr = 44100, bits = 16, dataOff = -1, dataLen = 0;
        while (pos + 8 <= b.length) {
            String id = new String(b, pos, 4, "ASCII");
            int sz = bb.getInt(pos + 4);
            if (id.equals("fmt ")) {
                ch = bb.getShort(pos + 8 + 2) & 0xffff;
                sr = bb.getInt(pos + 8 + 4);
                bits = bb.getShort(pos + 8 + 14) & 0xffff;
            } else if (id.equals("data")) {
                dataOff = pos + 8; dataLen = sz; break;
            }
            pos += 8 + sz + (sz & 1);
        }
        if (dataOff < 0) throw new IOException("no data chunk");
        int n = dataLen / (bits / 8) / ch;
        float[] out = new float[n * ch];
        for (int i = 0; i < n * ch; i++) {
            short v = bb.getShort(dataOff + i * 2);
            out[i] = v / 32768f;
        }
        lenOut[0] = n;
        System.out.println("  wav: " + ch + "ch " + sr + "Hz " + bits + "bit " + n + " frames");
        return out;
    }

    static void writeWav(String p, float[] interleaved, int len) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        int dataLen = len * 4;
        h.put("RIFF".getBytes("ASCII")).putInt(36 + dataLen).put("WAVE".getBytes("ASCII"))
         .put("fmt ".getBytes("ASCII")).putInt(16).putShort((short) 1).putShort((short) 2)
         .putInt(44100).putInt(44100 * 4).putShort((short) 4).putShort((short) 16)
         .put("data".getBytes("ASCII")).putInt(dataLen);
        bos.write(h.array());
        ByteBuffer d = ByteBuffer.allocate(dataLen).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < len * 2; i++) {
            float v = Math.max(-1f, Math.min(1f, interleaved[i]));
            d.putShort((short) (v * 32767));
        }
        bos.write(d.array());
        Files.write(Paths.get(p), bos.toByteArray());
    }

    public static void main(String[] a) throws Exception {
        String model = a[0];
        int nFft = Integer.parseInt(a[1]), dimF = Integer.parseInt(a[2]);
        float comp = Float.parseFloat(a[3]);
        String in = a[4], outPath = a[5];

        int[] lo = new int[1];
        float[] pcm = readWav(in, lo);
        int len = lo[0];

        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        so.setIntraOpNumThreads(4);
        OrtSession sess = env.createSession(Files.readAllBytes(Paths.get(model)), so);
        System.out.println("  model loaded: " + String.join(",", sess.getInputNames()));

        MdxCore.Separator sep = new MdxCore.Separator(nFft, dimF, comp);
        long t0 = System.currentTimeMillis();
        float[][] res = sep.run(pcm, len, input -> {
            long[] shape = {1, 4, dimF, MdxCore.DIM_T};
            try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape);
                 OrtSession.Result r = sess.run(Collections.singletonMap("input", t))) {
                OnnxTensor ot = (OnnxTensor) r.get(0);
                float[] o = new float[input.length];
                ot.getFloatBuffer().get(o);
                return o;
            }
        }, (d, tot) -> { if (d % 5 == 0 || d == tot) System.out.print("\r  chunk " + d + "/" + tot); });
        long dt = System.currentTimeMillis() - t0;
        System.out.printf("%n  done in %.1fs (audio %.1fs, %.2fs per chunk)%n",
                dt / 1000.0, len / 44100.0, dt / 1000.0 / Math.max(1, (len / MdxCore.HOP + MdxCore.STEP - 1) / MdxCore.STEP));

        float[] inter = new float[len * 2];
        for (int i = 0; i < len; i++) { inter[i * 2] = res[0][i]; inter[i * 2 + 1] = res[1][i]; }
        writeWav(outPath, inter, len);
        double rms = 0;
        for (float v : inter) rms += v * v;
        System.out.printf("  out rms=%.4f  -> %s%n", Math.sqrt(rms / inter.length), outPath);
    }
}
