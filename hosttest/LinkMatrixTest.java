import com.dfy.rustplayer.NetSource;

/**
 * 全平台链接矩阵实测：每一条都必须给出可判断的结果。
 * 判定口径：
 *   OK      = 真的拿到了可下载的媒体地址
 *   ERR     = 抛异常，但异常文案必须是「人能看懂 + 指向下一步」
 *   EXPECT  = 预设就该失败的（网络不通 / 需要登录 / 不是视频）
 */
public class LinkMatrixTest {

    static int pass = 0, fail = 0;

    public static void main(String[] a) {
        String[][] cases = {
                // ---------- B站：各种链接形态
                {"B站-标准BV", "https://www.bilibili.com/video/BV1FR1azREux", "OK"},
                {"B站-带跟踪参数", "https://www.bilibili.com/video/BV1t5kHzhEGx?spm_id_from=333.1007&vd_source=abc", "OK"},
                {"B站-裸BV号", "BV1czkzzMEip", "OK"},
                {"B站-版权内容(m站)", "https://m.bilibili.com/video/BV1zukCz5EBX", "ERR"},
                {"B站-av号链接", "https://www.bilibili.com/video/av117720490180883", "OK"},
                {"B站-短链b23.tv", "https://b23.tv/DpfRGrZ", "OK"},
                {"B站-短链bili2233", "https://bili2233.cn/DpfRGrZ", "OK"},
                {"B站-多P带p参数", "https://www.bilibili.com/video/BV1AikzzgE7J?p=2", "OK"},
                {"B站-夹在文字里", "看看这个 https://www.bilibili.com/video/BV1rdkBzqEB9 挺好看", "OK"},
                {"B站-热门1", "https://www.bilibili.com/video/BV1Lo1DzKEci", "OK"},
                {"B站-热门2", "https://www.bilibili.com/video/BV1wg1CzsEBu", "OK"},

                // ---------- 快手
                {"快手-PC短video", "https://www.kuaishou.com/short-video/3xq6vcny33w5ffm", "OK"},
                {"快手-已失效作品", "https://www.kuaishou.com/short-video/3xfgvvqcfkth7v4", "ERR"},

                // ---------- 小红书（未登录必失败，但要给对提示）
                {"小红书-xhslink短链", "https://xhslink.com/o/1WiQ1QI6Uc0", "ERR"},
                {"小红书-笔记页", "https://www.xiaohongshu.com/explore/65f0a3a9000000000d00b5f8", "ERR"},

                // ---------- 直链
                {"直链-mp4", "https://www.w3schools.com/html/mov_bbb.mp4", "OK"},

                {"直链-m3u8", "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", "OK"},
                {"直链-mp3", "https://www.w3schools.com/html/horse.mp3", "OK"},
                {"B站-不存在的BV", "https://www.bilibili.com/video/BV1xx411c7mZ", "ERR"},

                // ---------- 该被明确拒绝的
                {"YouTube-网络不通", "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "EXPECT"},
                {"YouTube-短链", "https://youtu.be/dQw4w9WgXcQ", "EXPECT"},
                {"视频号-分享链", "https://channels.weixin.qq.com/web/pages/feed?eid=export%2FUzFfAgtgekIEAQAAAAAA", "EXPECT"},
                {"视频号-wxv串", "https://finder.video.qq.com/251/20302/stodownload?encfilekey=wxv_1234567890", "EXPECT"},
                {"乱输入", "这不是链接", "ERR"},
                {"空输入", "", "ERR"},
        };

        for (String[] c : cases) {
            run(c[0], c[1], c[2]);
        }

        System.out.println();
        System.out.println("=== 通过 " + pass + " / 失败 " + fail + " / 共 " + (pass + fail));
        if (fail > 0) {
            System.out.println("LINKMATRIX_FAILED");
            System.exit(1);
        }
        System.out.println("LINKMATRIX_OK");
    }

    static void run(String name, String url, String expect) {
        long t0 = System.currentTimeMillis();
        try {
            NetSource.Info i = NetSource.resolve(url);
            long ms = System.currentTimeMillis() - t0;
            boolean wantOk = "OK".equals(expect);
            // 拿到的地址必须是 http 开头、且不是网页
            boolean sane = i.url != null && i.url.startsWith("http")
                    && i.ext != null && !i.ext.isEmpty();
            if (wantOk && sane) {
                pass++;
                System.out.println("[PASS] " + name + "  " + i.site + " " + i.ext
                        + " " + (i.size > 0 ? (i.size / 1024) + "KB" : "?") + " " + ms + "ms");
                System.out.println("       " + clip(i.title, 40) + "  |  " + clip(i.url, 70));
            } else if (wantOk) {
                fail++;
                System.out.println("[FAIL] " + name + " 期望 OK，但拿到的地址不合规: " + i.url);
            } else {
                // 期望失败的却成功了
                fail++;
                System.out.println("[FAIL] " + name + " 期望 " + expect + "，但解析成功了");
            }
        } catch (Exception e) {
            long ms = System.currentTimeMillis() - t0;
            String msg = e.getMessage() == null ? "(无消息)" : e.getMessage();
            boolean wantErr = !"OK".equals(expect);
            // 错误文案必须是人话：不能是英文栈、不能空
            boolean human = msg.length() > 4 && !msg.contains("Failed to connect to /")
                    && !msg.startsWith("java.") && !msg.contains("Exception:");
            if (wantErr && human) {
                pass++;
                System.out.println("[PASS] " + name + "  拒绝得当 " + ms + "ms");
                System.out.println("       " + clip(msg.replace("\n", " / "), 80));
            } else {
                fail++;
                System.out.println("[FAIL] " + name + "  文案不合格: " + clip(msg, 100));
            }
        }
    }

    static String clip(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
