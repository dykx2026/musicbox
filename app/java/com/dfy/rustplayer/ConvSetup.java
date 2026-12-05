package com.dfy.rustplayer;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 视频转 MP3 的设置卡片：处理模式、保存目录、封面、是否删源文件。
 * 选项存在 SharedPreferences 里，跨次打开保留。
 */
public final class ConvSetup {

    public static final int REQ_TREE = 0x9001;
    public static final int REQ_COVER = 0x9002;
    private static final String CARD_TAG = "dfy_conv_setup";

    public static final String[] MODE_NAME = {"原样", "去噪", "只留人声", "只留背景"};

    /**
     * 2026-12-05：手机端暂时停用三档处理，只保留「原样」。
     *
     * 原因（写给用户看的，也写进说明页）：能真正把人声和伴奏分开的只有 AI 模型
     * （UVR 的 MDX-Net）。这套模型原本是给电脑写的，塞进手机要么量化成 INT8
     * （实测误差 200%+，分离出来全是糊的），要么原权重硬跑（单个模型常驻内存
     * 150MB 以上，一首歌几分钟，中低端机直接被系统回收）。
     * 所以这三档不是"暂时有个 bug"，是硬件和模型的客观差距，先在电脑版提供，
     * 手机端等有合适的轻量模型再放回来。
     */
    public static final boolean[] MODE_ENABLED = {true, false, false, false};

    public static final String MODE_OFF_REASON =
            "去噪 / 人声分离用到了 AI 模型（UVR MDX-Net），这套模型是给电脑写的："
                    + "手机端要么量化后分离质量崩掉，要么原权重跑不动（单模型常驻 150MB+、"
                    + "一首歌几分钟）。所以手机版暂时只保留「原样」，"
                    + "这三个功能请到电脑版使用——电脑版已经换上同一批 UVR 官方模型。";

    public static final String[] MODE_DESC = {
            "不处理，直接把音轨转成目标格式。",
            "暂时停用：需要 AI 模型，手机性能不足。电脑版可用。",
            "暂时停用：需要 AI 模型，手机性能不足。电脑版可用。",
            "暂时停用：需要 AI 模型，手机性能不足。电脑版可用。"
    };

    /**
     * UI 档位序号 -> Rust FX 常量。两者顺序不同，必须显式映射！
     * Rust 侧：0=原样 1=只留人声 2=只留背景 3=去噪
     * UI 侧：0=原样 1=去噪 2=只留人声 3=只留背景
     * 2026-12-04 之前的版本直接把 UI 序号当常量传，导致三档全部错位：
     * 选「去噪」实际跑的是人声分离，选「只留背景」实际跑的是降噪。
     */
    public static final int[] MODE_FX = {0, 3, 1, 2};

