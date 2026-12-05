package com.dfy.rustplayer.pc;


import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 在线音源解析：把一条网页链接变成能下载的媒体地址。
 *
 * 能吃：
 *   - B站      视频页 / b23.tv 短链 / 裸 BV 号 / av 号 / 多P，取普通 mp4
 *   - 快手     分享短链 / short-video/{id}，从页面 __APOLLO_STATE__ 取无水印直链
 *   - 小红书   xhslink 短链 / explore/{id}，取 video.consumer.originVideoKey
 *   - 通用直链 mp3/m4a/mp4/m3u8/...
 *
 * 明确不支持（给的是真话，不是假承诺）：
 *   - 微信视频号：链接里只有 wxv_ 加密标识，页面数据要微信登录态，
 *     不登录拿不到任何可播地址，这里直接如实告诉用户。
 *   - YouTube  ：当前网络到这个域整条不通。
 */
public final class NetSource {

    public static final String UA_PC =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
    public static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

    /** 小红书需要登录态：用户可以在设置里贴自己浏览器的 Cookie */
    private static String xhsCookie = "";

    public static void setXhsCookie(String c) {
        xhsCookie = (c == null) ? "" : c.trim();
    }

    public static String xhsCookie() {
        return xhsCookie;
    }

    public interface Progress {
        void onProgress(int percent, String message);
    }

    public static class Info {
        public String site = "";     // bilibili / direct
        public String title = "";
        public String artist = "";
        public String url = "";      // 可直接下载的媒体地址
        public String ext = "mp4";
        public String referer = "";
        /** 同一份媒体的备用 CDN 地址（B站 backup_url 那种），主地址失败时依次试 */
        public java.util.List<String> backup = new java.util.ArrayList<>();
        public long size = 0;
        public int durSec = 0;
        public String note = "";

        public String describe() {
            StringBuilder sb = new StringBuilder(title);
            if (durSec > 0) sb.append("  ").append(fmt(durSec));
            if (size > 0) sb.append("  ").append(size / 1024 / 1024).append("MB");
            return sb.toString();
        }
    }

    private NetSource() {
    }

