import com.dfy.rustplayer.NetSource;
import java.io.*;
import java.lang.reflect.Method;
import java.net.*;

/**
 * 验证「按文件头认格式」这套逻辑。
 *
 * 起因：用户手机上拿到的提示是「服务器回的是 JSON，不是音视频」。
 * 以前的实现只看 HTTP 的 Content-Type，而很多 CDN 会标错
 * （mp4 标成 text/plain、风控页标成 video/mp4），一标错就误判。
 * 现在只看头几个字节的 magic，这个测试就是钉死这个行为。
 */
public class SniffTest {

    static int pass = 0, fail = 0;
    static Method sniff;

    static String call(byte[] b, String ctype) throws Exception {
        return (String) sniff.invoke(null, b, b.length, ctype);
    }

    static void check(String name, byte[] b, String ctype, String want) {
        try {
            String got = call(b, ctype);
            if (want.equals(got)) {
                pass++;
                System.out.println("  PASS " + name + " -> " + got);
            } else {
                fail++;
                System.out.println("  FAIL " + name + " 期望 " + want + " 实际 " + got);
            }
        } catch (Exception e) {
            fail++;
            System.out.println("  FAIL " + name + " 异常 " + e);
        }
    }

    static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] r = new byte[n];
        int o = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, r, o, p.length);
            o += p.length;
        }
        return r;
    }

    static byte[] asc(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    static byte[] mp4Head() {
        // 00 00 00 20 'f''t''y''p' ...
        return cat(new byte[]{0, 0, 0, 0x20}, asc("ftypisom"), new byte[]{0, 0, 0, 0});
    }

    public static void main(String[] a) throws Exception {
        sniff = NetSource.class.getDeclaredMethod("sniff", byte[].class, int.class, String.class);
        sniff.setAccessible(true);

        System.out.println("=== 文件头判定 ===");
        check("mp4（ftyp）", mp4Head(), "", "mp4");
        check("mp4 但 CDN 标成 text/plain", mp4Head(), "text/plain", "mp4");
        check("m3u8", asc("#EXTM3U\n#EXT-X-VERSION:3\n"), "text/plain", "m3u8");
        check("m3u8 但没后缀", asc("#EXTM3U\n"), "", "m3u8");
        check("错误 JSON", asc("{\"code\":-403,\"message\":\"请求被拒绝\"}"), "text/plain", "json");
        check("错误 JSON（数组）", asc("[{\"e\":1}]"), "", "json");
        check("风控 HTML", asc("<!DOCTYPE html><html><title>安全验证</title>"), "", "html");
        check("风控 HTML 但标成 video/mp4", asc("<html><body>blocked</body></html>"), "video/mp4", "html");
        check("mp3（ID3）", cat(asc("ID3"), new byte[]{3, 0, 0, 0, 0, 0, 0}), "", "mp3");
        check("mp3（帧同步）", new byte[]{(byte) 0xFF, (byte) 0xFB, (byte) 0x90, 0x00}, "", "mp3");
        check("mkv", new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 1, 2, 3, 4}, "", "mkv");
        check("flv", cat(asc("FLV"), new byte[]{1, 5}), "", "flv");
        check("ogg", cat(asc("OggS"), new byte[]{0, 2}), "", "ogg");
        check("wav", cat(asc("RIFF"), new byte[]{0, 0, 0, 0}, asc("WAVE")), "", "wav");
        check("前面有空白再是 JSON", asc("  \r\n\t{\"a\":1}"), "", "json");
        check("空的", new byte[0], "", "unknown");
        check("乱码", new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}, "", "unknown");
        check("Content-Type 认 m3u8（字节认不出时）",
                new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12}, "application/vnd.apple.mpegurl", "m3u8");

        System.out.println();
        System.out.println("=== 真实地址：Content-Type 与文件头对照 ===");
        probe("B站", "https://www.bilibili.com/video/BV1GJ411x7h7");
        probe("快手", "https://www.kuaishou.com/short-video/3xq6vcny33w5ffm");

        System.out.println();
        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    static void probe(String tag, String page) {
        try {
            NetSource.Info info = NetSource.resolve(page);
            System.out.println("  [" + tag + "] 解析出 " + info.site + " " + info.ext + " size=" + info.size);
            HttpURLConnection c = (HttpURLConnection) new URL(info.url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            c.setRequestProperty("Accept", "*/*");
            if (info.referer != null && !info.referer.isEmpty()) {
                c.setRequestProperty("Referer", info.referer);
            }
            int code = c.getResponseCode();
            String ctype = c.getContentType();
            InputStream in = c.getInputStream();
            byte[] hb = new byte[2048];
            int hn = 0;
            while (hn < hb.length) {
                int r = in.read(hb, hn, hb.length - hn);
                if (r <= 0) break;
                hn += r;
            }
            in.close();
            c.disconnect();
            String kind = call(hb, ctype);
            String ok = ("mp4".equals(kind) || "mp3".equals(kind)) ? "OK" : "!!";
            System.out.println("         HTTP " + code + "  Content-Type=" + ctype
                    + "  -> 判定 " + kind + "  " + ok);
            if (!"OK".equals(ok)) {
                fail++;
                System.out.println("  FAIL " + tag + " 判定 " + kind + "，内容开头: "
                        + new String(hb, 0, Math.min(hn, 120), "UTF-8").replaceAll("[\\r\\n]", " "));
            } else {
                pass++;
            }
        } catch (Exception e) {
            System.out.println("  [" + tag + "] 抛异常: " + e.getMessage());
            // 网络类异常不算逻辑失败（这台机器到某些站可能不通）
            System.out.println("         （网络问题不算判定失败）");
        }
    }
}
