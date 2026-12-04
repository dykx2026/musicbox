// 电脑端：用「和真实页面同结构的 HTML/JSON 样本」验证快手 / 小红书 的提取逻辑。
// 页面本身是 JS 渲染的，公开列表页抓不到作品号，所以这部分用样本（fixture）验，
// 能被样本证实的：JSON 配平抓取、字段优先级、转义还原、标题清洗。
// 不能证实的：线上站点当前是否还这个结构 —— 这部分得用真链接跑一次才知道。
//
// 编译运行见 run_nettest.bat 里的 NetParseTest 段
import com.dfy.rustplayer.NetSource;

import java.lang.reflect.Method;

public class NetParseTest {
    static int pass = 0, fail = 0;

    static void ok(String name, String detail) {
        pass++;
        System.out.println("  [PASS] " + name + (detail == null ? "" : "  -> " + detail));
    }

    static void bad(String name, String why) {
        fail++;
        System.out.println("  [FAIL] " + name + "  -> " + why);
    }

    static Method m(String name, Class<?>... sig) throws Exception {
        Method x = NetSource.class.getDeclaredMethod(name, sig);
        x.setAccessible(true);
        return x;
    }

    static void eq(String name, String got, String want) {
        if (want == null ? got == null : want.equals(got)) ok(name, got);
        else bad(name, "期望 [" + want + "] 实际 [" + got + "]");
    }