    // ------------------------------------------------------------ 电脑端目录
    /** 下载中转目录 */
    public static File netCacheDir() {
        File f = new File(System.getProperty("java.io.tmpdir"), "musicbox_net");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    /** 日志根目录 */
    public static File netBaseDir() {
        File f = new File(System.getProperty("java.io.tmpdir"), "musicbox_logs");
        if (!f.exists()) f.mkdirs();
        return f;
    }


    // ------------------------------------------------------------ 解析入口

    /**
     * 这条链接是不是必须用内置浏览器（WebView）才能拿到流。
     * 视频号：页面数据走 worker RPC + 登录态签名，纯 HTTP 拿不到任何地址；
     * YouTube：要跑 JS 解签名，而且当前网络不通。
     * 命中这两个站点时，MainActivity 会改走 WebGrab 抓流，而不是调 resolve()。
     */
    public static boolean needsBrowser(String rawInput) {
        String s = rawInput == null ? "" : rawInput.trim();
        String u = firstUrl(s);
        String h = (u == null) ? "" : hostOf(u);
        String low = s.toLowerCase();
        return h.contains("channels.weixin.qq.com")
                || h.contains("finder.video.qq.com")
                || h.contains("weixin.qq.com")
                || low.contains("wxv_")
                || h.contains("youtube.")
                || h.contains("youtu.be");
    }

    /** 给外部用的：从一段文字里把第一个 http(s) 地址抽出来 */
    public static String firstUrlOf(String raw) {
        return firstUrl(raw == null ? "" : raw.trim());
    }

    public static Info resolve(String rawInput) throws Exception {
        String s = rawInput == null ? "" : rawInput.trim();
        if (s.isEmpty()) throw new Exception("先粘一条链接进来");
        String url = firstUrl(s);
        if (url == null) {
            // 允许直接贴 BV 号
            if (Pattern.compile("^BV[0-9A-Za-z]{10}$").matcher(s).find()) {
                url = "https://www.bilibili.com/video/" + s;
            } else if (Pattern.compile("^av\\d+$", Pattern.CASE_INSENSITIVE).matcher(s).find()) {
                url = "https://www.bilibili.com/video/" + s;
            } else {
                throw new Exception("没认出这是链接，贴个 http(s) 开头的地址试试");
            }
        }
        String host = hostOf(url);

        // 短链必须先跟到真地址，再判断是哪家站点。
        // B站的短链域名不止一个（b23.tv / bili2233.cn / bili22.cn / bili23.cn / bili33.cn…），
        // 以前只认 b23.tv，用户贴 bili2233.cn 时会被当成「媒体直链」直接去下载，
        // 下回来的其实是视频页 HTML，于是报「服务器返回的是网页，不是音视频」。
        // 现在改成：域名不认识、路径又不像媒体文件，就先跟一次重定向再判断。
        if (isShortLinkHost(host)
                || (host.contains("bilibili.com") && url.contains("/s/"))
                || (!isKnownSite(host) && !hasMediaExt(url))) {
            String real = followQuietly(url);
            if (real != null && !real.equals(url)) {
                url = real;
                host = hostOf(url);
            }
        }
        if (isBiliHost(host)) {
            return resolveBili(url);
        }
        if (host.contains("xhslink.com") || host.contains("xhslink.cn")
                || host.contains("xiaohongshu.com")) {
            if (host.contains("xhslink.com") || host.contains("xhslink.cn")) {
                url = follow(url);
            }
            return resolveXhs(url);
        }
        if (host.contains("kuaishou.com") || host.contains("chenzhongtech.com")
                || host.contains("gifshow.com") || host.contains("ksurl.cn")
                || host.contains("v.kuaishou.com")) {
            return resolveKuaishou(url);
        }
        if (host.contains("channels.weixin.qq.com") || host.contains("finder.video.qq.com")
                || host.contains("weixin.qq.com") || s.contains("wxv_")) {
            throw new Exception("视频号这条链接解析不了，建议换个平台。\n"
                    + "原因：视频号没有对第三方 App 开放的接口，只能靠微信扫网页版二维码登录；"
                    + "这个二维码必须用「另一台设备」上的微信扫，同一台手机存图再扫会被风控拦住。\n"
                    + "只有一台手机的话就别折腾了，B站 / 快手 / 小红书都能用。\n"
                    + "（如果你确实有第二台设备：在线子库点「视频号登录」，登好后再贴一次。）");
        }
        if (host.contains("youtube.") || host.contains("youtu.be")) {
            throw new Exception("YouTube 需要先自己科学上网：请先打开 VPN / 代理，"
                    + "确认浏览器能正常打开 YouTube，再回来贴这条链接。\n"
                    + "解析快慢也主要取决于你的梯子带宽。\n"
                    + "（说明：YouTube 的视频地址要跑 JS 解签名，App 是用内置浏览器去抓的，"
                    + "所以代理必须是全局生效那种；只能抓到分片流时会如实告诉你。）");
        }
        return resolveDirect(url);
    }

    // ------------------------------------------------------------ B站

    /**
     * B站 playurl 的错误码翻译。
     *
     * 实测：罗小黑战记那种「独家/版权」内容，view 接口是通的（code=0），
     * 但 playurl 直接回 -404「啥都木有」。原样抛出去就是一句「取播放地址失败：啥都木有」，
     * 用户完全不知道发生了什么。这里把常见的几个码翻成人话。
     */
    private static String biliPlayErr(int code, String msg) {
        switch (code) {
            case -404:
                return "这条视频在普通通道拿不到流（B站对独家/版权/付费内容不开放 html5 通道）。\n"
                        + "换一条普通投稿的视频试试；如果是番剧/影视区的内容，这个办法本来就取不到。";
            case -403:
                return "B站拒绝给这条视频的地址（-403）：可能是需要大会员、区域限制或登录。";
            case 87007:
                return "这条视频需要大会员才能播（B站 code=87007）。";
            case 87008:
                return "这条视频需要付费/大会员（B站 code=87008）。";
            case 62002:
            case 62004:
                return "这条视频是私有或审核中，拿不到地址（B站 code=" + code + "）。";
            case -400:
                return "B站说请求参数不对（-400），这条链接可能不是视频页。";
            default:
                return "取播放地址失败：" + (msg == null || msg.isEmpty() ? "code=" + code : msg)
                        + "（B站 code=" + code + "）";
        }
    }

    private static Info resolveBili(String url) throws Exception {
        String bvid = null;
        Matcher mb = Pattern.compile("(BV[0-9A-Za-z]{10})").matcher(url);
        if (mb.find()) {
            bvid = mb.group(1);
        }
        String aid = null;
        Matcher ma = Pattern.compile("/video/av(\\d+)", Pattern.CASE_INSENSITIVE).matcher(url);
        if (ma.find()) aid = ma.group(1);
        int page = 1;
        Matcher mp = Pattern.compile("[?&]p=(\\d+)").matcher(url);
        if (mp.find()) page = Math.max(1, Integer.parseInt(mp.group(1)));
        if (bvid == null && aid == null) {
            throw new Exception("这条 B站 链接里没找到视频号（BV/av），是不是贴错页面了");
        }

        String viewApi = bvid != null
                ? "https://api.bilibili.com/x/web-interface/view?bvid=" + bvid
                : "https://api.bilibili.com/x/web-interface/view?aid=" + aid;
        JSONObject v = getJson(viewApi, "https://www.bilibili.com/");
        if (v.optInt("code", -1) != 0) {
            int vc = v.optInt("code", -1);
            String vm = v.optString("message", "");
            if (vc == -404) {
                throw new Exception("B站说这条视频不存在或已被删除（-404）。"
                        + "检查一下是不是复制错了，或者视频已经下架。");
            }
            if (vc == -403) {
                throw new Exception("B站拒绝访问（-403），可能是区域限制或需要登录。");
            }
            if (vc == 62002 || vc == 62004) {
                throw new Exception("这条视频是私有/审核中，别人（包括这个 App）拿不到（B站 code="
                        + vc + "）。");
            }
            throw new Exception("B站接口返回失败：" + (vm.isEmpty() ? "code=" + vc : vm)
                    + "（code=" + vc + "）");
        }
        JSONObject data = v.getJSONObject("data");
        String realBvid = data.optString("bvid", bvid);
        String title = data.optString("title", "未命名");
        String artist = data.optJSONObject("owner") != null
                ? data.optJSONObject("owner").optString("name", "") : "";
        int dur = data.optInt("duration", 0);

        String cid = null;
        String part = null;
        JSONArray pages = data.optJSONArray("pages");
        if (pages != null && pages.length() > 0) {
            int idx = Math.min(page - 1, pages.length() - 1);
            JSONObject pg = pages.getJSONObject(idx);
            cid = String.valueOf(pg.optLong("cid"));
            part = pg.optString("part", "");
            if (dur <= 0) dur = pg.optInt("duration", 0);
            if (pages.length() > 1 && part != null && !part.isEmpty() && !part.equals(title)) {
                title = title + " - " + part;
            }
        }
        if (cid == null) cid = String.valueOf(data.optLong("cid"));

        // fnval=1 + platform=html5：拿到普通 mp4（非分片），安卓 MediaExtractor 才能正常抽音轨
        String pu = "https://api.bilibili.com/x/player/playurl?bvid=" + realBvid
                + "&cid=" + cid + "&qn=32&fnval=1&platform=html5&fourk=0";
        JSONObject p = getJson(pu, "https://www.bilibili.com/");
        if (p.optInt("code", -1) != 0) {
            throw new Exception(biliPlayErr(p.optInt("code", -1),
                    p.optString("message", "")));
        }
        JSONObject pd = p.getJSONObject("data");
        JSONArray durl = pd.optJSONArray("durl");
        if (durl == null || durl.length() == 0) {
            throw new Exception("这条视频没有可用的常规流（可能是番剧/付费内容）");
        }
        JSONObject d0 = durl.getJSONObject(0);

        Info info = new Info();
        info.site = "bilibili";
        info.title = title;
        info.artist = artist;
        info.url = d0.optString("url");
        JSONArray bk = d0.optJSONArray("backup_url");
        if (bk != null) {
            for (int i = 0; i < bk.length(); i++) {
                String u = bk.optString(i, "");
                if (!u.isEmpty() && !u.equals(info.url)) info.backup.add(u);
            }
        }
        info.size = d0.optLong("size", 0);
        if (dur <= 0) dur = d0.optInt("length", 0);
        info.durSec = dur;
        info.ext = "mp4";
        info.referer = "https://www.bilibili.com/";
        if (durl.length() > 1) {
            info.note = "这条视频被切成 " + durl.length() + " 段，只取第一段";
        }
        return info;
    }

    // ------------------------------------------------------------ 快手

    /**
     * 快手。
     *
     * 实测（2026-12-04）：PC 页 www.kuaishou.com/short-video/{id} 的 __APOLLO_STATE__
     * 里根本没有视频地址（内容全靠 GraphQL 客户端拉），但**手机 H5 页**
     * v.m.chenzhongtech.com/fw/photo/{id} 是 SSR 的，页面里直接带 mainMvUrls 的
     * 无水印直链。所以这里统一转成手机页去取。
     *
     * 注意：那个页面的 JSON 键名做了 -1 位移的混淆（"string" 写成 "tusjoh"），
     * 但**值没有混淆**，url / caption 都是明文，所以按值直接抓就行。
     */
    private static Info resolveKuaishou(String url) throws Exception {
        String real = url;
        String host = hostOf(real);
        // 分享短链（v.kuaishou.com / ksurl.cn / chenzhongtech 的 /fw/photo/）
        if (host.contains("chenzhongtech.com") || host.contains("gifshow.com")
                || host.contains("ksurl.cn") || host.contains("v.kuaishou.com")) {
            try {
                real = follow(real);
            } catch (Exception ignore) {
            }
        }

        String photoId = null;
        Matcher m = Pattern.compile("(?:short-video|/fw/photo|/photo)/([0-9A-Za-z]{8,})")
                .matcher(real);
        if (m.find()) photoId = m.group(1);
        if (photoId == null) {
            m = Pattern.compile("(3x[0-9a-z]{10,})").matcher(real);
            if (m.find()) photoId = m.group(1);
        }
        if (photoId == null) {
            throw new Exception("这条快手链接里没找到作品号（应该是 short-video/xxx 这种形式）。\n"
                    + "在快手 App 里点「分享 → 复制链接」再粘过来。");
        }

        // 直接打手机 H5 页
        String mobile = "https://v.m.chenzhongtech.com/fw/photo/" + photoId;
        String html = null;
        try {
            html = getText(mobile, "https://v.m.chenzhongtech.com/", UA_MOBILE);
        } catch (Exception ignore) {
        }
        if (html == null || html.isEmpty()) {
            throw new Exception("快手这条打不开（作品可能被删除或设了私密）");
        }

        String videoUrl = null;
        int mv = html.indexOf("mainMvUrls");
        if (mv > 0) {
            videoUrl = firstMp4After(html, mv);
        }
        if (videoUrl == null) videoUrl = firstMp4Anywhere(html);
        if (videoUrl == null) {
            throw new Exception("快手这条没解析出视频地址。\n"
                    + "可能是图文作品（只有图片没有音轨），或者需要登录才能看。");
        }

        String title = jsonStringAfter(html, "caption");
        if (title == null || title.trim().isEmpty()) title = matchMeta(html, "og:title");
        if (title == null || title.trim().isEmpty()) title = "快手视频";
        title = cleanKuaishouTitle(title);

        Info info = new Info();
        info.site = "kuaishou";
        info.title = title;
        info.artist = "快手";
        info.url = videoUrl;
        info.ext = "mp4";
        info.referer = "https://v.m.chenzhongtech.com/";
        return info;
    }

    /** 从 pos 之后找第一个 .mp4 的完整 URL */
    private static String firstMp4After(String s, int pos) {
        Matcher m = Pattern.compile("https?://[^\"'\\s<>]{12,}?\\.mp4[^\"'\\s<>]*")
                .matcher(s);
        if (m.find(pos)) return m.group();
        return null;
    }

    private static String firstMp4Anywhere(String s) {
        return firstMp4After(s, 0);
    }

    /** 取 `"key":"value"` 的明文 value（值没被混淆，键两边可能有别的符号） */
    private static String jsonStringAfter(String s, String key) {
        int k = s.indexOf("\"" + key + "\":\"");
        if (k < 0) return null;
        int q1 = k + key.length() + 4;
        int q2 = q1;
        boolean esc = false;
        while (q2 < s.length()) {
            char c = s.charAt(q2);
            if (esc) esc = false;
            else if (c == '\\') esc = true;
            else if (c == '"') break;
            q2++;
        }
        if (q2 >= s.length()) return null;
        return s.substring(q1, q2);
    }

    private static String cleanKuaishouTitle(String t) {
        String v = t == null ? "" : t;
        int cut = v.indexOf(" #");
        if (cut > 0) v = v.substring(0, cut);
        cut = v.indexOf("#");
        if (cut > 0 && cut < 4) v = v.substring(0, cut);
        v = v.replace("-快手", "").replace("- 快手", "").trim();
        if (v.length() > 60) v = v.substring(0, 60);
        return v.isEmpty() ? "快手视频" : v;
    }

    // ------------------------------------------------------------ 小红书    // ------------------------------------------------------------ 小红书

    private static Info resolveXhs(String url) throws Exception {
        // 短链要保留 xsec_token，否则详情接口只给空数据
        String real = url;
        if (hostOf(real).contains("xhslink.com") || hostOf(real).contains("xhslink.cn")) {
            try {
                real = follow(real);
            } catch (Exception ignore) {
            }
        }

        String noteId = null;
        Matcher m = Pattern.compile("/(?:explore|discovery/item)/([0-9a-zA-Z]+)").matcher(real);
        if (m.find()) noteId = m.group(1);
        if (noteId == null) {
            m = Pattern.compile("([0-9a-f]{24})").matcher(real);
            if (m.find()) noteId = m.group(1);
        }
        if (noteId == null) throw new Exception("这条小红书链接里没找到笔记号，是不是贴错页面了");

        // 游客态也得带一个 a1，否则页面里连 __INITIAL_STATE__ 都没有
        String ck = xhsCookie;
        if (ck == null || ck.isEmpty()) {
            ck = "a1=" + randomA1() + "; webId=" + randomHex(32);
        }
        java.util.HashMap<String, String> h = new java.util.HashMap<>();
        h.put("Cookie", ck);
        h.put("Referer", "https://www.xiaohongshu.com/");
        h.put("Accept-Language", "zh-CN,zh;q=0.9");
        String html = getTextWith(real, h, UA_PC);
        if (html == null || html.isEmpty()) {
            throw new Exception("小红书页面打不开（可能需要登录，或者这条笔记已删除）");
        }

        String title = matchMeta(html, "og:title");
        if (title == null || title.trim().isEmpty()) title = "小红书笔记";
        title = title.replace(" - 小红书", "").trim();
        if (title.length() > 60) title = title.substring(0, 60);

        String videoUrl = null;

        int at = html.indexOf("__INITIAL_STATE__");
        if (at >= 0) {
            int brace = html.indexOf('{', at);
            if (brace > 0) {
                String json = grabBalancedJson(html, brace);
                json = json.replace("undefined", "null");
                videoUrl = pickXhsVideoUrl(json, noteId);
            }
        }
        // 备用：直接从页面里刮 sns-video 域名下的地址
        if (videoUrl == null) {
            Matcher vm = Pattern.compile(
                    "https?://sns-video-[a-z0-9-]+\\.xhscdn\\.com/[^\"\\s\\\\]+").matcher(html);
            if (vm.find()) videoUrl = unescapeSlashes(vm.group());
        }
        if (videoUrl == null) {
            boolean blocked = html.contains("300031") || html.contains("/404")
                    || html.contains("暂时无法浏览") || html.contains("登录后查看");
            if (blocked) {
                throw new Exception("小红书把这次请求拦了（返回「当前笔记暂时无法浏览」）。\n"
                        + "小红书现在对没登录的请求基本一律拦，需要在上面那一栏贴上你自己的 Cookie：\n"
                        + "电脑浏览器打开这条笔记 → F12 → Network → 任意请求 → 复制 Cookie 整行贴过来。\n"
                        + "贴一次就能一直用（大概一个月有效）。");
            }
            throw new Exception("这条小红书的页面里没有视频地址。\n"
                    + "可能是图文笔记（只有图片，没有音轨），或者这条笔记设了权限。");
        }

        Info info = new Info();
        info.site = "xiaohongshu";
        info.title = title;
        info.artist = "小红书";
        info.url = videoUrl;
        info.ext = "mp4";
        info.referer = "https://www.xiaohongshu.com/";
        return info;
    }

    private static String pickXhsVideoUrl(String json, String noteId) {
        if (json == null || json.isEmpty()) return null;

        // ① originVideoKey → sns-video-bd 无水印直链，最省事
        String key = stringAfter(json, "originVideoKey");
        if (key != null && key.length() > 8 && !key.startsWith("http")) {
            return "https://sns-video-bd.xhscdn.com/" + key;
        }
        // ② masterUrl（带 sign，有时效，但当下能用）
        String u = firstHttpAfter(json, "masterUrl");
        if (u != null) return u;
        // ③ backupUrls 数组里第一条
        u = firstHttpAfter(json, "backupUrls");
        if (u != null) return u;
        // ④ 兜底：整段里第一个 sns-video 域名下的地址
        u = firstHttpAfter(json, "sns-video");
        return u;
    }

    /**
     * 取 `"key":"value"` 里的 value（value 不一定紧跟在 key 后面，
     * 中间可能隔着 `:[` 这类符号，所以按「key 之后第一个字符串」来读）。
     */
    private static String stringAfter(String json, String key) {
        String quoted = "\"" + key + "\"";
        int k = json.indexOf(quoted);
        int from = (k >= 0) ? k + quoted.length() : -1;
        if (k < 0) {
            k = json.indexOf(key);
            from = (k >= 0) ? k + key.length() : -1;
        }
        if (from < 0) return null;
        int q1 = json.indexOf('"', from);
        if (q1 < 0) return null;
        int q2 = q1 + 1;
        boolean esc = false;
        while (q2 < json.length()) {
            char c = json.charAt(q2);
            if (esc) esc = false;
            else if (c == '\\') esc = true;
            else if (c == '"') break;
            q2++;
        }
        if (q2 >= json.length()) return null;
        String v = unescapeSlashes(json.substring(q1 + 1, q2));
        return v == null ? null : v.trim();
    }

    /** key 之后第一个 http(s) 开头的字符串（兼容 `"urls":["http…"]` 这种数组写法） */
    private static String firstHttpAfter(String json, String key) {
        int k = json.indexOf(key);
        int guard = 0;
        while (k >= 0 && guard++ < 30) {
            int h = json.indexOf("http", k);
            if (h < 0) return null;
            // 往回找这个 http 所在的字符串起始引号
            int q1 = json.lastIndexOf('"', h);
            if (q1 < 0) return null;
            int q2 = h;
            boolean esc = false;
            while (q2 < json.length()) {
                char c = json.charAt(q2);
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') break;
                q2++;
            }
            if (q2 >= json.length()) return null;
            String v = unescapeSlashes(json.substring(h, q2));
            if (v != null && v.length() > "http://a".length()) return v;
            k = json.indexOf(key, q2);
        }
        return null;
    }

    private static String randomHex(int n) {
        StringBuilder sb = new StringBuilder();
        java.util.Random r = new java.util.Random();
        for (int i = 0; i < n; i++) sb.append(Integer.toHexString(r.nextInt(16)));
        return sb.toString();
    }

    /** 小红书认 a1 这个 cookie，格式 时间戳 + 6 位随机 + 3 位数字 */
    private static String randomA1() {
        java.util.Random r = new java.util.Random();
        StringBuilder sb = new StringBuilder();
        sb.append(System.currentTimeMillis() / 1000);
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        for (int i = 0; i < 6; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        for (int i = 0; i < 3; i++) sb.append(r.nextInt(10));
        return sb.toString();
    }

    // ------------------------------------------------------------ HTML 小工具

    /** 从 open 位置开始抓一段配平的 JSON（页面里 __APOLLO_STATE__ / __INITIAL_STATE__ 用） */
    private static String grabBalancedJson(String html, int start) {
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        int end = -1;
        int limit = Math.min(html.length(), start + 8 * 1024 * 1024);
        for (int i = start; i < limit; i++) {
            char c = html.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        if (end < 0) return "";
        return html.substring(start, end + 1);
    }

    private static String unescapeSlashes(String s) {
        if (s == null) return null;
        return s.replace("\\/", "/").replace("\\u002F", "/").replace("&amp;", "&");
    }

    private static String matchMeta(String html, String prop) {
        Matcher m = Pattern.compile(
                "<meta[^>]+(?:property|name)=[\"']" + Pattern.quote(prop)
                        + "[\"'][^>]+content=[\"']([^\"']*)[\"']").matcher(html);
        if (m.find()) return m.group(1);
        Matcher m2 = Pattern.compile(
                "<meta[^>]+content=[\"']([^\"']*)[\"'][^>]+(?:property|name)=[\"']"
                        + Pattern.quote(prop) + "[\"']").matcher(html);
        if (m2.find()) return m2.group(1);
        return null;
    }

    private static String matchTag(String html, String tag) {
        Matcher m = Pattern.compile("<" + tag + "[^>]*>(.*?)</" + tag + ">",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String getText(String url, String referer, String ua) throws Exception {
        java.util.HashMap<String, String> h = new java.util.HashMap<>();
        if (referer != null) h.put("Referer", referer);
        return getTextWith(url, h, ua);
    }

    private static String getTextWith(String url, java.util.Map<String, String> headers, String ua)
            throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return getTextWithOnce(url, headers, ua);
            } catch (Exception e) {
                last = e;
                if (!isTransient(e) || attempt == 3) throw e;
                sleep(400L * attempt);
            }
        }
        throw last;
    }

    private static String getTextWithOnce(String url, java.util.Map<String, String> headers, String ua)
            throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(25000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", ua == null ? UA_PC : ua);
            c.setRequestProperty("Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            if (headers != null) {
                for (java.util.Map.Entry<String, String> e : headers.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = readAll(in);
            if (code >= 400) {
                throw new Exception("HTTP " + code + "（页面打不开）");
            }
            return text;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ------------------------------------------------------------ 直链

    private static Info resolveDirect(String url) throws Exception {
        Info info = new Info();
        info.site = "direct";
        String name = url;
        int q = name.indexOf('?');
        if (q > 0) name = name.substring(0, q);
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        if (name.isEmpty()) name = "网络音频";
        try {
            name = java.net.URLDecoder.decode(name, "UTF-8");
        } catch (Exception ignore) {
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            info.ext = name.substring(dot + 1).toLowerCase();
            name = name.substring(0, dot);
        }
        info.title = name;

        // 探一下大小和类型。先用 HEAD，很多 CDN 不认 HEAD（405/501），退回 GET 只读一个字节
        long len = -1;
        String ct = null;
        Exception headErr = null;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("HEAD");
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA_MOBILE);
            c.setRequestProperty("Accept", "*/*");
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            len = c.getContentLengthLong();
            ct = c.getContentType();
        } catch (Exception e) {
            headErr = e;
        } finally {
            if (c != null) c.disconnect();
        }
        if (ct == null) {
            c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(12000);
                c.setReadTimeout(12000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", UA_MOBILE);
                c.setRequestProperty("Accept", "*/*");
                c.setRequestProperty("Range", "bytes=0-2047");
                int code = c.getResponseCode();
                if (code >= 400) throw new Exception("HTTP " + code);
                len = c.getContentLengthLong();
                ct = c.getContentType();
                // 读头字节确认是媒体而不是错误页
                InputStream in = c.getInputStream();
                byte[] hb = new byte[2048];
                int hn = 0;
                while (hn < hb.length) {
                    int r = in.read(hb, hn, hb.length - hn);
                    if (r <= 0) break;
                    hn += r;
                }
                in.close();
                String kind = sniff(hb, hn, ct == null ? "" : ct.toLowerCase());
                if (kind.equals("json") || kind.equals("html")) {
                    throw new Exception("这个地址回的是" + (kind.equals("json") ? "JSON" : "网页")
                            + "，不是音视频" + bodyHint(new String(hb, 0, hn, "UTF-8")));
                }
                if (kind.equals("mp3") || kind.equals("mp4") || kind.equals("mkv")
                        || kind.equals("m3u8") || kind.equals("wav") || kind.equals("ogg")) {
                    info.ext = kind.equals("mp4") ? "mp4" : kind;
                }
            } catch (Exception e) {
                if (headErr != null) {
                    throw new Exception("这个地址打不开：" + headErr.getMessage(), headErr);
                }
                throw new Exception("这个地址打不开：" + e.getMessage(), e);
            } finally {
                if (c != null) c.disconnect();
            }
        }
        if (len > 0) info.size = len;
        if (ct != null) {
            if (ct.contains("mpeg") && !info.ext.equals("mp3")) info.ext = "mp3";
            else if (ct.contains("mp4")) info.ext = "mp4";
        }
        info.url = url;
        return info;
    }

    // ------------------------------------------------------------ 下载

    public static File download(Info info, Progress cb) throws Exception {
        java.util.List<String> cands = new java.util.ArrayList<>();
        if (info.url != null && !info.url.isEmpty()) cands.add(info.url);
        if (info.backup != null) cands.addAll(info.backup);
        if (cands.isEmpty()) throw new Exception("没有可下载的地址");

        Exception last = null;
        for (int i = 0; i < cands.size(); i++) {
            try {
                return downloadOne(info, cands.get(i), cb);
            } catch (Exception e) {
                last = e;
                if (i + 1 < cands.size() && cb != null) {
                    cb.onProgress(0, "这条地址不通，换备用地址重试…");
                }
            }
        }
        throw (last == null ? new Exception("下载失败") : last);
    }

    private static HttpURLConnection openMedia(String mediaUrl, Info info) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(mediaUrl).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA_MOBILE);
        c.setRequestProperty("Accept", "*/*");
        if (info.referer != null && !info.referer.isEmpty()) {
            c.setRequestProperty("Referer", info.referer);
        }
        return c;
    }

    /** 把响应体前几百字节读出来当证据（只在出错时调用） */
    private static String peekBody(HttpURLConnection c, int max) {
        InputStream in = null;
        try {
            in = c.getErrorStream();
            if (in == null) in = c.getInputStream();
            byte[] buf = new byte[max];
            int n = 0;
            while (n < max) {
                int r = in.read(buf, n, max - n);
                if (r <= 0) break;
                n += r;
            }
            return new String(buf, 0, n, "UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignore) {
            }
        }
    }

    /**
     * 服务器拒了、或者回了个网页 —— 把「它到底说了什么」翻译出来。
     * 以前这里只说一句「下载到的内容太小」，等于让用户自己猜是谁拦的。
     */
    private static String bodyHint(String body) {
        if (body == null) return "（服务器没回内容）";
        String t = body.trim();
        if (t.isEmpty()) return "（服务器没回内容）";
        if (t.startsWith("{") || t.startsWith("[")) {
            try {
                JSONObject o = new JSONObject(t);
                int ec = o.optInt("code", 0);
                String em = o.optString("message", o.optString("msg", ""));
                if (em != null && !em.isEmpty()) {
                    return "；服务器说：" + em + (ec != 0 ? "（code=" + ec + "）" : "");
                }
            } catch (Exception ignore) {
            }
        }
        Matcher mt = Pattern.compile("<title[^>]*>([^<]{0,80})", Pattern.CASE_INSENSITIVE).matcher(t);
        if (mt.find()) {
            String ti = mt.group(1).trim();
            if (!ti.isEmpty()) return "；返回的是网页，标题是「" + ti + "」";
        }
        if (t.contains("<html") || t.contains("<!DOCTYPE")) {
            return "；返回的是网页而不是视频流（多半是风控页或登录跳转）";
        }
        String brief = t.length() > 100 ? t.substring(0, 100) + "…" : t;
        return "；内容开头：" + brief.replace('\n', ' ').replace('\r', ' ');
    }

    /**
     * 认格式看文件头，不看 Content-Type。
     * 实测踩过的坑：有的 CDN 把 mp4 标成 text/plain，有的把风控 HTML 页标成 video/mp4。
     * 只有头几个字节的 magic 才可信。
     */
    private static String sniff(byte[] b, int n, String ctype) {
        // mp4 的 ftyp 在偏移 4，所以要 12 字节才够
        if (n >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return "mp4";
        // 其余格式 4 个字节就能认出来（响应再短也照样认，不要拿长度当门槛）
        if (n >= 4) {
            if ((b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45
                    && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3) return "mkv";
            if (b[0] == 'F' && b[1] == 'L' && b[2] == 'V') return "flv";
            if (b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') return "ogg";
            if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F') return "wav";
        }
        if (n >= 3 && b[0] == 'I' && b[1] == 'D' && b[2] == '3') return "mp3";
        if (n >= 2 && (b[0] & 0xFF) == 0xFF && ((b[1] & 0xFF) & 0xE0) == 0xE0) return "mp3";
        int i = 0;
        while (i < n && (b[i] == ' ' || b[i] == '\r' || b[i] == '\n' || b[i] == '\t')) i++;
        if (i < n) {
            int c0 = b[i] & 0xFF;
            if (c0 == '{' || c0 == '[') return "json";
            if (c0 == '<') return "html";
            if (c0 == '#' && n - i >= 7) {
                String s = new String(b, i, 7, java.nio.charset.StandardCharsets.ISO_8859_1);
                if (s.equals("#EXTM3U")) return "m3u8";
            }
        }
        if (ctype != null && !ctype.isEmpty()) {
            if (ctype.contains("mpegurl") || ctype.contains("m3u")) return "m3u8";
            if (ctype.contains("json")) return "json";
            if (ctype.contains("html")) return "html";
        }
        return "unknown";
    }

    /** 让调用方（Activity）也能把解析阶段的失败记下来 */
    public static void noteFail(String url, String msg) {
        logFail(url, msg);
    }

    /** 失败写进 App 外部目录，出问题直接用 adb 读，不用用户截图 */
    private static void logFail(String url, String msg) {
        try {
            File dir = new File(netBaseDir(), "logs");
            if (!dir.exists() && !dir.mkdirs()) return;
            File f = new File(dir, "net.log");
            if (f.length() > 40 * 1024) {
                File old = new File(dir, "net.old.log");
                if (old.exists()) old.delete();
                f.renameTo(old);
                f = new File(dir, "net.log");
            }
            String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date())
                    + " [" + hostOf(url) + "] " + msg.replace('\n', ' ')
                    + "\n    " + url + "\n";
            FileOutputStream fo = new FileOutputStream(f, true);
            fo.write(line.getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    private static File downloadOne(Info info, String mediaUrl, Progress cb)
            throws Exception {
        File out = new File(netCacheDir(), "net_" + System.currentTimeMillis() + "." + info.ext);
        HttpURLConnection c = openMedia(mediaUrl, info);
        int code;
        try {
            code = c.getResponseCode();
        } catch (Exception e) {
            c.disconnect();
            if (!isTransient(e)) {
                String m = "连不上这条地址（" + hostOf(mediaUrl) + "）：" + e.getMessage();
                logFail( mediaUrl, m);
                throw new Exception(m, e);
            }
            sleep(500);
            c = openMedia(mediaUrl, info);
            code = c.getResponseCode();
        }
        if (code >= 400) {
            String body = peekBody(c, 900);
            c.disconnect();
            String m = "拿到地址了，但下载被拒（HTTP " + code + "，" + hostOf(mediaUrl) + "）" + bodyHint(body);
            logFail( mediaUrl, m);
            throw new Exception(m);
        }

        String ctype = c.getContentType() == null ? "" : c.getContentType().toLowerCase();
        InputStream in = new BufferedInputStream(c.getInputStream(), 64 * 1024);
        byte[] head = new byte[2048];
        int hn = 0;
        try {
            while (hn < head.length) {
                int r = in.read(head, hn, head.length - hn);
                if (r <= 0) break;
                hn += r;
            }
        } catch (Exception e) {
            try {
                in.close();
            } catch (Exception ignore) {
            }
            c.disconnect();
            String m = "读数据时被断开了（" + hostOf(mediaUrl) + "）：" + e.getMessage();
            logFail( mediaUrl, m);
            throw new Exception(m);
        }

        String kind = sniff(head, hn, ctype);

        // 风控页 / 错误 JSON：以前只看 Content-Type 会漏（有服务器标成 text/plain）
        if (kind.equals("json") || kind.equals("html")) {
            StringBuilder sb = new StringBuilder(new String(head, 0, hn, "UTF-8"));
            if (hn == head.length) {
                byte[] more = new byte[1200];
                try {
                    int r = in.read(more);
                    if (r > 0) sb.append(new String(more, 0, r, "UTF-8"));
                } catch (Exception ignore) {
                }
            }
            try {
                in.close();
            } catch (Exception ignore) {
            }
            c.disconnect();
            String m = "服务器回的是" + (kind.equals("json") ? "JSON" : "网页")
                    + "，不是音视频（" + hostOf(mediaUrl) + "）" + bodyHint(sb.toString());
            logFail( mediaUrl, m);
            throw new Exception(m);
        }

        // 其实是 HLS 清单（有些地址不带 .m3u8 后缀，只有字节才认得出来）
        if (kind.equals("m3u8")) {
            try {
                in.close();
            } catch (Exception ignore) {
            }
            c.disconnect();
            if (cb != null) cb.onProgress(0, "这是 HLS 播放列表，正在取分片…");
            final Progress outer = cb;
            File f = M3u8.materialize(mediaUrl, netCacheDir(),
                    (pct, msg) -> {
                        if (outer != null) outer.onProgress(pct, msg);
                    });
            if (f != null && f.exists()) return f;
            String m = "这个 HLS 播放列表里没取到分片（" + hostOf(mediaUrl) + "）";
            logFail( mediaUrl, m);
            throw new Exception(m);
        }

        long total = c.getContentLengthLong();
        if (total <= 0) total = info.size;

        long done = 0;
        FileOutputStream fo = new FileOutputStream(out);
        try {
            fo.write(head, 0, hn);          // 已经读出来的头必须原样写进去
            done = hn;
            byte[] buf = new byte[64 * 1024];
            int lastPct = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                fo.write(buf, 0, n);
                done += n;
                if (cb != null && total > 0) {
                    int pct = (int) (done * 100 / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        cb.onProgress(pct, "正在下载 " + pct + "%");
                    }
                }
            }
            if (cb != null) cb.onProgress(100, "下载完成");
        } finally {
            try {
                fo.close();
            } catch (Exception ignore) {
            }
            try {
                in.close();
            } catch (Exception ignore) {
            }
            c.disconnect();
        }

        long got = out.length();
        if (total > 0 && got > 0 && got < total - 64 * 1024 && got < total * 95 / 100) {
            out.delete();
            String m = "下载被中途掐断了：只拿到 " + (got / 1024) + "KB，一共 "
                    + (total / 1024) + "KB（" + hostOf(mediaUrl) + "）";
            logFail( mediaUrl, m);
            throw new Exception(m);
        }
        if (got < 1024) {
            out.delete();
            String m = "只下到 " + got + " 字节，不是音视频（" + hostOf(mediaUrl) + "，类型 "
                    + (ctype.isEmpty() ? "未标注" : ctype) + "）";
            logFail( mediaUrl, m);
            throw new Exception(m);
        }
        return out;
    }

    // ------------------------------------------------------------ 小工具

    /** 带 3 次退避重试的 GET-JSON：手机网络抖动/切基站时第一次常失败，重试就好 */
    private static JSONObject getJson(String api, String referer) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return getJsonOnce(api, referer);
            } catch (Exception e) {
                last = e;
                if (!isTransient(e) || attempt == 3) throw e;
                sleep(400L * attempt);
            }
        }
        throw last;
    }

    private static JSONObject getJsonOnce(String api, String referer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(api).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", UA_MOBILE);
        if (referer != null) c.setRequestProperty("Referer", referer);
        c.setRequestProperty("Accept", "application/json, text/plain, */*");
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = readAll(in);
            if (code >= 400) throw new Exception("接口 HTTP " + code);
            return new JSONObject(text);
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static String follow(String shortUrl) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return followOnce(shortUrl);
            } catch (Exception e) {
                last = e;
                if (!isTransient(e) || attempt == 3) throw e;
                sleep(400L * attempt);
            }
        }
        throw last;
    }

