import com.dfy.rustplayer.NetSource;

public class RealLinkTest {
    public static void main(String[] a) {
        String[] urls = {
                "https://www.kuaishou.com/short-video/3xq6vcny33w5ffm",
                "https://www.kuaishou.com/short-video/3xfgvvqcfkth7v4",
                "https://xhslink.com/o/1WiQ1QI6Uc0",
                "https://xhslink.com/o/6oKW7wkJf09",
        };
        for (String u : urls) {
            System.out.println("\n--- " + u);
            try {
                long t0 = System.currentTimeMillis();
                NetSource.Info i = NetSource.resolve(u);
                long ms = System.currentTimeMillis() - t0;
                System.out.println("  site=" + i.site + "  title=" + i.title);
                System.out.println("  url=" + i.url);
                System.out.println("  ext=" + i.ext + "  size=" + i.size + "  用时 " + ms + "ms");
                if (i.note != null && !i.note.isEmpty()) System.out.println("  note=" + i.note);
            } catch (Exception e) {
                System.out.println("  抛异常: " + e.getMessage());
            }
        }
    }
}