    /** 短链考点：B站短链域名换过好几个，漏认一个就会把短链当媒体直链去下（下回来是网页） */
    static void testShortLinks() throws Exception {
        System.out.println("\n[B站短链识别]");
        Method isShort = m("isShortLinkHost", String.class);
        Method isBili = m("isBiliHost", String.class);
        Method isKnown = m("isKnownSite", String.class);
        Method hasExt = m("hasMediaExt", String.class);

        String[] bili = {"b23.tv", "www.b23.tv", "bili2233.cn", "www.bili2233.cn",
                "bili22.cn", "bili23.cn", "bili33.cn", "bili22.tv"};
        for (String h : bili) {
            boolean v = (Boolean) isShort.invoke(null, h);
            if (v) ok("短链域名 " + h, "认得");
            else bad("短链域名 " + h, "没认出来 → 会被当成直链下载，报「返回的是网页」");
        }
        String[] notBili = {"bilibili.org", "b23.com.cn", "notb23.tv", "example.com", "bilibili.com"};
        for (String h : notBili) {
            boolean v = (Boolean) isShort.invoke(null, h);
            if (!v) ok("非短链 " + h, "正确排除");
            else bad("非短链 " + h, "误认为短链");
        }

        if ((Boolean) isBili.invoke(null, "bili2233.cn")) ok("bili2233.cn 归入 B站", null);
        else bad("bili2233.cn 归入 B站", "没归进去，路由会走错");

        if ((Boolean) isKnown.invoke(null, "bili2233.cn")) ok("bili2233.cn 是已知站点", null);
        else bad("bili2233.cn 是已知站点", "没算已知站点，会多跟一次重定向");

        if ((Boolean) isKnown.invoke(null, "www.kuaishou.com")) ok("快手是已知站点", null);
        else bad("快手是已知站点", "没算已知站点");

        if ((Boolean) hasExt.invoke(null, "https://a.com/b.mp3?x=1")) ok("直链识别 mp3（带参数）", null);
        else bad("直链识别 mp3（带参数）", "带查询串就没认出来");
        if ((Boolean) hasExt.invoke(null, "https://a.com/b.m3u8")) ok("直链识别 m3u8", null);
        else bad("直链识别 m3u8", null);
        if (!((Boolean) hasExt.invoke(null, "https://bili2233.cn/DpfRGrZ"))) ok("短链不算媒体直链", null);
        else bad("短链不算媒体直链", "被当成直链了，这正是本次 bug 的成因");
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== 快手 / 小红书 解析逻辑（样本驱动）==");
        testShortLinks();

        Method firstMp4 = m("firstMp4After", String.class, int.class);
        Method grabJson = m("grabBalancedJson", String.class, int.class);
        Method cleanKs = m("cleanKuaishouTitle", String.class);
        Method pickXhs = m("pickXhsVideoUrl", String.class, String.class);
        Method unesc = m("unescapeSlashes", String.class);

        System.out.println("\n[快手：从手机 H5 页的 mainMvUrls 取直链]");

        // 手机页 v.m.chenzhongtech.com 的 SSR 数据里 mainMvUrls 带无水印直链
        String ks = "{\"mainMvUrls\":[{\"url\":"
                + "\"https://v1.kwaicdn.com/upic/2024/01/x.mp4?tag=1&clientCacheKey=abc\"}],"
                + "\"caption\":\"测试 #音乐\"}";
        eq("从 mainMvUrls 取到直链",
                (String) firstMp4.invoke(null, ks, ks.indexOf("mainMvUrls")),
                "https://v1.kwaicdn.com/upic/2024/01/x.mp4?tag=1&clientCacheKey=abc");

        // 没有 mainMvUrls 时整段兜底，也要能抓到
        String ks2 = "{\"other\":{\"playUrl\":"
                + "\"https://v3.kwaicdn.com/play.mp4\"}}";
        eq("没有 mainMvUrls 时整段兜底",
                (String) firstMp4.invoke(null, ks2, ks2.indexOf("playUrl")),
                "https://v3.kwaicdn.com/play.mp4");

        eq("整段都没地址时返回 null", (String) firstMp4.invoke(null, "{\"a\":1}", 0), null);
        eq("空串返回 null", (String) firstMp4.invoke(null, "", 0), null);

        System.out.println("\n[快手：标题清洗]");
        eq("砍掉话题标签", (String) cleanKs.invoke(null, "好听的歌 #音乐 #翻唱"), "好听的歌");
        eq("砍掉后缀", (String) cleanKs.invoke(null, "某某翻唱 - 快手"), "某某翻唱");
        eq("空标题有兜底", (String) cleanKs.invoke(null, "   "), "快手视频");

        System.out.println("\n[小红书：视频地址优先级]");
        String xhs = "{\"note\":{\"noteDetailMap\":{\"65f0aaaa000000001e00bbbb\":{\"note\":{"
                + "\"type\":\"video\",\"title\":\"风景\","
                + "\"video\":{\"consumer\":{\"originVideoKey\":"
                + "\"pre_post\\/1040g2t0\\/abc123\"},"
                + "\"media\":{\"stream\":{\"h264\":[{\"masterUrl\":"
                + "\"http:\\/\\/sns-video-bd.xhscdn.com\\/stream.mp4?sign=xyz\"}]}}}}}}}}";
        eq("优先用 originVideoKey 拼无水印直链",
                (String) pickXhs.invoke(null, xhs, "65f0aaaa000000001e00bbbb"),
                "https://sns-video-bd.xhscdn.com/pre_post/1040g2t0/abc123");

        String xhs2 = "{\"note\":{\"video\":{\"media\":{\"stream\":{\"h264\":"
                + "[{\"masterUrl\":\"http:\\/\\/sns-video-bd.xhscdn.com\\/s.mp4?sign=a\"}]}}}}}";
        eq("没有 originVideoKey 时用 masterUrl",
                (String) pickXhs.invoke(null, xhs2, "x"),
                "http://sns-video-bd.xhscdn.com/s.mp4?sign=a");

        String xhs3 = "{\"note\":{\"video\":{\"media\":{\"stream\":{\"h264\":"
                + "[{\"backupUrls\":[\"http:\\/\\/sns-video-hw.xhscdn.com\\/b.mp4\"]}]}}}}}";
        eq("再退到 backupUrls", (String) pickXhs.invoke(null, xhs3, "x"),
                "http://sns-video-hw.xhscdn.com/b.mp4");

        eq("图文笔记（无视频）返回 null", (String) pickXhs.invoke(null,
                "{\"note\":{\"type\":\"normal\"}}", "x"), null);

        System.out.println("\n[__INITIAL_STATE__ 配平抓取]");
        String html = "<script>window.__INITIAL_STATE__={\"a\":{\"b\":\"含 } 和 { 的字符串\"},"
                + "\"c\":[1,2]}</script><script>var x={}</script>";
        int at = html.indexOf('{', html.indexOf("__INITIAL_STATE__"));
        String need = "{\"a\":{\"b\":\"含 } 和 { 的字符串\"},\"c\":[1,2]}";
        eq("字符串里的花括号不影响配平", (String) grabJson.invoke(null, html, at), need);

        String escHtml = "{\"k\":\"a\\\"b}c\"}";
        int at2 = escHtml.indexOf('{');
        eq("转义引号不提前结束", (String) grabJson.invoke(null, escHtml, at2), escHtml);

        eq("斜杠转义还原", (String) unesc.invoke(null, "https:\\/\\/a.com\\/b.mp4"),
                "https://a.com/b.mp4");

        System.out.println("\n----------------------------");
        System.out.println("通过 " + pass + " / 失败 " + fail);
        if (fail > 0) {
            System.out.println("NETPARSE_FAIL");
            System.exit(1);
        }
        System.out.println("NETPARSE_OK");
    }
}
