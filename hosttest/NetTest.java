// 电脑端在线音源测试：用 JDK 直接跑 NetSource.resolve()，不需要手机。
// 只测解析（resolve），不测下载（download 需要 Android Context）。
//
// 编译运行见 run_nettest.bat
import com.dfy.rustplayer.NetSource;

public class NetTest {
    static int pass = 0, fail = 0;

    static void ok(String name, String detail) {
        pass++;
        System.out.println("  [PASS] " + name + (detail.isEmpty() ? "" : "  -> " + detail));
    }

    static void bad(String name, String why) {
        fail++;
        System.out.println("  [FAIL] " + name + "  -> " + why);
    }

    // 期望成功解析出可下载地址
    static void expectOk(String name, String input) {
        try {
            NetSource.Info i = NetSource.resolve(input);
            if (i.url == null || i.url.isEmpty()) {
                bad(name, "解析成功但 url 为空");
                return;
            }
            if (!i.url.startsWith("http")) {
                bad(name, "url 不是 http 开头: " + i.url);
                return;
            }
            ok(name, i.site + " | " + i.title + " | " + i.ext + " | "
                    + (i.size / 1024 / 1024) + "MB | " + i.durSec + "s");
        } catch (Exception e) {
            bad(name, "抛异常: " + e.getMessage());
        }
    }

    // 期望抛出异常，且异常信息里包含某个关键词
    static void expectErr(String name, String input, String keyword) {
        try {
            NetSource.Info i = NetSource.resolve(input);
            bad(name, "本该失败却成功了: " + i.url);
        } catch (Exception e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (keyword != null && !m.contains(keyword)) {
                bad(name, "报错信息不含「" + keyword + "」: " + m);
            } else {
                ok(name, "按预期报错: " + m);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("== 在线音源解析测试（电脑端，JDK 直跑）==");

        System.out.println("\n[B站 各种链接形式]");
        expectOk("完整网页链接", "https://www.bilibili.com/video/BV1Mr1ezGEva");
        expectOk("带跟踪参数", "https://www.bilibili.com/video/BV1Mr1ezGEva?spm_id_from=333.1007&vd_source=abc");
        expectOk("裸 BV 号", "BV1Mr1ezGEva");
        expectOk("短链 b23.tv", "https://b23.tv/BV1Mr1ezGEva");
        expectOk("av 号", "av117710809734696");
        expectOk("带 P 参数", "https://www.bilibili.com/video/BV1Y11kzrEMd?p=1");
        expectOk("链接前后有文字", "看这个 https://www.bilibili.com/video/BV1Mr1ezGEva 好听");

        System.out.println("\n[直链]");
        expectOk("mp3 直链", "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-1.mp3");

        System.out.println("\n[微信视频号：必须给出明确的不支持说明]");
        expectErr("视频号链接", "https://channels.weixin.qq.com/web/pages/feed?finderUserName=x",
                "视频号");
        expectErr("wxv 加密标识", "https://finder.video.qq.com/251/20302/stodownload?encfilekey=wxv_123456",
                "视频号");

        System.out.println("\n[小红书 / 快手：没有笔记号时要报得清楚，不能静默]");
        expectErr("小红书首页（不是笔记）", "https://www.xiaohongshu.com/explore", "笔记号");
        expectErr("快手首页（不是作品）", "https://www.kuaishou.com/new-reco", null);

        System.out.println("\n[该失败的]");
        expectErr("YouTube（网络不通）", "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "YouTube");
        expectErr("youtu.be 短链", "https://youtu.be/dQw4w9WgXcQ", "YouTube");
        expectErr("空输入", "   ", "粘一条链接");
        expectErr("不是链接", "随便打几个字", "没认出");
        expectErr("不存在的 BV", "https://www.bilibili.com/video/BV1aaaaaaaaa", null);

        System.out.println("\n----------------------------");
        System.out.println("通过 " + pass + " / 失败 " + fail);
        if (fail > 0) {
            System.out.println("NETTEST_FAIL");
            System.exit(1);
        }
        System.out.println("NETTEST_OK");
    }
}