    private ConvSetup() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("mp3conv", Context.MODE_PRIVATE);
    }

    public static int mode(Context c) {
        int m = sp(c).getInt("mode", 0);
        if (m < 0 || m >= MODE_ENABLED.length || !MODE_ENABLED[m]) return 0;
        return m;
    }

    public static void setMode(Context c, int m) {
        sp(c).edit().putInt("mode", m).apply();
    }

    public static String outFormat(Context c) {
        String f = sp(c).getString("fmt", Converter.FMT_MP3);
        for (String x : Converter.FORMATS) {
            if (x.equals(f)) return f;
        }
        return Converter.FMT_MP3;
    }

    public static void setOutFormat(Context c, String f) {
        sp(c).edit().putString("fmt", f).apply();
    }

    public static boolean deleteSource(Context c) {
        return sp(c).getBoolean("del", false);
    }

    public static void setDeleteSource(Context c, boolean v) {
        sp(c).edit().putBoolean("del", v).apply();
    }

    public static String outDirName(Context c) {
        String s = sp(c).getString("dirName", null);
        return (s == null || s.isEmpty()) ? "默认（Music/音乐盒）" : s;
    }

    public static void setOutDir(Context c, Uri uri, String name) {
        if (uri == null) {
            sp(c).edit().remove("dir").remove("dirName").apply();
        } else {
            sp(c).edit().putString("dir", uri.toString()).putString("dirName", name).apply();
        }
    }

    public static Uri outDir(Context c) {
        String s = sp(c).getString("dir", null);
        if (s == null) return null;
        try {
            return Uri.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    public static String coverName(Context c) {
        String s = sp(c).getString("coverName", null);
        return (s == null || s.isEmpty()) ? "未设置" : s;
    }

    public static void setCover(Context c, Uri uri, String name) {
        if (uri == null) {
            sp(c).edit().remove("cover").remove("coverName").apply();
        } else {
            sp(c).edit().putString("cover", uri.toString()).putString("coverName", name).apply();
        }
    }

    public static Uri coverUri(Context c) {
        String s = sp(c).getString("cover", null);
        if (s == null) return null;
        try {
            return Uri.parse(s);
        } catch (Exception e) {
            return null;
        }
    }

    /** 把当前设置打包成 Converter.Options */
    public static Converter.Options toOptions(Context c, String outName) {
        Converter.Options o = new Converter.Options();
        int mi = mode(c);
        if (mi < 0 || mi >= MODE_ENABLED.length || !MODE_ENABLED[mi]) mi = 0;
        o.fxMode = MODE_FX[mi];
        o.deleteSource = deleteSource(c);
        o.outName = outName;
        o.outDir = outDir(c);
        o.cover = Converter.readCover(c, coverUri(c));
        o.outFormat = outFormat(c);
        return o;
    }

    // ---------------------------------------------------------------- 界面

    public static View buildCard(android.app.Activity a) {
        FrameLayout host = new FrameLayout(a);
        host.setTag(CARD_TAG);
        fillCard(a, host);
        return host;
    }

    /** 设置变了以后原地重画这张卡，不重建 Activity */
    public static void refresh(android.app.Activity a) {
        View root = a.findViewById(android.R.id.content);
        if (root == null) return;
        View v = root.findViewWithTag(CARD_TAG);
        if (v instanceof FrameLayout) fillCard(a, (FrameLayout) v);
    }

    private static void fillCard(android.app.Activity a, FrameLayout host) {
        host.removeAllViews();

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.round(Ui.CARD, a, 14));
        int pad = Ui.dp(a, 14);
        box.setPadding(pad, pad, pad, pad);

        box.addView(Ui.title(a, "转换设置", 13.5f));

        TextView mLabel = Ui.text(a, "处理方式", 11.5f, Ui.DIM);
        mLabel.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 6));
        box.addView(mLabel);

        LinearLayout chips = new LinearLayout(a);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] refs = new TextView[MODE_NAME.length];
        final TextView mDesc = Ui.text(a, MODE_DESC[mode(a)], 10.5f, Ui.DIM);
        mDesc.setPadding(0, Ui.dp(a, 8), 0, 0);

        for (int i = 0; i < MODE_NAME.length; i++) {
            final int idx = i;
            final boolean on = MODE_ENABLED[i];
            TextView chip = Ui.text(a, MODE_NAME[i], 11.5f, on ? Ui.TEXT : 0xFF5A5F66);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(a, 4), Ui.dp(a, 6), Ui.dp(a, 4), Ui.dp(a, 6));
            refs[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = Ui.dp(a, 5);
            chips.addView(chip, lp);

            final TextView desc = mDesc;
            if (!on) {
                // 停用：点下去只解释原因，不改设置
                Ui.bouncy(chip, v -> {
                    Toast.makeText(a, MODE_OFF_REASON, Toast.LENGTH_LONG).show();
                    desc.setText(MODE_OFF_REASON);
                    Ui.switchIn(desc);
                });
                continue;
            }
            Ui.bouncy(chip, v -> {
                setMode(a, idx);
                paintChips(a, refs, idx);
                desc.setText(MODE_DESC[idx]);
                Ui.switchIn(desc);
            });
        }
        paintChips(a, refs, mode(a));
        box.addView(chips, new LinearLayout.LayoutParams(-1, -2));
        box.addView(mDesc);

        // 停用说明单独一行，颜色比普通描述亮一点，用户能一眼看到
        TextView offNote = Ui.text(a, "⚠ " + MODE_OFF_REASON, 10.5f, 0xFFE0A030);
        offNote.setPadding(0, Ui.dp(a, 8), 0, 0);
        offNote.setLineSpacing(0f, 1.15f);
        box.addView(offNote);

        TextView fLabel = Ui.text(a, "输出格式", 11.5f, Ui.DIM);
        fLabel.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 6));
        box.addView(fLabel);

        LinearLayout fmts = new LinearLayout(a);
        fmts.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] frefs = new TextView[Converter.FORMATS.length];
        final TextView fDesc = Ui.text(a, Converter.FORMAT_DESC[fmtIndex(outFormat(a))], 10.5f, Ui.DIM);
        fDesc.setPadding(0, Ui.dp(a, 8), 0, 0);
        for (int i = 0; i < Converter.FORMATS.length; i++) {
            final int idx = i;
            TextView chip = Ui.text(a, Converter.FORMAT_LABEL[i], 11.5f, Ui.TEXT);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(a, 4), Ui.dp(a, 6), Ui.dp(a, 4), Ui.dp(a, 6));
            frefs[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) lp.leftMargin = Ui.dp(a, 5);
            fmts.addView(chip, lp);
            final TextView desc = fDesc;
            Ui.bouncy(chip, v -> {
                setOutFormat(a, Converter.FORMATS[idx]);
                paintChips(a, frefs, idx);
                desc.setText(Converter.FORMAT_DESC[idx]);
                Ui.switchIn(desc);
            });
        }
        paintChips(a, frefs, fmtIndex(outFormat(a)));
        box.addView(fmts, new LinearLayout.LayoutParams(-1, -2));
        box.addView(fDesc);

        box.addView(row(a, "保存到", outDirName(a), "选择", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try {
                a.startActivityForResult(i, REQ_TREE);
            } catch (Exception e) {
                Ui.toastShort(a, "系统没有可用的目录选择器");
            }
        }));

        final boolean hasCover = coverUri(a) != null;
        box.addView(row(a, "封面", coverName(a), hasCover ? "清除" : "选择", v -> {
            if (hasCover) {
                setCover(a, null, null);
                Ui.toastShort(a, "封面已清除");
                refresh(a);
            } else {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                try {
                    a.startActivityForResult(i, REQ_COVER);
                } catch (Exception e) {
                    Ui.toastShort(a, "系统没有可用的图片选择器");
                }
            }
        }));

        final boolean del = deleteSource(a);
        box.addView(row(a, "转完删掉原视频", del ? "开" : "关", "切换", v -> {
            setDeleteSource(a, !del);
            refresh(a);
        }));

        TextView tip = Ui.text(a, "所有处理都在手机上本地完成，不联网、不上传。"
                + "降噪和分离比原速快，歌越长越慢。", 10.5f, Ui.DIM);
        tip.setPadding(0, Ui.dp(a, 10), 0, 0);
        box.addView(tip);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        host.addView(box, lp);
    }

    private static int fmtIndex(String f) {
        for (int i = 0; i < Converter.FORMATS.length; i++) {
            if (Converter.FORMATS[i].equals(f)) return i;
        }
        return 0;
    }

    private static void paintChips(Context c, TextView[] refs, int sel) {
        for (int i = 0; i < refs.length; i++) {
            TextView t = refs[i];
            if (i == sel) {
                t.setBackground(Ui.grad(c, Ui.ACCENT, Ui.ACCENT2, 10));
                t.setTextColor(0xFF0E141B);
                t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            } else {
                t.setBackground(Ui.roundStroke(Ui.CARD_HI, Ui.CARD_HI, c, 10, 1));
                t.setTextColor(Ui.TEXT);
                t.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
            }
        }
    }

    private static View row(Context c, String label, String value, String action,
                            View.OnClickListener onClick) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(c, 10), 0, 0);

        TextView l = Ui.text(c, label, 11.5f, Ui.DIM);
        r.addView(l);

        TextView v = Ui.text(c, value, 11.5f, Ui.TEXT);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, -2, 1f);
        vp.leftMargin = Ui.dp(c, 8);
        r.addView(v, vp);

        TextView b = Ui.text(c, action, 11.5f, Ui.ACCENT);
        b.setPadding(Ui.dp(c, 8), Ui.dp(c, 4), Ui.dp(c, 2), Ui.dp(c, 4));
        Ui.bouncy(b, onClick);
        r.addView(b);
        return r;
    }

    /** 处理选择结果，返回 true 表示已消费 */
    public static boolean handleResult(android.app.Activity a, int req, int res, Intent data) {
        if (res != android.app.Activity.RESULT_OK || data == null) return false;
        if (req == REQ_TREE) {
            Uri u = data.getData();
            if (u == null) return true;
            try {
                a.getContentResolver().takePersistableUriPermission(u,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignore) {
            }
            setOutDir(a, u, friendlyName(u));
            Ui.toastShort(a, "保存位置已改");
            refresh(a);
            return true;
        }
        if (req == REQ_COVER) {
            Uri u = data.getData();
            if (u == null) return true;
            byte[] b = Converter.readCover(a, u);
            if (b == null) {
                Ui.toastShort(a, "这张图不是 JPEG，换一张试试");
                return true;
            }
            setCover(a, u, "已选 (" + (b.length / 1024) + " KB)");
            Ui.toastShort(a, "封面已设置");
            refresh(a);
            return true;
        }
        return false;
    }

    private static String friendlyName(Uri tree) {
        try {
            String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
            int colon = id.indexOf(':');
            String tail = colon >= 0 ? id.substring(colon + 1) : id;
            if (tail.isEmpty()) return "已选择目录";
            return tail;
        } catch (Exception e) {
            return "已选择目录";
        }
    }
}