    private static String followOnce(String shortUrl) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(shortUrl).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(12000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", UA_MOBILE);
        try {
            String cur = shortUrl;
            for (int i = 0; i < 6; i++) {
                int code = c.getResponseCode();
                String loc = c.getHeaderField("Location");
                if (code >= 300 && code < 400 && loc != null) {
                    cur = loc.startsWith("http") ? loc : new URL(new URL(cur), loc).toString();
                    c.disconnect();
                    c = (HttpURLConnection) new URL(cur).openConnection();
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(12000);
                    c.setInstanceFollowRedirects(false);
                    c.setRequestProperty("User-Agent", UA_MOBILE);
                    continue;
                }
                return cur;
            }
            return cur;
        } finally {
            c.disconnect();
        }
    }

    private static String firstUrl(String s) {
        Matcher m = Pattern.compile("https?://[^\\s\"'<>]+").matcher(s);
        return m.find() ? m.group() : null;
    }

    /** B站短链域名们（官方换过好几个，宁可多认几个） */
    private static final String[] SHORT_LINK_HOSTS = {
            "b23.tv", "bili2233.cn", "bili22.cn", "bili23.cn", "bili33.cn", "bili22.tv",
    };

    private static boolean isShortLinkHost(String h) {
        if (h == null) return false;
        for (String x : SHORT_LINK_HOSTS) {
            if (h.equalsIgnoreCase(x) || h.equalsIgnoreCase("www." + x)) return true;
        }
        return false;
    }

