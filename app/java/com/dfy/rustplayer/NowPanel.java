package com.dfy.rustplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.text.InputType;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 播放页（参照 QQ 音乐「正在播放」那张卡做的）。
 *
 * 版式从上到下：
 *   收起按钮 + 「正在播放」+ 播放模式
 *   大唱片（播放时转）
 *   歌名 / 歌手（居中）
 *   进度条 + 已播/剩余时间
 *   五个控制键：循环模式 / 上一首 / 播放暂停 / 下一首 / 音效
 *   下面是可滚动的详情区（文件位置、详情、音效预设）
 *
 * 打开方式：底部播放条点一下或上滑。整页支持下滑关闭。
 */
public class NowPanel {

    private final Activity a;
    private final FrameLayout root;
    private final LinearLayout sheet;

    private final TextView tvName;
    private final TextView tvArtist;
    private final TextView tvPos;
    private final TextView tvDur;
    private final TextView tvMode;
    private final TextView btnPlay;
    private final TextView tvPath;
    private final TextView tvInfo;
    private TextView tvEqHint;
    private TextView tvProc;
    private TextView btnCancel;
    private boolean procBusy = false;
    private final LinearLayout eqBox;
    private final Ui.Bar bigBar;
    private final Ui.Disc bigDisc;
    private TextView[] eqChips;
    private boolean open = false;
    private boolean draggingBar = false;
    private TextView btnSleep;

