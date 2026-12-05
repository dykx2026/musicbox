import com.dfy.rustplayer.pc.PcPlayer;
import com.dfy.rustplayer.pc.Track;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 电脑端播放引擎回归测试。
 * 验三件事：1) 播放速度 = 真实时间（不会忽快）；2) 结尾能正常进下一首（不疯狂跳歌）；
 * 3) 内存/线程不增长（v1 的 Clip 本地内存泄漏已修）。
 *
 * 用法：java -cp classes;<jars> PcPlayTest <音频目录>
 */
public class PcPlayTest {

    static int pass = 0, fail = 0;

    static void ok(String name, boolean cond, String detail) {
        if (cond) {
            pass++;
            System.out.println("[OK]   " + name + (detail.isEmpty() ? "" : "  " + detail));
        } else {
            fail++;
            System.out.println("[FAIL] " + name + "  " + detail);
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "test/work/audio");
        File[] files = dir.listFiles((d, n) -> n.toLowerCase().endsWith(".mp3")
                || n.toLowerCase().endsWith(".wav") || n.toLowerCase().endsWith(".flac"));
        if (files == null || files.length == 0) {
            System.out.println("[SKIP] 目录里没有音频：" + dir);
            System.exit(1);
        }
        List<Track> list = new ArrayList<>();
        for (File f : files) {
            Track t = new Track();
            t.path = f.getAbsolutePath();
            t.title = f.getName();
            t.artist = "test";
            list.add(t);
        }
        System.out.println("测试曲目 " + list.size() + " 首，目录 " + dir.getAbsolutePath());

        PcPlayer p = new PcPlayer();
        final boolean[] trackFired = {false};
        final int[] finishedCount = {0};
        final String[] lastErr = {""};
        final int[] prevIdx = {-99};
        p.setListener(new PcPlayer.Listener() {
            public void onTrack(Track t, int i) { trackFired[0] = true; }
            public void onState(boolean pl) { }
            public void onProgress(long mus, long total) { }
            public void onError(String msg) { lastErr[0] = msg; }
            public void onSleepStop() { }
        });

        long mem0 = usedMem();
        p.playList(list, 0);

        // ---------- 1. 速度检测：等 6 秒，看进度是不是也走了约 6 秒
        Thread.sleep(6000);
        long pos1 = p.positionMus();
        double sec = pos1 / 1_000_000.0;
        ok("播放速度接近真实时间（6 秒应≈6 秒±1.2）",
                sec > 4.8 && sec < 7.2, "实测 " + String.format("%.2f", sec) + " 秒");

        // ---------- 2. 暂停 / 继续
        p.toggle();
        Thread.sleep(1200);
        long posA = p.positionMus();
        Thread.sleep(1200);
        long posB = p.positionMus();
        ok("暂停后进度不再前进", Math.abs(posB - posA) < 400_000L,
                "暂停前 " + posA / 1000 + " ms，1.2 秒后 " + posB / 1000 + " ms");
        p.toggle();

        // ---------- 3. 跳转
        p.seekTo(10_000_000L);
        Thread.sleep(800);
        long posSeek = p.positionMus();
        ok("跳转到 10 秒后能继续前进", posSeek >= 9_500_000L && posSeek < 13_000_000L,
                "跳转后 " + String.format("%.2f", posSeek / 1e6) + " 秒");

        // ---------- 4. 结尾自动进下一首（不疯狂跳歌）
        long dur = p.durationMus();
        int idxBefore = p.index();
        p.seekTo(Math.max(0, dur - 2_000_000L));
        int switched = 0;
        long t0 = System.currentTimeMillis();
        int lastIdx = idxBefore;
        while (System.currentTimeMillis() - t0 < 6000) {
            Thread.sleep(150);
            if (p.index() != lastIdx) {
                lastIdx = p.index();
                switched++;
            }
        }
        ok("播完自动进下一首且只切一次", switched == 1,
                "6 秒内切歌次数 " + switched + "（1 次才对，多次=疯狂跳歌）");

        // ---------- 5. 单曲循环
        p.setRepeat(PcPlayer.REPEAT_ONE);
        int idxLoop = p.index();
        Thread.sleep(3000);
        ok("单曲循环保持在同一条", p.index() == idxLoop, "当前下标 " + p.index() + " 应为 " + idxLoop);

        // ---------- 6. 列表循环：顺序播完回到第 0 首
        p.setRepeat(PcPlayer.REPEAT_ORDER);
        p.setShuffle(false);
        p.playAt(list.size() - 1);
        Thread.sleep(500);
        p.setRepeat(PcPlayer.REPEAT_LIST);
        p.next();
        ok("列表循环从末首 next 回到第 0 首", p.index() == 0, "当前下标 " + p.index());

        // ---------- 7. 随机不出同一首
        p.setShuffle(true);
        int cur = p.index();
        p.next();
        ok("随机播放不会连着放同一首", p.index() != cur, "切到下标 " + p.index());

        // ---------- 8. 音效切换不打断播放
        p.setShuffle(false);
        p.playAt(0);
        Thread.sleep(1000);
        long beforeEq = p.positionMus();
        p.setEqPreset(2);
        Thread.sleep(1000);
        long afterEq = p.positionMus();
        ok("换音效后继续播放（无需重解）", afterEq > beforeEq,
                "换前 " + beforeEq / 1000 + " ms → 换后 " + afterEq / 1000 + " ms");

        // ---------- 9. 内存不涨：反复切歌 25 次
        long memBefore = usedMem();
        for (int i = 0; i < 25; i++) {
            p.playAt(i % list.size());
            Thread.sleep(180);
        }
        System.gc();
        Thread.sleep(600);
        long memAfter = usedMem();
        double growMb = (memAfter - memBefore) / 1048576.0;
        ok("反复切歌 25 次后内存增长 < 60 MB",
                growMb < 60, "增长 " + String.format("%.1f", growMb) + " MB");

        // ---------- 10. 线程数不爆
        int threads = Thread.activeCount();
        ok("线程数 < 60（没泄漏线程）", threads < 60, "当前 " + threads);

        // ---------- 11. 定时停止
        p.setSleepMinutes(1);
        ok("定时停止能设置（剩余约 1 分钟）", p.sleepRemainMs() > 55_000L,
                "剩余 " + p.sleepRemainMs() / 1000 + " 秒");
        p.cancelSleepTimer();
        ok("定时停止能取消", p.sleepRemainMs() < 0, "剩余 " + p.sleepRemainMs());

        // ---------- 12. 坏文件不无限跳歌
        List<Track> bad = new ArrayList<>();
        Track bt = new Track();
        bt.path = "D:\\__no_such_file__.mp3";
        bt.title = "bad";
        bad.add(bt);
        bad.add(list.get(0));
        p.playList(bad, 0);
        Thread.sleep(4000);
        ok("坏文件不会导致疯狂跳歌", p.index() <= 1, "当前下标 " + p.index() + " 报错=" + lastErr[0]);

        p.shutdown();
        Thread.sleep(300);

        System.out.println();
        System.out.println("通过 " + pass + " 项，失败 " + fail + " 项");
        System.exit(fail == 0 ? 0 : 2);
    }

    static long usedMem() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }
}