    private static boolean isBiliHost(String h) {
        if (h == null) return false;
        return h.contains("bilibili.com") || isShortLinkHost(h);
    }

    /** 已经认识、不需要先跟随重定向的站点 */
    private static boolean isKnownSite(String h) {
        if (h == null || h.isEmpty()) return false;
        return isBiliHost(h)
                || h.contains("xhslink.com") || h.contains("xhslink.cn")
                || h.contains("xiaohongshu.com")
                || h.contains("kuaishou.com") || h.contains("chenzhongtech.com")
                || h.contains("gifshow.com") || h.contains("ksurl.cn")
                || h.contains("weixin.qq.com") || h.contains("youtube.") || h.contains("youtu.be");
    }

    /** 路径是不是已经指向一个媒体文件（这种不要跟随，直接交给 MediaExtractor） */
    private static boolean hasMediaExt(String url) {
        if (url == null) return false;
        String low = url.toLowerCase();
        int q = low.indexOf('?');
        if (q > 0) low = low.substring(0, q);
        return low.endsWith(".mp3") || low.endsWith(".m4a") || low.endsWith(".aac")
                || low.endsWith(".mp4") || low.endsWith(".mov") || low.endsWith(".mkv")
                || low.endsWith(".webm") || low.endsWith(".flv") || low.endsWith(".ts")
                || low.endsWith(".m3u8") || low.endsWith(".wav") || low.endsWith(".ogg")
                || low.endsWith(".flac");
    }

