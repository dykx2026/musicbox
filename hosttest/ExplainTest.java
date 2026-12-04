import com.dfy.rustplayer.NetSource;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

/** 电脑上验 NetSource.explain()：喂各种真实异常形态，看输出是不是中文人话 */
public class ExplainTest {
    static int pass = 0, fail = 0;

    static void check(String name, Throwable e, String... mustContain) {
        String out = NetSource.explain(e);
        StringBuilder miss = new StringBuilder();
        for (String m : mustContain) {
            if (!out.contains(m)) miss.append("[").append(m).append("]");
        }
        boolean cn = false;
        for (char c : out.toCharArray()) if (c >= 0x4E00 && c <= 0x9FFF) cn = true;
        if (!cn) miss.append("[无中文]");
        if (miss.length() == 0) {
            pass++;
            System.out.println("  PASS " + name);
        } else {
            fail++;
            System.out.println("  FAIL " + name + " 缺 " + miss);
            System.out.println("      实际: " + out.replace("\n", " / "));
        }
    }

    public static void main(String[] a) {
        // 1. 安卓最常见的那句 Failed to connect to /ip:443
        check("连不上", new ConnectException("Failed to connect to /47.103.1.2:443"), "连不上", "原始信息");

        // 2. 超时
        check("超时", new SocketTimeoutException("failed to connect to api.bilibili.com (port 443) after 15000ms"),
                "超时");

        // 3. DNS
        check("域名解析", new UnknownHostException("Unable to resolve host \"www.youtube.com\": No address associated"),
                "域名解析");

        // 4. SSL
        check("证书", new javax.net.ssl.SSLHandshakeException(
                "java.security.cert.CertPathValidatorException: Trust anchor for certification path not found."),
                "证书");

        // 5. HTTP 403
        check("403", new Exception("HTTP 403（页面打不开）"), "403", "风控");

        // 6. HTTP 404
        check("404", new Exception("地址返回 HTTP 404"), "404");

        // 7. 429
        check("限流", new Exception("接口 HTTP 429"), "限流");

        // 8. 5xx
        check("5xx", new Exception("接口 HTTP 502"), "服务器出错");

        // 9. 我们自己的中文提示必须原样透出，不许套壳
        String mine = "这条 B站 链接里没找到视频号（BV/av），是不是贴错页面了";
        String out9 = NetSource.explain(new Exception(mine));
        if (out9.equals(mine)) {
            pass++;
            System.out.println("  PASS 中文原样透出");
        } else {
            fail++;
            System.out.println("  FAIL 中文被套壳: " + out9);
        }

        // 10. 完全不认识的异常也得给个中文
        check("未知", new Exception("some weird internal thing"), "预料之外", "原始信息");

        System.out.println();
        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
