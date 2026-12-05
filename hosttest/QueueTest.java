import com.dfy.rustplayer.Track;

import java.util.ArrayList;
import java.util.List;

/**
 * 队列索引漂移 / 点歌定位 的回归测试（纯电脑端，不碰 Android）。
 *
 * 背景：用户报「点了一首歌，播放的却是另一首歌」。
 * 两条机制都会造成这个现象：
 *   1) cur 是个裸下标，队列增删后它指到别的歌上（setPlaylist 不修正）；
 *   2) 点歌时按裸 path 找位置，遇到同名不同文件会定位到错行。
 * 这里把修复后的判定逻辑复刻出来跑一遍。
 */
public class QueueTest {

    private static int pass = 0;
    private static int fail = 0;

    static void ok(String what) {
        pass++;
        System.out.println("PASS " + what);
    }

    static void bad(String what, String got) {
        fail++;
        System.out.println("FAIL " + what + "  -> " + got);
    }

    static void eq(String what, Object expect, Object got) {
        if (expect == null ? got == null : expect.equals(got)) ok(what);
        else bad(what, "期望 " + expect + " 实际 " + got);
    }

    // ---------------- 被复刻的两段逻辑（与 PlayerService / MainActivity 一致） ----------------

    /** PlayerService.setPlaylist 的 cur 重定位 */
    static int relocate(List<Track> oldList, int cur, List<Track> tracks) {
        String keep = (cur >= 0 && cur < oldList.size()) ? oldList.get(cur).key() : null;
        List<Track> list = new ArrayList<>(tracks);
        int nc = -1;
        if (keep != null) {
            for (int i = 0; i < list.size(); i++) {
                if (keep.equals(list.get(i).key())) {
                    nc = i;
                    break;
                }
            }
        }
        if (nc < 0 && cur >= 0 && cur < list.size()) nc = cur;
        if (list.isEmpty()) nc = -1;
        return nc;
    }

    /** MainActivity.playTrack 的定位（key 优先，退化到 path） */
    static int locate(List<Track> queue, Track t) {
        String k = t.key();
        for (int i = 0; i < queue.size(); i++) {
            if (k.equals(queue.get(i).key())) return i;
        }
        if (!t.path.isEmpty()) {
            for (int i = 0; i < queue.size(); i++) {
                if (t.path.equals(queue.get(i).path)) return i;
            }
        }
        return -1;
    }

    static Track mk(int id, String title, String path) {
        return new Track(id, title, "歌手", "专辑", path, 60000);
    }