    /** 跟随重定向，失败不抛（跟不动就当它是直链，交给后面按直链处理） */
    private static String followQuietly(String url) {
        try {
            return follow(url);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String hostOf(String url) {
        try {
            String h = new URL(url).getHost();
            return h == null ? "" : h.toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------ 错误翻译

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignore) {
        }
    }

    /** 网络抖动类（连不上、超时、连接被重置）才值得重试；403/404 重试也没用 */
    private static boolean isTransient(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException) return true;
            if (t instanceof java.net.SocketTimeoutException) return true;
            if (t instanceof java.io.InterruptedIOException) return true;
            if (t instanceof java.net.SocketException) return true;
            if (t instanceof java.net.UnknownHostException) return true;
            String m = t.getMessage();
            if (m != null) {
                String l = m.toLowerCase();
                if (l.contains("failed to connect") || l.contains("connection reset")
                        || l.contains("timed out") || l.contains("unable to resolve host")
                        || l.contains("econnreset") || l.contains("broken pipe")
                        || l.contains("unexpected end of stream")) return true;
            }
        }
        return false;
    }

    private static boolean hasChinese(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    /**
     * 把英文异常翻译成「人话 + 下一步怎么办」。
     * 之前直接把系统抛的 "Failed to connect to /..." 甩给用户，等于没说。
     */
    public static String explain(Throwable e) {
        if (e == null) return "未知错误";
        String raw = e.getMessage() == null ? e.toString() : e.getMessage();
        String low = raw.toLowerCase();
        String hint;

        boolean dns = false, timeout = false, refused = false, ssl = false;
        int http = 0;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.UnknownHostException) dns = true;
            if (t instanceof java.net.SocketTimeoutException) timeout = true;
            if (t instanceof java.net.ConnectException) refused = true;
            if (t instanceof javax.net.ssl.SSLException) ssl = true;
        }
        java.util.regex.Matcher mh = Pattern.compile("HTTP (\\d{3})").matcher(raw);
        if (mh.find()) {
            try {
                http = Integer.parseInt(mh.group(1));
            } catch (Exception ignore) {
            }
        }
        if (low.contains("unable to resolve host") || low.contains("nodename nor servname")) dns = true;
        if (low.contains("timed out") || low.contains("timeout")) timeout = true;
        if (low.contains("failed to connect") || low.contains("connection refused")) refused = true;
        if (low.contains("certificate") || low.contains("trust anchor")) ssl = true;