    public NowPanel(Activity activity) {
        this.a = activity;

        root = new FrameLayout(activity);
        root.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));
        root.setBackgroundColor(0xB3000000);
        root.setVisibility(View.GONE);

        sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(Ui.grad(activity, 0xFF24405C, 0xFF0E141B, 0));
        sheet.setPadding(Ui.dp(activity, 20), Ui.dp(activity, 10),
                Ui.dp(activity, 20), Ui.dp(activity, 12));

        // ------------------------------------------------ 顶部条
        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView collapse = Ui.text(activity, "⌄", 22f, Ui.TEXT);
        collapse.setGravity(Gravity.CENTER);
        collapse.setPadding(Ui.dp(activity, 6), 0, Ui.dp(activity, 10), Ui.dp(activity, 6));
        Ui.bouncy(collapse, v -> dismiss());
        top.addView(collapse);

        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = Ui.text(activity, "正在播放", 13.5f, Ui.TEXT);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setGravity(Gravity.CENTER);
        TextView t2 = Ui.text(activity, "音乐盒", 9.5f, 0xFF7C8B99);
        t2.setGravity(Gravity.CENTER);
        t2.setLetterSpacing(0.16f);
        titles.addView(t1);
        titles.addView(t2);
        top.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));

        tvMode = Ui.text(activity, "列表循环", 11f, Ui.ACCENT);
        tvMode.setGravity(Gravity.CENTER);
        tvMode.setPadding(Ui.dp(activity, 10), Ui.dp(activity, 5),
                Ui.dp(activity, 10), Ui.dp(activity, 5));
        tvMode.setBackground(Ui.roundStroke(0x332A475E, Ui.CARD_HI, activity, 12, 1));
        Ui.bouncy(tvMode, v -> cycleMode());
        top.addView(tvMode);

        sheet.addView(top, new LinearLayout.LayoutParams(-1, -2));

        // ------------------------------------------------ 大唱片
        FrameLayout discWrap = new FrameLayout(activity);
        bigDisc = new Ui.Disc(activity);
        int ds = Ui.dp(activity, 232);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ds, ds, Gravity.CENTER);
        discWrap.addView(bigDisc, dlp);
        LinearLayout.LayoutParams dwlp = new LinearLayout.LayoutParams(-1, -2);
        dwlp.setMargins(0, Ui.dp(activity, 22), 0, Ui.dp(activity, 18));
        sheet.addView(discWrap, dwlp);
        Ui.popIn(discWrap, 40);

        // ------------------------------------------------ 歌名 / 歌手
        tvName = Ui.title(activity, "还没在放歌", 20f);
        tvName.setGravity(Gravity.CENTER);
        tvName.setSingleLine(true);
        tvName.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        tvName.setSelected(true);
        tvName.setMarqueeRepeatLimit(-1);
        sheet.addView(tvName);

        tvArtist = Ui.text(activity, "", 12f, 0xFF8F98A0);
        tvArtist.setGravity(Gravity.CENTER);
        tvArtist.setPadding(0, Ui.dp(activity, 6), 0, 0);
        sheet.addView(tvArtist);

        // ------------------------------------------------ 进度条
        tvPos = Ui.text(activity, "00:00", 10.5f, 0xFF7C8B99);
        tvDur = Ui.text(activity, "00:00", 10.5f, 0xFF7C8B99);

        bigBar = new Ui.Bar(activity);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, Ui.dp(activity, 18));
        blp.setMargins(0, Ui.dp(activity, 16), 0, 0);
        sheet.addView(bigBar, blp);
        bigBar.setOnTouchListener((v, e) -> {
            PlayerService s = svc();
            if (s == null) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_MOVE:
                    draggingBar = true;
                    bigBar.setPct(e.getX() / Math.max(1, bigBar.getWidth()));
                    tvPos.setText(Ui.fmtTime((int) (s.durationMs()
                            * (e.getX() / Math.max(1, bigBar.getWidth())))));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    draggingBar = false;
                    s.seekTo((int) (s.durationMs() * (e.getX() / Math.max(1, bigBar.getWidth()))));
                    return true;
            }
            return false;
        });

        LinearLayout times = new LinearLayout(activity);
        times.setOrientation(LinearLayout.HORIZONTAL);
        times.addView(tvPos, new LinearLayout.LayoutParams(0, -2, 1f));
        times.addView(tvDur);
        sheet.addView(times, new LinearLayout.LayoutParams(-1, -2));

        // ------------------------------------------------ 控制键
        LinearLayout ctl = new LinearLayout(activity);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.setMargins(0, Ui.dp(activity, 6), 0, Ui.dp(activity, 4));
        sheet.addView(ctl, clp);

        TextView prev = Ui.text(activity, "⏮", 20f, Ui.TEXT);
        prev.setGravity(Gravity.CENTER);
        Ui.bouncy(prev, v -> {
            PlayerService s = svc();
            if (s != null) s.prev();
        });
        ctl.addView(prev, new LinearLayout.LayoutParams(0, Ui.dp(activity, 54), 1f));

        btnPlay = Ui.text(activity, "▶", 22f, 0xFF0E141B);
        btnPlay.setGravity(Gravity.CENTER);
        btnPlay.setTypeface(Typeface.DEFAULT_BOLD);
        btnPlay.setBackground(oval(Ui.ACCENT));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 66), Ui.dp(activity, 66));
        Ui.bouncy(btnPlay, v -> {
            PlayerService s = svc();
            if (s != null) s.toggle();
        });
        ctl.addView(btnPlay, plp);

        TextView next = Ui.text(activity, "⏭", 20f, Ui.TEXT);
        next.setGravity(Gravity.CENTER);
        Ui.bouncy(next, v -> {
            PlayerService s = svc();
            if (s != null) s.next();
        });
        ctl.addView(next, new LinearLayout.LayoutParams(0, Ui.dp(activity, 54), 1f));

        // ------------------------------------------------ 定时停止
        btnSleep = Ui.text(activity, "⏱ 定时停止", 12.5f, Ui.DIM);
        btnSleep.setGravity(Gravity.CENTER);
        btnSleep.setPadding(0, Ui.dp(activity, 9), 0, Ui.dp(activity, 9));
        btnSleep.setBackground(Ui.round(0x401B2838, activity, 12));
        LinearLayout.LayoutParams sleepLp = new LinearLayout.LayoutParams(-1, -2);
        sleepLp.setMargins(0, Ui.dp(activity, 3), 0, Ui.dp(activity, 1));
        Ui.bouncy(btnSleep, v -> askSleep());
        sheet.addView(btnSleep, sleepLp);

        // ------------------------------------------------ 详情滚动区
        ScrollView sv = new ScrollView(activity);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, Ui.dp(activity, 10), 0, Ui.dp(activity, 10));
        sv.addView(body, new ViewGroup.LayoutParams(-1, -2));

        LinearLayout infoCard = new LinearLayout(activity);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setBackground(Ui.round(0x401B2838, activity, 16));
        infoCard.setPadding(Ui.dp(activity, 15), Ui.dp(activity, 12),
                Ui.dp(activity, 15), Ui.dp(activity, 12));
        infoCard.addView(label("文件位置"));
        tvPath = Ui.text(activity, "—", 11.5f, Ui.TEXT);
        tvPath.setLineSpacing(Ui.dp(activity, 2), 1f);
        tvPath.setPadding(0, Ui.dp(activity, 3), 0, Ui.dp(activity, 10));
        infoCard.addView(tvPath);
        infoCard.addView(label("详情"));
        tvInfo = Ui.text(activity, "—", 11.5f, Ui.TEXT);
        tvInfo.setLineSpacing(Ui.dp(activity, 2), 1f);
        tvInfo.setPadding(0, Ui.dp(activity, 3), 0, 0);
        infoCard.addView(tvInfo);
        body.addView(infoCard);

        LinearLayout eqCard = new LinearLayout(activity);
        eqCard.setOrientation(LinearLayout.VERTICAL);
        eqCard.setBackground(Ui.round(0x401B2838, activity, 16));
        eqCard.setPadding(Ui.dp(activity, 15), Ui.dp(activity, 12),
                Ui.dp(activity, 15), Ui.dp(activity, 12));
        eqCard.addView(label("音效"));
        tvEqHint = Ui.text(activity, "", 10.5f, Ui.DIM);
        tvEqHint.setPadding(0, Ui.dp(activity, 3), 0, Ui.dp(activity, 7));
        tvEqHint.setLineSpacing(Ui.dp(activity, 2), 1f);
        eqCard.addView(tvEqHint);

        HorizontalScrollView hsv = new HorizontalScrollView(activity);
        hsv.setHorizontalScrollBarEnabled(false);
        eqBox = new LinearLayout(activity);
        eqBox.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(eqBox, new ViewGroup.LayoutParams(-2, -2));
        eqCard.addView(hsv, new LinearLayout.LayoutParams(-1, -2));
        buildEqChips();
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
        elp.setMargins(0, Ui.dp(activity, 10), 0, 0);
        body.addView(eqCard, elp);

        // ------------------------------------------------ 对当前歌曲跑模型
        LinearLayout procCard = new LinearLayout(activity);
        procCard.setOrientation(LinearLayout.VERTICAL);
        procCard.setBackground(Ui.round(0x401B2838, activity, 16));
        procCard.setPadding(Ui.dp(activity, 15), Ui.dp(activity, 12),
                Ui.dp(activity, 15), Ui.dp(activity, 12));
        procCard.addView(label("对这首歌做处理"));
        TextView procHint = Ui.text(activity,
                "和人声分离用的是同一套模型，在后台生成一份新文件；原文件不动，做完自动进曲库。",
                10.5f, Ui.DIM);
        procHint.setLineSpacing(Ui.dp(activity, 2), 1f);
        procHint.setPadding(0, Ui.dp(activity, 3), 0, Ui.dp(activity, 8));
        procCard.addView(procHint);

        LinearLayout procRow = new LinearLayout(activity);
        procRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] pNames = {"去噪", "只留人声", "只留背景"};
        final int[] pFx = {3, 1, 2};
        for (int i = 0; i < pNames.length; i++) {
            final String nm = pNames[i];
            final int fx = pFx[i];
            TextView chip = Ui.text(activity, nm, 12f, 0xFF0E141B);
            chip.setGravity(Gravity.CENTER);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 9),
                    Ui.dp(activity, 12), Ui.dp(activity, 9));
            chip.setBackground(Ui.grad(activity, Ui.ACCENT, Ui.ACCENT2, 13));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = Ui.dp(activity, 8);
            procRow.addView(chip, lp);
            Ui.bouncy(chip, v -> doProcess(nm, fx));
        }
        procCard.addView(procRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout procStatus = new LinearLayout(activity);
        procStatus.setOrientation(LinearLayout.HORIZONTAL);
        procStatus.setGravity(Gravity.CENTER_VERTICAL);

        tvProc = Ui.text(activity, "", 10.5f, Ui.ACCENT);
        tvProc.setPadding(0, Ui.dp(activity, 8), 0, 0);
        tvProc.setLineSpacing(Ui.dp(activity, 2), 1f);
        procStatus.addView(tvProc, new LinearLayout.LayoutParams(0, -2, 1f));

        // 降噪 / 人声分离要跑模型，长歌好几分钟，随时得能喊停
        btnCancel = Ui.text(activity, "取消", 11.5f, 0xFFFF9A9A);
        btnCancel.setGravity(Gravity.CENTER);
        btnCancel.setTypeface(Typeface.DEFAULT_BOLD);
        btnCancel.setPadding(Ui.dp(activity, 13), Ui.dp(activity, 6),
                Ui.dp(activity, 13), Ui.dp(activity, 6));
        btnCancel.setBackground(Ui.roundStroke(0x33FF6B6B, 0x77FF6B6B, activity, 12, 1));
        btnCancel.setVisibility(View.GONE);
        Ui.bouncy(btnCancel, v -> {
            Converter.requestCancel();
            btnCancel.setEnabled(false);
            btnCancel.setAlpha(0.5f);
            tvProc.setText("正在取消…（当前这一小块跑完就停）");
        });
        procStatus.addView(btnCancel);
        procCard.addView(procStatus);

        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(-1, -2);
        plp2.setMargins(0, Ui.dp(activity, 10), 0, 0);
        body.addView(procCard, plp2);

        sheet.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-1, -1);
        root.addView(sheet, slp);
        sheet.setTranslationY(4000f);

        // 整页下滑关闭（只有从上往下拉过 90dp 且判定为下拉手势才关）
        sheet.setOnTouchListener(new View.OnTouchListener() {
            float downY = 0;
            boolean tracking = false;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = e.getRawY();
                        tracking = false;
                        // 必须吃掉 DOWN，否则后面的 MOVE 根本不会派发过来
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float d = e.getRawY() - downY;
                        if (d > Ui.dp(a, 40)) tracking = true;
                        if (tracking) sheet.setTranslationY(d);
                        return tracking;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (tracking) {
                            if (e.getRawY() - downY > Ui.dp(a, 110)) dismiss();
                            else sheet.animate().translationY(0).setDuration(180).start();
                            tracking = false;
                            return true;
                        }
                        return false;
                }
                return false;
            }
        });
    }

    private PlayerService svc() {
        return ((MainActivity) a).service();
    }

    private android.graphics.drawable.GradientDrawable oval(int color) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    private TextView label(String s) {
        TextView t = Ui.text(a, s, 10.5f, 0xFF7C8B99);
        t.setLetterSpacing(0.08f);
        return t;
    }

    private void buildEqChips() {
        eqBox.removeAllViews();
        eqChips = new TextView[PlayerService.EQ_NAMES.length];
        for (int i = 0; i < PlayerService.EQ_NAMES.length; i++) {
            final int idx = i;
            TextView chip = Ui.text(a, PlayerService.EQ_NAMES[i], 11.5f, Ui.TEXT);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(a, 14), Ui.dp(a, 7), Ui.dp(a, 14), Ui.dp(a, 7));
            chip.setBackground(Ui.roundStroke(Ui.CARD_HI, Ui.CARD_HI, a, 12, 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = Ui.dp(a, 7);
            eqBox.addView(chip, lp);
            eqChips[i] = chip;
            Ui.bouncy(chip, v -> {
                PlayerService s = svc();
                if (s == null) {
                    Ui.toastShort(a, "还没开始播放，先放一首");
                    return;
                }
                s.setEqPreset(idx);
                paintEq();
            });
        }
        paintEq();
    }

    private void paintEq() {
        PlayerService s = svc();
        int cur = (s == null) ? 0 : s.eqPreset();
        for (int i = 0; i < eqChips.length; i++) {
            TextView t = eqChips[i];
            if (i == cur) {
                t.setBackground(Ui.grad(a, Ui.ACCENT, Ui.ACCENT2, 12));
                t.setTextColor(0xFF0E141B);
                t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            } else {
                t.setBackground(Ui.roundStroke(Ui.CARD_HI, Ui.CARD_HI, a, 12, 1));
                t.setTextColor(Ui.TEXT);
                t.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
            }
        }
        if (s == null) {
            tvEqHint.setText("开始播放后可选；部分机型系统不给开放均衡器");
            return;
        }
        int[] f = s.eqBandFreqs();
        if (f.length == 0) {
            tvEqHint.setText("这台机器不支持系统均衡器，换了也不会生效");
        } else {
            StringBuilder sb = new StringBuilder("系统均衡器 " + f.length + " 段：");
            for (int i = 0; i < f.length; i++) {
                if (i > 0) sb.append(" / ");
                sb.append(f[i] >= 1000 ? (f[i] / 1000) + "k" : String.valueOf(f[i]));
            }
            sb.append(" Hz");
            tvEqHint.setText(sb.toString());
        }
    }

    /** 在当前歌曲上跑一次模型，结果存成新文件（原文件不动） */
    private void doProcess(final String label, final int fx) {
        if (procBusy) {
            Ui.toastShort(a, "上一首还在处理，等它做完");
            return;
        }
        PlayerService s = svc();
        final Track t = (s == null) ? null : s.currentTrack();
        if (t == null || t.path == null || t.path.isEmpty()) {
            Ui.toastShort(a, "先在下面放一首歌");
            return;
        }
        final String path = t.path;
        final String baseName = (t.title == null || t.title.trim().isEmpty())
                ? "音频" : t.title.trim();
        procBusy = true;
        btnCancel.setEnabled(true);
        btnCancel.setAlpha(1f);
        btnCancel.setVisibility(View.VISIBLE);
        tvProc.setText("正在" + label + "…（长歌要几分钟，可以随时点取消）");

        new Thread(() -> {
            String done = null;
            String err = null;
            boolean cancelled = false;
            try {
                Converter.Options o = new Converter.Options();
                o.fxMode = fx;
                // 之前这里写死 MP3，导致「不管我在设置里选了什么都出 mp3」
                o.outFormat = ConvSetup.outFormat(a);
                o.outName = baseName + "（" + label + "）";
                o.deleteSource = false;          // 处理绝不动原文件
                Converter.Result r = Converter.convert(a.getApplicationContext(),
                        uriOf(path),
                        (pct, msg) -> a.runOnUiThread(() -> tvProc.setText(msg + " " + pct + "%")),
                        o);
                done = r.display;
            } catch (Converter.Cancelled c) {
                err = null;
                cancelled = true;
            } catch (Exception e) {
                err = NetSource.explain(e);
            }
            final String fDone = done;
            final String fErr = err;
            final boolean fCancelled = cancelled;
            a.runOnUiThread(() -> {
                procBusy = false;
                btnCancel.setVisibility(View.GONE);
                btnCancel.setEnabled(true);
                btnCancel.setAlpha(1f);
                if (fCancelled) {
                    tvProc.setText("已取消，没有生成任何文件");
                    Ui.toastShort(a, "已取消");
                } else if (fDone != null) {
                    tvProc.setText("做好了：" + fDone);
                    Ui.toastShort(a, "处理完成，已存成新文件");
                    if (a instanceof MainActivity) ((MainActivity) a).rescanLibrary();
                } else {
                    tvProc.setText("失败：" + fErr);
                }
            });
        }).start();
    }

    private static android.net.Uri uriOf(String path) {
        if (path.startsWith("content://") || path.startsWith("http://")
                || path.startsWith("https://")) {
            return android.net.Uri.parse(path);
        }
        return android.net.Uri.fromFile(new java.io.File(path));
    }

    /** 顺序 → 单曲 → 随机 → 顺序… */
    private void cycleMode() {
        PlayerService s = svc();
        if (s == null) {
            Ui.toastShort(a, "先放一首再切模式");
            return;
        }
        int m = (s.playMode() + 1) % 3;
        s.setPlayMode(m);
        paintMode();
        Ui.springBack(tvMode);
    }

    private void paintMode() {
        PlayerService s = svc();
        int m = (s == null) ? 0 : s.playMode();
        tvMode.setText(PlayerService.MODE_NAMES[m]);
        tvMode.setTextColor(m == 0 ? Ui.ACCENT : (m == 1 ? 0xFFFFC65C : 0xFF9BE38A));
    }

    public View view() {
        return root;
    }

    public boolean isOpen() {
        return open;
    }

    public void show() {
        if (open) {
            refresh();
            return;
        }
        open = true;
        refresh();
        root.setVisibility(View.VISIBLE);
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(160).start();
        sheet.setTranslationY(Ui.dp(a, 480));
        sheet.animate().translationY(0).setDuration(420)
                .setInterpolator(new OvershootInterpolator(1.05f)).start();
        Ui.popIn(tvName, 90);
    }

    public void dismiss() {
        if (!open) return;
        open = false;
        sheet.animate().translationY(sheet.getHeight() + Ui.dp(a, 40))
                .setDuration(240).setInterpolator(new DecelerateInterpolator()).start();
        root.animate().alpha(0f).setDuration(240).withEndAction(() -> {
            if (!open) root.setVisibility(View.GONE);
        }).start();
    }

    public void refresh() {
        PlayerService s = svc();
        paintMode();
        syncSleepLabel();
        if (s == null) {
            tvName.setText("还没在放歌");
            tvArtist.setText("从曲库挑一首");
            tvPath.setText("—");
            tvInfo.setText("—");
            btnPlay.setText("▶");
            bigDisc.setSpinning(false);
            paintEq();
            return;
        }
        Track t = s.currentTrack();
        if (t == null) {
            tvName.setText("还没在放歌");
            tvArtist.setText("从曲库挑一首");
            tvPath.setText("—");
            tvInfo.setText("—");
            btnPlay.setText("▶");
            bigDisc.setSpinning(false);
            paintEq();
            return;
        }
        tvName.setText(t.title);
        tvArtist.setText(t.artist == null || t.artist.isEmpty() ? "未知歌手" : t.artist);
        tvPath.setText(t.path == null ? "—" : t.path);

        int pos = s.positionMs();
        int dur = s.durationMs();
        if (!draggingBar) {
            tvPos.setText(Ui.fmtTime(pos));
            bigBar.setPct(dur > 0 ? (float) pos / dur : 0f);
        }
        tvDur.setText(Ui.fmtTime(dur > 0 ? dur : t.dur));

        StringBuilder sb = new StringBuilder();
        sb.append("时长 ").append(Ui.fmtTime(t.dur > 0 ? t.dur : dur));
        String p = t.path;
        if (p != null && p.startsWith("/")) {
            java.io.File f = new java.io.File(p);
            if (f.exists()) {
                long kb = f.length() / 1024;
                sb.append("　·　").append(kb >= 1024
                        ? String.format("%.1f MB", kb / 1024f) : kb + " KB");
                sb.append("　·　").append(extOf(p).toUpperCase());
            }
        }
        sb.append("　·　").append(s.isPlaying() ? "正在播放" : "已暂停");
        tvInfo.setText(sb.toString());

        btnPlay.setText(s.isPlaying() ? "❚❚" : "▶");
        bigDisc.setSpinning(s.isPlaying());
        paintEq();
    }

    // ------------------------------------------------ 定时停止

    /** 弹时长选择。已经设过的话这里也能改或取消。 */
    private void askSleep() {
        final PlayerService s = svc();
        if (s == null) {
            Toast.makeText(a, "播放服务还没起来", Toast.LENGTH_SHORT).show();
            return;
        }
        final int[] mins = {15, 30, 45, 60, 90, 120};
        final String[] items = new String[mins.length + 2];
        for (int i = 0; i < mins.length; i++) items[i] = mins[i] + " 分钟";
        items[mins.length] = "自定义分钟数…";
        items[mins.length + 1] = "取消定时";
        new AlertDialog.Builder(a)
                .setTitle("定时停止播放")
                .setItems(items, (d, which) -> {
                    if (which < mins.length) {
                        s.setSleepTimer(mins[which]);
                        syncSleepLabel();
                    } else if (which == mins.length) {
                        askCustomSleep(s);
                    } else {
                        s.cancelSleepTimer();
                        syncSleepLabel();
                        Toast.makeText(a, "已取消定时停止", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void askCustomSleep(final PlayerService s) {
        final EditText et = new EditText(a);
        et.setHint("分钟数，比如 25");
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setTextColor(Ui.TEXT);
        et.setHintTextColor(Ui.DIM);
        int pad = Ui.dp(a, 14);
        et.setPadding(pad, pad, pad, pad);
        FrameLayout wrap = new FrameLayout(a);
        wrap.setPadding(Ui.dp(a, 18), Ui.dp(a, 6), Ui.dp(a, 18), 0);
        wrap.addView(et, new FrameLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(a)
                .setTitle("多少分钟后停止")
                .setView(wrap)
                .setPositiveButton("开始计时", (d, w) -> {
                    int m;
                    try {
                        m = Integer.parseInt(et.getText().toString().trim());
                    } catch (Exception e) {
                        m = 0;
                    }
                    if (m <= 0 || m > 1440) {
                        Toast.makeText(a, "请输入 1~1440 之间的分钟数", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    s.setSleepTimer(m);
                    syncSleepLabel();
                    Toast.makeText(a, "已设定 " + m + " 分钟后停止", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 按钮文字跟着剩余时间走 */
    private void syncSleepLabel() {
        if (btnSleep == null) return;
        PlayerService s = svc();
        long r = s == null ? 0 : s.sleepRemainMs();
        if (r <= 0) {
            btnSleep.setText("⏱ 定时停止");
            btnSleep.setTextColor(Ui.DIM);
        } else {
            long mins = (r + 59999) / 60000;
            btnSleep.setText("⏱ 将在 " + mins + " 分钟后停止 · 点此修改");
            btnSleep.setTextColor(Ui.ACCENT);
        }
    }

    private static String extOf(String p) {
        int dot = p.lastIndexOf('.');
        return dot > 0 ? p.substring(dot + 1) : "?";
    }
}