    public static void main(String[] args) {
        // 1. key 规则必须和 Rust 侧 Track::key() 完全一致
        eq("id 非 0 用 i{id}", "i42", mk(42, "A", "/x/a.mp3").key());
        eq("id 为 0 用 p{path}", "p/storage/e.mp3", mk(0, "A", "/storage/e.mp3").key());

        // 2. 队列前面插入新歌：cur 必须跟着那首歌走
        List<Track> q = new ArrayList<>();
        Track a = mk(1, "A", "/m/a.mp3");
        Track b = mk(2, "B", "/m/b.mp3");
        Track c = mk(3, "C", "/m/c.mp3");
        q.add(a);
        q.add(b);
        q.add(c);
        int cur = 1; // 正在播 B

        List<Track> q2 = new ArrayList<>();
        q2.add(mk(9, "X", "/m/x.mp3"));
        q2.addAll(q);
        int nc = relocate(q, cur, q2);
        eq("队首插入后仍指向 B", "B", q2.get(nc).title);
        eq("下标已从 1 变成 2", 2, nc);

        // 3. 队列前面删掉一首：cur 必须前移
        List<Track> q3 = new ArrayList<>(q);
        q3.remove(0);
        int nc3 = relocate(q, cur, q3);
        eq("删掉前面的歌后仍指向 B", "B", q3.get(nc3).title);
        eq("下标已从 1 变成 0", 0, nc3);

        // 4. 正在播的歌被删掉：不能越界，且退出边界要安全
        List<Track> q4 = new ArrayList<>();
        q4.add(a);
        q4.add(c);
        int nc4 = relocate(q, 1, q4);   // B 被删了
        if (nc4 >= 0 && nc4 < q4.size()) ok("当前歌被删后下标仍合法：" + nc4);
        else bad("当前歌被删后下标越界", String.valueOf(nc4));

        // 5. 队列被清空：cur 必须是 -1（否则 next/prev 会拿越界下标乱跳）
        eq("队列清空后 cur=-1", -1, relocate(q, cur, new ArrayList<>()));

        // 6. 同名不同目录：按 key 定位必须命中正确的那条
        Track dup1 = mk(11, "晴天", "/m/list1/晴天.mp3");
        Track dup2 = mk(12, "晴天", "/m/list2/晴天.mp3");
        List<Track> q6 = new ArrayList<>();
        q6.add(dup1);
        q6.add(dup2);
        eq("同名不同文件：定位到第 2 条", 1, locate(q6, dup2));
        eq("同名不同文件：定位到第 1 条", 0, locate(q6, dup1));

        // 7. 同一首歌来自两个来源（id=0 的临时对象 vs 扫描进来的 id）
        Track online = mk(0, "Lemon", "http://x/lemon.m4a");
        Track localAfter = mk(77, "Lemon", "http://x/lemon.m4a");
        List<Track> q7 = new ArrayList<>();
        q7.add(online);
        eq("同 path 但 id 不同：退化到 path 也要能找到", 0, locate(q7, localAfter));

        // 8. 队列里根本不存在：必须返回 -1（界面会提示，不会误播别的）
        eq("不在队列里返回 -1", -1, locate(q6, mk(99, "别人的歌", "/m/zzz.mp3")));

        // 9. 长队列随机增删 200 轮，cur 永远指向同一首歌或安全退出
        List<Track> big = new ArrayList<>();
        for (int i = 0; i < 40; i++) big.add(mk(100 + i, "T" + i, "/m/t" + i + ".mp3"));
        int bad_ = 0;
        java.util.Random rnd = new java.util.Random(20261204);
        int curIdx = 7;
        for (int step = 0; step < 200; step++) {
            List<Track> next = new ArrayList<>(big);
            int op = rnd.nextInt(3);
            if (op == 0 && next.size() > 3) {
                int at = rnd.nextInt(next.size());
                if (at != curIdx) next.remove(at);
            } else if (op == 1) {
                next.add(rnd.nextInt(next.size() + 1),
                        mk(900 + step, "N" + step, "/m/n" + step + ".mp3"));
            } else if (next.size() > 5) {
                int from = rnd.nextInt(next.size());
                int to = rnd.nextInt(next.size());
                if (from != to) next.add(to, next.remove(from));
            }
            String wantT = big.get(curIdx).title;
            String wantP = big.get(curIdx).path;
            int n = relocate(big, curIdx, next);
            boolean stillThere = false;
            for (Track t : next) if (t.path.equals(wantP)) stillThere = true;
            if (n < -1 || n >= next.size()) {
                bad_++;
            } else if (stillThere && !next.get(n).path.equals(wantP)) {
                bad_++;
                System.out.println("   漂移：想 " + wantT + " 实际 " + next.get(n).title);
            }
            big = next;
            curIdx = n;
        }
        if (bad_ == 0) ok("200 轮随机增删/移动，cur 始终跟随当前曲目");
        else bad("200 轮随机增删，漂移 " + bad_ + " 次", "");

        // 10. 点歌定位在随机队列上也不会指错
        int wrong = 0;
        for (int i = 0; i < big.size(); i++) {
            Track want = big.get(i);
            if (locate(big, want) != i) wrong++;
        }
        if (wrong == 0) ok("队列里每一首都能定位到自己（" + big.size() + " 首）");
        else bad("定位错位 " + wrong + " 首", "");

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