        if (dns) {
            hint = "域名解析失败——当前网络（WiFi 或移动数据）解析不了这个站点。\n"
                    + "换个网络试一次；如果不通的是境外站点，那就是这条网络到不了。";
        } else if (timeout) {
            hint = "连接超时——地址是通的，但这个网络到它太慢或者被中途掐断。\n"
                    + "换 WiFi／流量再试一次，多半能过。";
        } else if (refused) {
            hint = "连不上服务器——站点没响应，或者被当前网络拦了（这类境外 CDN 在国内经常这样）。\n"
                    + "换网络再试；一直不行就是这个源在你这条线上用不了。";
        } else if (ssl) {
            hint = "HTTPS 证书校验没过——要么系统时间不对，要么中间有人替换了证书。\n"
                    + "先看手机时间对不对，再换网络试。";
        } else if (http == 403) {
            hint = "服务器拒绝了请求（403）——被风控挡了。\n"
                    + "小红书这类要先在「登录视频号／Cookie」那里贴一次登录信息。";
        } else if (http == 404) {
            hint = "内容不存在（404）——链接可能失效，或作品被删了。";
        } else if (http == 412 || http == 429) {
            hint = "被限流了（HTTP " + http + "）——点太频繁，等一两分钟再试。";
        } else if (http >= 500) {
            hint = "对方服务器出错了（HTTP " + http + "）——不是你的问题，等等再试。";
        } else if (raw.contains("JSONException") || raw.contains("不是预期格式")) {
            hint = "对方返回的数据不是预期格式——大概率是被要求先验证（风控页），"
                    + "或者接口改版了。";
        } else if (hasChinese(raw)) {
            // 我们自己抛的中文提示，原样用，不再套一层
            return raw;
        } else if (e instanceof NullPointerException) {
            hint = "这条链接让程序踩到了没预料的数据（解析到一半遇到空值），"
                    + "多半是那个站点改版了。";
        } else if (e instanceof java.io.IOException) {
            hint = "网络读写出错，连接没能正常结束。换网络再试一次。";
        } else {
            hint = "出现了预料之外的错误。";
        }

        // 附上原始英文 + 出错位置，方便你直接发给我定位
        String brief = raw.length() > 160 ? raw.substring(0, 160) + "…" : raw;
        String where = firstFrame(e);
        StringBuilder tail = new StringBuilder("\n（原始信息：").append(brief);
        if (!where.isEmpty()) tail.append("  @ ").append(where);
        tail.append("）");
        return hint + tail;
    }

    /** 找出第一个属于我们自己的栈帧，没有异常消息时靠它定位 */
    private static String firstFrame(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            StackTraceElement[] st = t.getStackTrace();
            if (st == null) continue;
            for (StackTraceElement s : st) {
                String cn = s.getClassName();
                if (cn != null && cn.startsWith("com.dfy")) {
                    String simple = cn.substring(cn.lastIndexOf('.') + 1);
                    return simple + "." + s.getMethodName() + ":" + s.getLineNumber();
                }
            }
        }
        return "";
    }

    private static String fmt(int sec) {
        return String.format("%d:%02d", sec / 60, sec % 60);
    }
}
