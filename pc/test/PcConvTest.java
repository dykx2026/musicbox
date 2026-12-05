import com.dfy.rustplayer.pc.PcConverter;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/**
 * 电脑版回归测试：从同一个测试视频转出 6 种格式，然后用 ffprobe 回读，
 * 确认「文件扩展名 / 容器 / 编码器」三者一致——也就是验证「选什么格式就出什么格式」。
 *
 * 用法：java PcConvTest <测试视频> <输出目录>
 */
public final class PcConvTest {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("用法: PcConvTest <测试视频> <输出目录>");
            System.exit(2);
        }
        File video = new File(args[0]);
        File dir = new File(args[1]);
        if (!dir.exists() && !dir.mkdirs()) throw new RuntimeException("建不了输出目录");

        System.out.println("输入：" + video.getAbsolutePath() + "  (" + video.length() + " B)");
        System.out.println("输出：" + dir.getAbsolutePath());
        System.out.println();

        // 1) 六种格式全转（原样档）
        for (String fmt : PcConverter.FORMATS) {
            File out = convertOnce(video, dir, fmt, 0, null, "plain_" + fmt);
            if (out == null) continue;
            checkFormat(out, fmt);
        }

        // 2) 降噪档：确认 Rust 核心能加载并且输出合法 MP3
        System.out.println("-- 降噪档 --");
        File den = convertOnce(video, dir, PcConverter.FMT_MP3, 1, null, "denoise_mp3");
        if (den != null) {
            checkFormat(den, PcConverter.FMT_MP3);
            File plain = new File(dir, "plain_mp3.mp3");
            boolean differed = !sameBytes(plain, den);
            report("降噪真的改变了音频（和原样输出不同）", differed);
        }

        // 3) 封面帧：确认 ID3 APIC 真的写进去了
        System.out.println("-- 封面 --");
        byte[] cover = makeTestJpeg(dir);
        File cov = convertOnce(video, dir, PcConverter.FMT_MP3, 0, cover, "cover_mp3");
        if (cov != null) {
            byte[] head = readHead(cov, 64);
            boolean id3 = head.length > 3 && head[0] == 'I' && head[1] == 'D' && head[2] == '3';
            boolean apic = indexOf(head, "APIC".getBytes()) >= 0;
            report("ID3 头存在", id3);
            report("APIC 帧存在", apic);
        }

        // 4) 非法输入要明确报错，不能静默产出空文件
        System.out.println("-- 坏文件 --");
        File bad = new File(dir, "bad.mp4");
        java.nio.file.Files.write(bad.toPath(), "not a video".getBytes());
        boolean threw = false;
        try {
            PcConverter.convert(bad, dir, null, PcConverter.FMT_MP3, 0, null, null);
        } catch (Exception e) {
            threw = true;
            System.out.println("  报错信息：" + e.getMessage());
        }
        report("坏文件被拒绝（不产生假成品）", threw);

        System.out.println();
        System.out.println("PASS=" + pass + " FAIL=" + fail);
        System.out.println(fail == 0 ? "PC_TEST_OK" : "PC_TEST_FAILED");
        System.exit(fail == 0 ? 0 : 1);
    }

    private static File convertOnce(File video, File dir, String fmt, int mode, byte[] cover, String name) {
        System.out.println("== " + fmt + " (" + name + ") ==");
        long t0 = System.currentTimeMillis();
        try {
            PcConverter.Result r = PcConverter.convert(video, dir, name, fmt, mode, cover,
                    (pct, msg) -> { });
            long ms = System.currentTimeMillis() - t0;
            System.out.println("  → " + r.file.getName() + "  " + r.bytes + " B  " + ms + " ms");
            return r.file;
        } catch (Exception e) {
            fail++;
            System.out.println("  ✘ 失败：" + e);
            return null;
        }
    }

    /** 扩展名 vs 容器 vs 编码器 */
    private static void checkFormat(File f, String fmt) {
        String ext = f.getName().substring(f.getName().lastIndexOf('.') + 1).toLowerCase();
        report("扩展名 = " + fmt, ext.equals(fmt));

        String probe = probe(f);
        String codec = field(probe, "codec_name");
        String format = field(probe, "format_name");
        System.out.println("    ffprobe: codec=" + codec + " container=" + format);

        String wantCodec;
        switch (fmt) {
            case "mp3": wantCodec = "mp3"; break;
            case "m4a": wantCodec = "aac"; break;
            case "aac": wantCodec = "aac"; break;
            case "wav": wantCodec = "pcm_s16le"; break;
            case "flac": wantCodec = "flac"; break;
            case "ogg": wantCodec = "vorbis"; break;
            default: wantCodec = "?";
        }
        report("编码器 = " + wantCodec, wantCodec.equals(codec));

        if ("m4a".equals(fmt)) report("容器 = mov/mp4", format.contains("mp4"));
        if ("aac".equals(fmt)) report("容器 = aac(ADTS)", format.contains("aac"));
        if ("wav".equals(fmt)) report("容器 = wav", format.contains("wav"));
        if ("flac".equals(fmt)) report("容器 = flac", format.contains("flac"));
        if ("ogg".equals(fmt)) report("容器 = ogg", format.contains("ogg"));
        if ("mp3".equals(fmt)) report("容器 = mp3", format.contains("mp3"));
        report("文件非空（> 8KB）", f.length() > 8192);
    }

    private static String probe(File f) {
        try {
            ProcessBuilder pb = new ProcessBuilder(PcConverter.ffmpegPath().replace("ffmpeg.exe", "ffprobe.exe"),
                    "-v", "error",
                    "-show_entries", "stream=codec_name",
                    "-show_entries", "format=format_name",
                    "-of", "default=nw=1",
                    f.getAbsolutePath());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
            }
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String field(String probe, String key) {
        for (String line : probe.split("\n")) {
            String s = line.trim();
            if (s.startsWith(key + "=")) return s.substring(key.length() + 1).trim();
        }
        return "";
    }

    private static byte[] makeTestJpeg(File dir) throws Exception {
        java.awt.image.BufferedImage img =
                new java.awt.image.BufferedImage(120, 120, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setColor(new java.awt.Color(0x3366CC));
        g.fillRect(0, 0, 120, 120);
        g.setColor(java.awt.Color.WHITE);
        g.fillOval(20, 20, 80, 80);
        g.dispose();
        File f = new File(dir, "_cover_test.jpg");
        javax.imageio.ImageIO.write(img, "jpg", f);
        return java.nio.file.Files.readAllBytes(f.toPath());
    }

    private static byte[] readHead(File f, int n) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[n];
            int r = in.read(b);
            if (r < n) {
                byte[] t = new byte[Math.max(r, 0)];
                System.arraycopy(b, 0, t, 0, Math.max(r, 0));
                return t;
            }
            return b;
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static boolean sameBytes(File a, File b) {
        try {
            if (!a.isFile() || !b.isFile()) return false;
            if (a.length() != b.length()) return false;
            return java.util.Arrays.equals(
                    java.nio.file.Files.readAllBytes(a.toPath()),
                    java.nio.file.Files.readAllBytes(b.toPath()));
        } catch (Exception e) {
            return false;
        }
    }

    private static void report(String what, boolean ok) {
        if (ok) pass++; else fail++;
        System.out.println("    " + (ok ? "[OK]  " : "[FAIL]") + " " + what);
    }
}
