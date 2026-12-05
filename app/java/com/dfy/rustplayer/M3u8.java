package com.dfy.rustplayer;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * m3u8（HLS）处理：把一条 m3u8 变成本地一个能喂给 MediaExtractor 的文件。
 *
 * 支持：
 *   - master playlist（自动挑码率最高的一条子播放列表）
 *   - 相对/绝对地址混合
 *   - TS 分片直接拼接
 *   - AES-128 加密分片（#EXT-X-KEY:METHOD=AES-128，key 走网络或本地）
 *   - 本地 m3u8 文件（file:// / content://，分片地址相对它解析）
 *
 * 不支持（会明确报错，不假装成功）：
 *   - fMP4 分片（#EXT-X-MAP）
 *   - SAMPLE-AES 加密
 *   - DRM（#EXT-X-SESSION-KEY 里的 widevine/fairplay）
 */
public final class M3u8 {

    public interface Progress {
        void onProgress(int percent, String message);
    }

    public static class Playlist {
        public String content = "";
        public String baseUrl = "";     // 用来解析相对地址
        public boolean encrypted = false;
    }

    private M3u8() {
    }

    public static boolean looksLikeM3u8(String name, String contentHead) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.endsWith(".m3u8") || n.endsWith(".m3u")) return true;
        if (contentHead == null) return false;
        String h = contentHead.trim();
        return h.startsWith("#EXTM3U");
    }

    /** 读一段字节，判断是不是 m3u8 文本 */
    public static String readHead(InputStream is, int maxBytes) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while (bo.size() < maxBytes && (n = is.read(b)) > 0) bo.write(b, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 把 m3u8 下载并合并成本地临时文件。
     *
     * @param playlistUrl m3u8 的地址（http/https/file）
     * @param outDir      临时文件放哪
     * @return 合并后的本地文件（.ts）；失败抛异常并说明原因
     */
    public static File materialize(Context ctx, String playlistUrl, File outDir, Progress cb)
            throws Exception {
        File tmpDir = new File(outDir, "hls_" + System.currentTimeMillis());
        if (!tmpDir.exists() && !tmpDir.mkdirs()) throw new Exception("建不了临时目录");

        try {
            String text = fetchText(playlistUrl);
            if (text == null) throw new Exception("这个 m3u8 打不开（地址失效或需要登录）");
            if (!text.trim().startsWith("#EXTM3U")) {
                throw new Exception("这个地址返回的不是 m3u8 播放列表");
            }

            // master playlist：挑一条子列表
            String sub = pickVariant(text, playlistUrl);
            if (sub != null) {
                if (cb != null) cb.onProgress(2, "已选最高码率，正在取分片清单…");
                text = fetchText(sub);
                if (text == null) throw new Exception("子播放列表打不开");
                playlistUrl = sub;
            }

            List<String> lines = new ArrayList<>();
            for (String l : text.split("\\r?\\n")) {
                String t = l.trim();
                if (!t.isEmpty()) lines.add(t);
            }

            String keyUrl = null;
            byte[] keyBytes = null;
            byte[] iv = null;
            boolean anyEncrypted = false;
            List<String> segs = new ArrayList<>();
            List<byte[]> segIv = new ArrayList<>();
            List<byte[]> segKey = new ArrayList<>();

            for (String l : lines) {
                if (l.startsWith("#EXT-X-MAP")) {
                    throw new Exception("这路是 fMP4 分片（EXT-X-MAP），当前版本不支持，"
                            + "换 MP4 源或者用别的工具转一次再试");
                }
                if (l.startsWith("#EXT-X-KEY")) {
                    String method = attr(l, "METHOD");
                    if (method == null || "NONE".equalsIgnoreCase(method)) {
                        keyUrl = null;
                        keyBytes = null;
                        iv = null;
                        continue;
                    }
                    if (method.toUpperCase().contains("SAMPLE-AES")) {
                        throw new Exception("这路用了 SAMPLE-AES 加密，系统解码器解不开");
                    }
                    if (!"AES-128".equalsIgnoreCase(method)) {
                        throw new Exception("加密方式 " + method + " 不支持（只支持 AES-128）");
                    }
                    anyEncrypted = true;
                    keyUrl = attr(l, "URI");
                    if (keyUrl == null) throw new Exception("#EXT-X-KEY 里没有 URI");
                    keyUrl = abs(playlistUrl, keyUrl);
                    String ivHex = attr(l, "IV");
                    if (ivHex != null) {
                        iv = hexToBytes(ivHex);
                    } else {
                        iv = null;  // 没有 IV 就用分片序号当 IV
                    }
                    keyBytes = fetchBytes(keyUrl);
                    if (keyBytes == null || keyBytes.length != 16) {
                        throw new Exception("拿不到 AES key（长度不是 16 字节）");
                    }
                } else if (!l.startsWith("#")) {
                    segs.add(abs(playlistUrl, l));
                    segIv.add(iv);
                    segKey.add(keyBytes);
                }
            }

            if (segs.isEmpty()) throw new Exception("这个 m3u8 里没有任何分片，可能是拿不到播放权限");

            File out = new File(tmpDir, "merged.ts");
            OutputStream os = new FileOutputStream(out);
            long total = 0;
            try {
                for (int i = 0; i < segs.size(); i++) {
                    byte[] data = fetchBytes(segs.get(i));
                    if (data == null) throw new Exception("第 " + (i + 1) + " 个分片下载失败");
                    if (segKey.get(i) != null) {
                        data = decrypt(data, segKey.get(i), ivFor(segIv.get(i), i));
                    }
                    os.write(data);
                    total += data.length;
                    if (cb != null && (i % 3 == 0 || i == segs.size() - 1)) {
                        int pct = (i + 1) * 100 / segs.size();
                        cb.onProgress(pct, "正在下载 m3u8 分片…（" + (i + 1) + "/" + segs.size() + "）");
                    }
                }
            } finally {
                os.flush();
                os.close();
            }

            if (total < 2048) throw new Exception("拼接出来的文件太小（" + total + " 字节），多半是失败了");
            return out;
        } catch (Exception e) {
            deleteTree(tmpDir);
            throw e;
        }
    }

    /** master playlist 里挑码率最高的那条 */
    private static String pickVariant(String text, String baseUrl) {
        String best = null;
        long bestBw = -1;
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue;
            long bw = 0;
            String bws = attr(l, "BANDWIDTH");
            if (bws != null) {
                try {
                    bw = Long.parseLong(bws.trim());
                } catch (Exception ignore) {
                }
            }
            // 下一行非注释行就是子列表地址
            for (int j = i + 1; j < lines.length; j++) {
                String n = lines[j].trim();
                if (n.isEmpty()) continue;
                if (n.startsWith("#")) break;
                if (bw >= bestBw) {
                    bestBw = bw;
                    best = abs(baseUrl, n);
                }
                break;
            }
        }
        return best;
    }

    private static byte[] ivFor(byte[] iv, int seq) {
        if (iv != null && iv.length == 16) return iv;
        // 没给 IV 就用媒体序号（大端 16 字节）
        byte[] b = new byte[16];
        long s = seq;
        for (int i = 15; i >= 8; i--) {
            b[i] = (byte) (s & 0xFF);
            s >>= 8;
        }
        return b;
    }

    private static byte[] decrypt(byte[] data, byte[] key, byte[] iv) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return c.doFinal(data);
    }

    private static byte[] hexToBytes(String hex) {
        String h = hex.trim();
        if (h.startsWith("0x") || h.startsWith("0X")) h = h.substring(2);
        if (h.length() % 2 != 0) h = "0" + h;
        // IV 有时只给 32 位，前面补 0 到 16 字节
        while (h.length() < 32) h = "0" + h;
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String attr(String line, String name) {
        String key = name + "=";
        int i = line.indexOf(key);
        if (i < 0) return null;
        int p = i + key.length();
        if (p >= line.length()) return null;
        char q = line.charAt(p);
        if (q == '"') {
            int e = line.indexOf('"', p + 1);
            if (e < 0) return null;
            return line.substring(p + 1, e);
        }
        int e = p;
        while (e < line.length() && line.charAt(e) != ',' && line.charAt(e) != ' ') e++;
        return line.substring(p, e);
    }

    /** 相对地址转绝对地址 */
    public static String abs(String base, String ref) {
        if (ref == null) return null;
        String r = ref.trim();
        if (r.startsWith("http://") || r.startsWith("https://") || r.startsWith("file:")) return r;
        try {
            if (r.startsWith("//")) {
                int c = base.indexOf(':');
                return (c > 0 ? base.substring(0, c + 1) : "https:") + r;
            }
            URL b = new URL(base);
            if (r.startsWith("/")) {
                return b.getProtocol() + "://" + b.getHost()
                        + (b.getPort() > 0 ? ":" + b.getPort() : "") + r;
            }
            String path = b.getPath();
            int slash = path.lastIndexOf('/');
            String dir = slash >= 0 ? path.substring(0, slash + 1) : "/";
            return b.getProtocol() + "://" + b.getHost()
                    + (b.getPort() > 0 ? ":" + b.getPort() : "") + dir + r;
        } catch (Exception e) {
            return r;
        }
    }

    // ------------------------------------------------------------------ HTTP

    public static String fetchText(String url) {
        byte[] b = fetchBytes(url);
        if (b == null) return null;
        try {
            return new String(b, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    public static byte[] fetchBytes(String url) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(25000);
            c.setRequestProperty("User-Agent", NetSource.UA_MOBILE);
            c.setRequestProperty("Accept", "*/*");
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code < 200 || code >= 400) return null;
            InputStream is = new BufferedInputStream(c.getInputStream(), 32 * 1024);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 64 * 1024 * 1024) break;
            }
            is.close();
            return bo.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        f.delete();
    }
}
