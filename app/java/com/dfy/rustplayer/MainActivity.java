package com.dfy.rustplayer;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements PlayerService.Listener {

    private static final int REQ_PICK = 10;
    private static final int REQ_PERM = 11;

    // 数据
    private final List<Track> lib = new ArrayList<>();
    private final List<Track> shown = new ArrayList<>();
    private final List<Track> queue = new ArrayList<>();
    private final List<Sheet> sheets = new ArrayList<>();

    // 主结构
    private LinearLayout root;
    private FrameLayout content;
    private LinearLayout pageLib, pageSheets, pageQueue;
    private View pageOnline;              // 套了 ScrollView，内容变多也能滚
    private TextView tab0, tab1, tab2, tab3;
    private View ind0, ind1, ind2, ind3;
    private TextView tvHead, tvHeadSub;

    // 曲库
    private EditText etSearch;
    private ListView listLib;
    private TrackAdapter libAdapter;
    /** 曲库排序：0 默认 1 首字母 2 修改时间 3 文件大小 4 时长 5 歌手 */
    private int sortMode = 0;
    private TextView[] sortChips;
    private static final String[] SORT_NAMES = {"默认", "首字母", "修改时间", "文件大小", "时长", "歌手"};

    // 队列
    private ListView listQueue;
    private TrackAdapter queueAdapter;
    private TextView btnShuffle, btnRepeat;

    // 歌单
    private ListView listSheets;
    private SheetAdapter sheetAdapter;
    private LinearLayout sheetHeadBox;
    private TextView tvSheetTitle;
    private long openSheetId = -1;   // -1 = 显示歌单列表；否则显示该歌单曲目
    private List<Track> sheetTracks = new ArrayList<>();

    // 在线
    private EditText etUrl;
    private TextView tvNetInfo, tvNetStatus, netBtn;
    private Ui.Bar netBar;
    private boolean netBusy = false;

    // 播放条
    private Ui.Disc disc;
    private TextView tvNow, tvArtist, tvTime, btnPlay;
    private Ui.Bar playBar;
    private boolean dragging = false;

    private final Handler h = new Handler(Looper.getMainLooper());
    private PlayerService svc;
    private int repeat = 1;
    private boolean shuffleOn = false;
    private int curTab = 0;
    private NowPanel nowPanel;
    private int panelTick = 0;

    // ================================================================ 生命周期

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Core.init(getFilesDir().getAbsolutePath());
        NetSource.setXhsCookie(getSharedPreferences("net", MODE_PRIVATE)
                .getString("xhs_cookie", ""));
        buildUi();
        startForegroundService(new Intent(this, PlayerService.class));
        hookService(0);
        reloadQueue();
        reloadSheets();
        repeat = 1;
        sortMode = getSharedPreferences("ui", MODE_PRIVATE).getInt("sort_lib", 0);
        if (sortMode < 0 || sortMode >= SORT_NAMES.length) sortMode = 0;
        paintSortChips();
        if (hasPerm()) refreshLibrary();
        else requestPermissions(new String[]{permName()}, REQ_PERM);
        h.postDelayed(() -> {
            if (lib.isEmpty() && hasPerm()) refreshLibrary();
        }, 1200);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (svc == null) hookService(0);
        else svc.setListener(this);
    }

    @Override
    protected void onDestroy() {
        if (disc != null) disc.setSpinning(false);
        super.onDestroy();
    }

    // ================================================================ 返回键
    // 返回的第一目标是「回到最开始的画面」，不是退出 App：
    //   播放详情面板开着  -> 收起面板
    //   歌单详情里        -> 回歌单列表
    //   不在首页          -> 回首页（我的音乐）
    //   已经在首页        -> 2 秒内连按两次才退出
    private long lastBackMs = 0;

    @Override
    public void onBackPressed() {
        if (nowPanel != null && nowPanel.isOpen()) {
            nowPanel.dismiss();
            return;
        }
        if (curTab == 2 && openSheetId >= 0) {
            backToSheets();
            return;
        }
        if (curTab != 0) {
            showTab(0, true);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackMs < 2000 && lastBackMs > 0) {
            super.onBackPressed();
            return;
        }
        lastBackMs = now;
        toast("再按一次返回退出");
    }

    // ================================================================ 界面搭建

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        root.addView(buildTopBar());

        content = new FrameLayout(this);
        pageLib = buildLibPage();
        pageOnline = buildOnlinePage();
        pageSheets = buildSheetsPage();
        pageQueue = buildQueuePage();
        content.addView(pageLib);
        content.addView(pageOnline);
        content.addView(pageSheets);
        content.addView(pageQueue);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, 0, 1f);
        root.addView(content, clp);

        root.addView(buildPlayerBar());
        root.addView(buildTabBar());

        nowPanel = new NowPanel(this);
        FrameLayout shell = new FrameLayout(this);
        shell.setBackgroundColor(Ui.BG);
        shell.addView(root, new FrameLayout.LayoutParams(-1, -1));
        shell.addView(nowPanel.view());
        showTab(0, false);
        setContentView(shell);
    }

    /** 给 NowPanel 用：拿当前绑定的播放服务 */
    public PlayerService service() {
        return svc;
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 8));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        tvHead = Ui.title(this, "音乐盒", 21);
        tvHeadSub = Ui.text(this, "只用来听歌", 11.5f, Ui.DIM);
        left.addView(tvHead);
        left.addView(tvHeadSub);

        TextView scan = Ui.text(this, "扫描", 12.5f, Ui.ACCENT);
        scan.setGravity(Gravity.CENTER);
        scan.setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7));
        scan.setBackground(Ui.roundStroke(0xFF16222E, Ui.ACCENT2, this, 14, 1));
        Ui.bouncy(scan, v -> refreshLibrary());

        bar.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(scan);
        return bar;
    }

    // ---------------------------------------------------------------- 曲库页

    private LinearLayout buildLibPage() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);

        etSearch = new EditText(this);
        etSearch.setHint("搜歌名 / 歌手 / 专辑");
        etSearch.setSingleLine(true);
        etSearch.setTextSize(14f);
        etSearch.setHintTextColor(0xFF6C7A89);
        etSearch.setTextColor(Ui.TEXT);
        etSearch.setBackground(Ui.round(Ui.PANEL, this, 13));
        etSearch.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
        elp.setMargins(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), Ui.dp(this, 8));
        p.addView(etSearch, elp);
        etSearch.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter(s.toString());
            }

            public void afterTextChanged(Editable s) {
            }
        });

        // 排序行：影响的是「看到的顺序」，不动底层数据
        HorizontalScrollView sortHsv = new HorizontalScrollView(this);
        sortHsv.setHorizontalScrollBarEnabled(false);
        LinearLayout sortRow = new LinearLayout(this);
        sortRow.setOrientation(LinearLayout.HORIZONTAL);
        sortRow.setPadding(0, 0, 0, Ui.dp(this, 4));
        sortChips = new TextView[SORT_NAMES.length];
        for (int i = 0; i < SORT_NAMES.length; i++) {
            final int idx = i;
            TextView chip = Ui.text(this, SORT_NAMES[i], 11.5f, Ui.TEXT);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(Ui.dp(this, 13), Ui.dp(this, 6), Ui.dp(this, 13), Ui.dp(this, 6));
            LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) clp2.leftMargin = Ui.dp(this, 7);
            sortRow.addView(chip, clp2);
            sortChips[i] = chip;
            Ui.bouncy(chip, v -> setSortMode(idx));
        }
        sortHsv.addView(sortRow, new ViewGroup.LayoutParams(-2, -2));
        LinearLayout.LayoutParams shlp = new LinearLayout.LayoutParams(-1, -2);
        shlp.setMargins(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 6));
        p.addView(sortHsv, shlp);

        listLib = new ListView(this);
        listLib.setDivider(null);
        listLib.setDividerHeight(0);
        listLib.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), Ui.dp(this, 8));
        listLib.setClipToPadding(false);
        listLib.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        listLib.setVerticalScrollBarEnabled(false);
        libAdapter = new TrackAdapter(shown, true);
        listLib.setAdapter(libAdapter);
        listLib.setOnItemClickListener((a, v, pos, id) -> {
            if (pos >= 0 && pos < shown.size()) playTrack(shown.get(pos));
        });
        listLib.setOnItemLongClickListener((a, v, pos, id) -> {
            if (pos >= 0 && pos < shown.size()) trackMenu(shown.get(pos));
            return true;
        });
        p.addView(listLib, new LinearLayout.LayoutParams(-1, 0, 1f));
        return p;
    }

    // ---------------------------------------------------------------- 在线页

    private View buildOnlinePage() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), 0);

        // 说明卡
        LinearLayout tip = new LinearLayout(this);
        tip.setOrientation(LinearLayout.VERTICAL);
        tip.setBackground(Ui.grad(this, Ui.CARD, 0xFF152230, 14));
        tip.setPadding(Ui.dp(this, 16), Ui.dp(this, 13), Ui.dp(this, 16), Ui.dp(this, 13));
        tip.addView(Ui.title(this, "在线子库", 15));
        TextView d = Ui.text(this, "贴一条链接，自动把里面的音轨抓下来存到本机，并加入播放列表。\n\n"
                + "能认：\n"
                + "· B站：视频页 / 各种短链（b23.tv、bili2233.cn 等）/ 裸 BV 号 / av 号 / 多P\n"
                + "· 快手：分享短链 / short-video 链接\n"
                + "· 小红书：xhslink 短链 / explore 链接（仅视频笔记）\n"
                + "· 通用：mp3 / m4a / mp4 / m3u8 等直链\n\n"
                + "视频号：暂时不支持，别再折腾了。视频号没有对第三方 App 开放的接口，"
                + "只能靠微信扫「网页版二维码」登录；而这个二维码必须用『另一台设备』上的"
                + "微信去扫——同一台手机存图再进相册扫，微信会当成异常直接拦住（风控），"
                + "登不上去。\n"
                + "手上只有一台手机的话，视频号这条路就是不通的，换个平台吧"
                + "（B站 / 快手 / 小红书都能用）。\n"
                + "YouTube：需要先自己科学上网。先把 VPN / 代理打开、确认浏览器能上 YouTube，"
                + "再贴链接；解析快慢也主要取决于你的梯子带宽。", 11.5f, Ui.DIM);
        d.setLineSpacing(Ui.dp(this, 2), 1f);
        d.setPadding(0, Ui.dp(this, 5), 0, 0);
        tip.addView(d);

        final TextView wxLogin = Ui.text(this, WebGrab.hasCookie()
                ? "视频号已登录 ✓（点此重新登录）" : "视频号：需要第二台设备扫码登录（点此尝试）", 12.5f, Ui.ACCENT);
        wxLogin.setPadding(0, Ui.dp(this, 10), 0, 0);
        Ui.bouncy(wxLogin, v -> WxLogin.show(this, ok -> {
            wxLogin.setText(ok ? "视频号已登录 ✓（点此重新登录）"
                    : "视频号没登录上（必须另一台设备用微信扫）");
            toast(ok ? "登录好了，直接贴视频号链接" : "没拿到登录态：这个二维码只能用另一台设备的微信扫");
        }));
        tip.addView(wxLogin);
        p.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        etUrl = new EditText(this);
        etUrl.setHint("粘贴链接…");
        etUrl.setTextSize(13.5f);
        etUrl.setHintTextColor(0xFF6C7A89);
        etUrl.setTextColor(Ui.TEXT);
        etUrl.setBackground(Ui.round(Ui.PANEL, this, 13));
        etUrl.setPadding(Ui.dp(this, 16), Ui.dp(this, 11), Ui.dp(this, 16), Ui.dp(this, 11));
        etUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
        ulp.setMargins(0, Ui.dp(this, 10), 0, Ui.dp(this, 8));
        p.addView(etUrl, ulp);

        // 小红书 Cookie（可选，折叠着，不占地方）
        LinearLayout ckBox = new LinearLayout(this);
        ckBox.setOrientation(LinearLayout.VERTICAL);
        ckBox.setBackground(Ui.round(Ui.PANEL, this, 12));
        ckBox.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        LinearLayout.LayoutParams cklp = new LinearLayout.LayoutParams(-1, -2);
        cklp.setMargins(0, Ui.dp(this, 2), 0, Ui.dp(this, 8));
        p.addView(ckBox, cklp);

        LinearLayout ckHead = new LinearLayout(this);
        ckHead.setOrientation(LinearLayout.HORIZONTAL);
        ckHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView ckTitle = Ui.text(this, "小红书 Cookie（可选）", 11.5f, Ui.DIM);
        TextView ckToggle = Ui.text(this, "展开", 11.5f, Ui.ACCENT);
        ckToggle.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), 0, Ui.dp(this, 4));
        ckHead.addView(ckTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        ckHead.addView(ckToggle);
        ckBox.addView(ckHead);

        etCookie = new EditText(this);
        etCookie.setHint("把浏览器里的整行 Cookie 贴进来");
        etCookie.setTextSize(11.5f);
        etCookie.setTextColor(Ui.TEXT);
        etCookie.setHintTextColor(0xFF6C7A89);
        etCookie.setBackground(Ui.round(Ui.DARK, this, 9));
        etCookie.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        etCookie.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etCookie.setText(NetSource.xhsCookie());
        etCookie.setVisibility(View.GONE);
        LinearLayout.LayoutParams ckelp = new LinearLayout.LayoutParams(-1, -2);
        ckelp.setMargins(0, Ui.dp(this, 7), 0, 0);
        ckBox.addView(etCookie, ckelp);

        TextView ckHint = Ui.text(this,
                "小红书不登录一律返回「笔记暂时无法浏览」。贴一次 Cookie 就能长期用，"
                + "只有这条链路需要它。", 10f, 0xFF6C7A89);
        ckHint.setVisibility(View.GONE);
        ckHint.setPadding(0, Ui.dp(this, 6), 0, 0);
        ckHint.setLineSpacing(Ui.dp(this, 2), 1f);
        ckBox.addView(ckHint);

        Ui.bouncy(ckHead, v -> {
            boolean show = etCookie.getVisibility() != View.VISIBLE;
            etCookie.setVisibility(show ? View.VISIBLE : View.GONE);
            ckHint.setVisibility(show ? View.VISIBLE : View.GONE);
            ckToggle.setText(show ? "收起" : "展开");
            if (!show) {
                NetSource.setXhsCookie(etCookie.getText().toString());
                getSharedPreferences("net", MODE_PRIVATE)
                        .edit().putString("xhs_cookie", NetSource.xhsCookie()).apply();
                toast(NetSource.xhsCookie().isEmpty() ? "Cookie 已清空" : "Cookie 已记住");
            }
            Ui.switchIn(show ? etCookie : ckHead);
        });

        netBtn = Ui.text(this, "解析并下载", 14.5f, 0xFF16222E);
        netBtn.setGravity(Gravity.CENTER);
        netBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        netBtn.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        netBtn.setBackground(Ui.grad(this, Ui.ACCENT, Ui.ACCENT2, 13));
        Ui.bouncy(netBtn, v -> startNetJob());
        p.addView(netBtn, new LinearLayout.LayoutParams(-1, -2));

        netBar = new Ui.Bar(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 10));
        blp.setMargins(0, Ui.dp(this, 4), 0, 0);
        p.addView(netBar, blp);
        netBar.setVisibility(View.GONE);

        tvNetInfo = Ui.text(this, "", 13, Ui.TEXT);
        tvNetInfo.setPadding(0, Ui.dp(this, 12), 0, 0);
        p.addView(tvNetInfo);

        tvNetStatus = Ui.text(this, "", 12, Ui.DIM);
        tvNetStatus.setPadding(0, Ui.dp(this, 4), 0, 0);
        tvNetStatus.setOnLongClickListener(v -> {
            String t = lastNetError == null ? tvNetStatus.getText().toString() : lastNetError;
            if (t.isEmpty()) return true;
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("dfy", t));
            toast("诊断信息已复制，发给我就行");
            return true;
        });
        tvNetStatus.setLineSpacing(Ui.dp(this, 2), 1f);
        p.addView(tvNetStatus);

        // 本地视频转 MP3
        LinearLayout convCard = new LinearLayout(this);
        convCard.setOrientation(LinearLayout.VERTICAL);
        convCard.setBackground(Ui.round(Ui.PANEL, this, 14));
        convCard.setPadding(Ui.dp(this, 16), Ui.dp(this, 13), Ui.dp(this, 16), Ui.dp(this, 13));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.setMargins(0, Ui.dp(this, 16), 0, 0);
        convCard.addView(Ui.title(this, "本地音视频提取", 14.5f));
        TextView cd = Ui.text(this, "选手机里的视频或音频文件，抽出音轨另存一份。\n"
                + "输入：MP4 / MOV / MKV / WEBM / 3GP / TS / M4A / AAC / FLAC / OGG / "
                + "WAV / MP3 / AMR 等系统能解的都行，也支持 .m3u8 播放列表（含 AES-128 加密的）。\n"
                + "输出：MP3 / M4A / AAC / WAV，在下面「转换设置」里挑。", 11.5f, Ui.DIM);
        cd.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 10));
        convCard.addView(cd);
        TextView pick = Ui.text(this, "选择视频文件", 13.5f, Ui.ACCENT);
        pick.setGravity(Gravity.CENTER);
        pick.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
        pick.setBackground(Ui.roundStroke(0xFF16222E, Ui.ACCENT2, this, 12, 1));
        Ui.bouncy(pick, v -> pickVideo());
        convCard.addView(pick, new LinearLayout.LayoutParams(-1, -2));
        tvConv = Ui.text(this, "", 11.5f, Ui.DIM);
        tvConv.setPadding(0, Ui.dp(this, 9), 0, 0);
        convCard.addView(tvConv);
        p.addView(convCard, clp);

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 10));
        p.addView(ConvSetup.buildCard(this), slp);

        // 这一页内容会随功能变长（Cookie 行、视频号登录行……），
        // 不套 ScrollView 的话下半部分会被裁在屏幕外，滚也滚不到。
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(p, new FrameLayout.LayoutParams(-1, -2));
        return sv;
    }

    private TextView tvConv;
    private EditText etCookie;
    private String lastNetError = "";

    // ---------------------------------------------------------------- 歌单页

    private LinearLayout buildSheetsPage() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), 0);

        sheetHeadBox = new LinearLayout(this);
        sheetHeadBox.setOrientation(LinearLayout.HORIZONTAL);
        sheetHeadBox.setGravity(Gravity.CENTER_VERTICAL);

        tvSheetTitle = Ui.title(this, "我的歌单", 15);
        TextView add = Ui.text(this, "＋ 新建", 12.5f, Ui.ACCENT);
        add.setGravity(Gravity.CENTER);
        add.setPadding(Ui.dp(this, 13), Ui.dp(this, 7), Ui.dp(this, 13), Ui.dp(this, 7));
        add.setBackground(Ui.roundStroke(0xFF16222E, Ui.ACCENT2, this, 14, 1));
        Ui.bouncy(add, v -> {
            if (openSheetId >= 0) askRenameSheet(openSheetId);
            else askNewSheet();
        });

        TextView back = Ui.text(this, "‹ 返回", 12.5f, Ui.DIM);
        back.setPadding(0, Ui.dp(this, 7), Ui.dp(this, 12), Ui.dp(this, 7));
        Ui.bouncy(back, v -> backToSheets());
        back.setVisibility(View.GONE);
        tvBack = back;

        sheetHeadBox.addView(tvSheetTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        sheetHeadBox.addView(back);
        sheetHeadBox.addView(add);
        p.addView(sheetHeadBox, new LinearLayout.LayoutParams(-1, -2));

        listSheets = new ListView(this);
        listSheets.setDivider(null);
        listSheets.setDividerHeight(0);
        listSheets.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        listSheets.setClipToPadding(false);
        listSheets.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        listSheets.setVerticalScrollBarEnabled(false);
        sheetAdapter = new SheetAdapter();
        listSheets.setAdapter(sheetAdapter);
        listSheets.setOnItemClickListener((a, v, pos, id) -> onSheetClick(pos));
        listSheets.setOnItemLongClickListener((a, v, pos, id) -> {
            if (openSheetId < 0) {
                if (pos >= 0 && pos < sheets.size()) sheetMenu(sheets.get(pos));
            } else {
                if (pos >= 0 && pos < sheetTracks.size()) sheetTrackMenu(sheetTracks.get(pos), pos);
            }
            return true;
        });
        p.addView(listSheets, new LinearLayout.LayoutParams(-1, 0, 1f));
        return p;
    }

    private TextView tvBack;

    // ---------------------------------------------------------------- 队列页

    private LinearLayout buildQueuePage() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), 0);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        btnShuffle = chip("随机 关");
        Ui.bouncy(btnShuffle, v -> {
            shuffleOn = !shuffleOn;
            Core.setShuffle(shuffleOn, svc == null ? -1 : svc.currentIndex());
            btnShuffle.setText(shuffleOn ? "随机 开" : "随机 关");
            paintChip(btnShuffle, shuffleOn);
        });
        btnRepeat = chip("列表循环");
        Ui.bouncy(btnRepeat, v -> {
            repeat = (repeat + 1) % 3;
            Core.setRepeat(repeat);
            btnRepeat.setText(repeatName(repeat));
            paintChip(btnRepeat, repeat != 0);
        });
        TextView save = chip("存为歌单");
        Ui.bouncy(save, v -> askSaveQueueToSheet());
        TextView clr = chip("清空");
        Ui.bouncy(clr, v -> confirmClearQueue());

        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, -2, 1f);
        c1.setMargins(0, 0, Ui.dp(this, 6), 0);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(0, -2, 1f);
        c2.setMargins(0, 0, Ui.dp(this, 6), 0);
        LinearLayout.LayoutParams c3 = new LinearLayout.LayoutParams(0, -2, 1f);
        c3.setMargins(0, 0, Ui.dp(this, 6), 0);
        LinearLayout.LayoutParams c4 = new LinearLayout.LayoutParams(0, -2, 1f);
        bar.addView(btnShuffle, c1);
        bar.addView(btnRepeat, c2);
        bar.addView(save, c3);
        bar.addView(clr, c4);
        p.addView(bar);

        listQueue = new ListView(this);
        listQueue.setDivider(null);
        listQueue.setDividerHeight(0);
        listQueue.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        listQueue.setClipToPadding(false);
        listQueue.setSelector(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        listQueue.setVerticalScrollBarEnabled(false);
        queueAdapter = new TrackAdapter(queue, false);
        listQueue.setAdapter(queueAdapter);
        listQueue.setOnItemClickListener((a, v, pos, id) -> {
            if (svc != null && pos >= 0 && pos < queue.size()) svc.playAt(pos);
        });
        listQueue.setOnItemLongClickListener((a, v, pos, id) -> {
            if (pos >= 0 && pos < queue.size()) queueMenu(pos);
            return true;
        });
        p.addView(listQueue, new LinearLayout.LayoutParams(-1, 0, 1f));
        return p;
    }

    private TextView chip(String s) {
        TextView t = Ui.text(this, s, 11.5f, Ui.DIM);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        t.setBackground(Ui.round(Ui.PANEL, this, 12));
        return t;
    }

    private void paintChip(TextView t, boolean on) {
        t.setTextColor(on ? Ui.ACCENT : Ui.DIM);
        t.setBackground(Ui.round(on ? 0xFF1D3346 : Ui.PANEL, this, 12));
    }

    // ---------------------------------------------------------------- 播放条

    private View buildPlayerBar() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(Ui.grad(this, 0xFF2A475E, 0xFF172230, 18));
        outer.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 8));
        // 整条都能点开详情（按钮自己会吃掉点击，不影响）
        outer.setOnClickListener(v -> {
            if (nowPanel != null) nowPanel.show();
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-1, -2);
        olp.setMargins(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        outer.setLayoutParams(olp);

        // 顶部把手：点一下或往上滑都展开详情
        LinearLayout grab = new LinearLayout(this);
        grab.setOrientation(LinearLayout.HORIZONTAL);
        grab.setGravity(Gravity.CENTER);
        grab.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 5));
        View grabDot = new View(this);
        grabDot.setBackground(Ui.round(0xFF4A6076, this, 2));
        grab.addView(grabDot, new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 4)));
        outer.addView(grab, new LinearLayout.LayoutParams(-1, -2));
        final float[] gy = new float[1];
        grab.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    gy[0] = e.getRawY();
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    float d = gy[0] - e.getRawY();
                    // 上滑超过 6dp 或基本没动（当点击）都展开
                    if (d > Ui.dp(this, 6) || Math.abs(d) <= Ui.dp(this, 6)) {
                        if (nowPanel != null) nowPanel.show();
                    }
                    return true;
            }
            return false;
        });

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        disc = new Ui.Disc(this);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44));
        dlp.setMargins(0, 0, Ui.dp(this, 11), 0);
        row.addView(disc, dlp);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        tvNow = Ui.text(this, "还没在放歌", 13.5f, Ui.TEXT);
        tvNow.setSingleLine(true);
        tvNow.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        tvNow.setMarqueeRepeatLimit(-1);
        tvNow.setSelected(true);
        tvArtist = Ui.text(this, "从曲库挑一首", 11f, Ui.DIM);
        tvArtist.setSingleLine(true);
        mid.addView(tvNow);
        mid.addView(tvArtist);
        mid.setOnClickListener(v -> {
            if (nowPanel != null) nowPanel.show();
        });
        disc.setOnClickListener(v -> {
            if (nowPanel != null) nowPanel.show();
        });
        row.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

        tvTime = Ui.text(this, "00:00", 10.5f, Ui.DIM);
        tvTime.setPadding(0, 0, Ui.dp(this, 8), 0);
        row.addView(tvTime);

        TextView prevBtn = Ui.text(this, "‹", 20f, Ui.DIM);
        prevBtn.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vl1 = new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 40));
        Ui.bouncy(prevBtn, v -> {
            if (svc != null) svc.prev();
        });
        row.addView(prevBtn, vl1);

        TextView nextBtn = Ui.text(this, "›", 20f, Ui.DIM);
        nextBtn.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vl2 = new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 40));
        Ui.bouncy(nextBtn, v -> {
            if (svc != null) svc.next();
        });
        row.addView(nextBtn, vl2);

        btnPlay = Ui.text(this, "▶", 15f, 0xFF0F1A24);
        btnPlay.setGravity(Gravity.CENTER);
        btnPlay.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btnPlay.setBackground(oval(Ui.ACCENT));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
        btnPlay.setLayoutParams(plp);
        Ui.bouncy(btnPlay, v -> {
            if (svc == null) return;
            if (svc.currentIndex() < 0 && !queue.isEmpty()) svc.playAt(0);
            else svc.toggle();
        });
        row.addView(btnPlay);

        outer.addView(row, new LinearLayout.LayoutParams(-1, -2));

        playBar = new Ui.Bar(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 14));
        blp.setMargins(Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 56), 0);
        outer.addView(playBar, blp);
        playBar.setOnTouchListener((v, e) -> {
            if (svc == null) return true;
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                case android.view.MotionEvent.ACTION_MOVE:
                    dragging = true;
                    playBar.setPct(e.getX() / Math.max(1, playBar.getWidth()));
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    Track t = svc.currentTrack();
                    if (t != null && t.dur > 0) {
                        svc.seekTo((int) (t.dur * (e.getX() / Math.max(1, playBar.getWidth()))));
                    }
                    return true;
            }
            return false;
        });
        return outer;
    }

    private android.graphics.drawable.GradientDrawable oval(int color) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    // ---------------------------------------------------------------- Tab 栏

    private View buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xFF131A22);
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 10));

        tab0 = tabButton("曲库");
        tab1 = tabButton("在线");
        tab2 = tabButton("歌单");
        tab3 = tabButton("队列");
        ind0 = indicator();
        ind1 = indicator();
        ind2 = indicator();
        ind3 = indicator();

        bar.addView(tabCell(tab0, ind0), new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(tabCell(tab1, ind1), new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(tabCell(tab2, ind2), new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(tabCell(tab3, ind3), new LinearLayout.LayoutParams(0, -2, 1f));

        Ui.bouncy(tab0, v -> showTab(0, true));
        Ui.bouncy(tab1, v -> showTab(1, true));
        Ui.bouncy(tab2, v -> showTab(2, true));
        Ui.bouncy(tab3, v -> showTab(3, true));
        return bar;
    }

    private TextView tabButton(String s) {
        TextView t = Ui.text(this, s, 12.5f, Ui.DIM);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private View indicator() {
        View v = new View(this);
        v.setBackground(Ui.round(Ui.ACCENT, this, 2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 16), Ui.dp(this, 3));
        lp.setMargins(0, Ui.dp(this, 5), 0, 0);
        v.setLayoutParams(lp);
        v.setAlpha(0f);
        return v;
    }

    private View tabCell(TextView t, View ind) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.addView(t);
        box.addView(ind);
        return box;
    }

    private void showTab(int i, boolean animate) {
        curTab = i;
        pageLib.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
        pageOnline.setVisibility(i == 1 ? View.VISIBLE : View.GONE);
        pageSheets.setVisibility(i == 2 ? View.VISIBLE : View.GONE);
        pageQueue.setVisibility(i == 3 ? View.VISIBLE : View.GONE);

        TextView[] tabs = {tab0, tab1, tab2, tab3};
        View[] inds = {ind0, ind1, ind2, ind3};
        String[] names = {"我的音乐", "在线子库", "我的歌单", "播放队列"};
        for (int k = 0; k < tabs.length; k++) {
            boolean on = k == i;
            tabs[k].setTextColor(on ? Ui.ACCENT : Ui.DIM);
            tabs[k].setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD
                    : android.graphics.Typeface.DEFAULT);
            inds[k].animate().alpha(on ? 1f : 0f).scaleX(on ? 1f : 0.4f)
                    .setDuration(220).start();
            if (on) {
                tabs[k].animate().cancel();
                tabs[k].setScaleX(1.06f);
                tabs[k].setScaleY(1.06f);
                Ui.springBack(tabs[k]);
            }
        }
        tvHeadSub.setText(names[i]);
        if (animate) {
            Ui.switchIn(content.getChildAt(i));
        }
    }

    // ================================================================ 曲库

    /** 处理完一首歌（降噪/分离）之后，让曲库把它扫进来 */
    public void rescanLibrary() {
        refreshLibrary();
    }

    private void refreshLibrary() {
        if (!hasPerm()) {
            requestPermissions(new String[]{permName()}, REQ_PERM);
            return;
        }
        toast("正在扫描…");
        new Thread(() -> {
            final List<Track> found = MediaScanner.scanAudio(this);
            runOnUiThread(() -> {
                // 一首都没扫到但上次有内容：多半是系统媒体库还在重建索引，
                // 直接清空会让用户以为歌全丢了，所以保留旧的并说明原因。
                if (found.isEmpty() && !lib.isEmpty()) {
                    toast("这次没扫到歌曲（系统索引可能还在更新），先保留上次的列表");
                    return;
                }
                Core.setLibrary(Track.listToJson(found));
                lib.clear();
                lib.addAll(found);
                applyFilter(etSearch.getText().toString());
                toast("扫到 " + found.size() + " 首");
            });
        }).start();
    }

    private void applyFilter(String q) {
        shown.clear();
        String ql = q == null ? "" : q.trim().toLowerCase();
        for (Track t : lib) {
            if (ql.isEmpty()
                    || t.title.toLowerCase().contains(ql)
                    || t.artist.toLowerCase().contains(ql)
                    || t.album.toLowerCase().contains(ql)) {
                shown.add(t);
            }
        }
        sortShown();
        libAdapter.notifyDataSetChanged();
        paintSortChips();
        if (shown.isEmpty() && !lib.isEmpty()) {
            // 搜索没结果
        }
    }

    private void setSortMode(int m) {
        sortMode = m;
        getSharedPreferences("ui", MODE_PRIVATE).edit().putInt("sort_lib", m).apply();
        sortShown();
        libAdapter.notifyDataSetChanged();
        paintSortChips();
        if (listLib != null) listLib.setSelection(0);
    }

    private void paintSortChips() {
        if (sortChips == null) return;
        for (int i = 0; i < sortChips.length; i++) {
            TextView t = sortChips[i];
            if (i == sortMode) {
                t.setBackground(Ui.grad(this, Ui.ACCENT, Ui.ACCENT2, 12));
                t.setTextColor(0xFF0E141B);
                t.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                t.setBackground(Ui.roundStroke(Ui.CARD_HI, Ui.CARD_HI, this, 12, 1));
                t.setTextColor(Ui.TEXT);
                t.setTypeface(Typeface.DEFAULT);
            }
        }
    }

    /** 只改 shown 的顺序，不动 lib 原始顺序，所以来回切不会“越排越乱” */
    private void sortShown() {
        if (sortMode == 0) {
            shown.clear();
            String q = etSearch == null ? "" : etSearch.getText().toString();
            String ql = q == null ? "" : q.trim().toLowerCase();
            for (Track t : lib) {
                if (ql.isEmpty()
                        || t.title.toLowerCase().contains(ql)
                        || t.artist.toLowerCase().contains(ql)
                        || t.album.toLowerCase().contains(ql)) {
                    shown.add(t);
                }
            }
            return;
        }
        java.text.Collator col = java.text.Collator.getInstance(java.util.Locale.CHINA);
        switch (sortMode) {
            case 1:
                shown.sort((x, y) -> col.compare(x.title, y.title));
                break;
            case 2:
                shown.sort((x, y) -> Long.compare(y.mtime, x.mtime));   // 新的在前
                break;
            case 3:
                shown.sort((x, y) -> Long.compare(y.size, x.size));     // 大的在前
                break;
            case 4:
                shown.sort((x, y) -> Integer.compare(y.dur, x.dur));    // 长的在前
                break;
            case 5:
                shown.sort((x, y) -> {
                    int r = col.compare(x.artist, y.artist);
                    return r != 0 ? r : col.compare(x.title, y.title);
                });
                break;
            default:
                break;
        }
    }

    private void playTrack(Track t) {
        Core.addTracks("[" + t.toJson() + "]");
        reloadQueue();
        // 按「曲目身份」定位，不用裸下标：队列随时可能被别的操作增删，
        // 旧代码只比对 path，遇到同名不同文件会定位到错误的行。
        String k = t.key();
        int idx = -1;
        for (int i = 0; i < queue.size(); i++) {
            if (k.equals(queue.get(i).key())) {
                idx = i;
                break;
            }
        }
        if (idx < 0 && !t.path.isEmpty()) {
            for (int i = 0; i < queue.size(); i++) {
                if (t.path.equals(queue.get(i).path)) {
                    idx = i;
                    break;
                }
            }
        }
        if (idx >= 0 && svc != null) svc.playAt(idx);
        else toast("播放服务还在起，稍等一下");
    }

    private void trackMenu(final Track t) {
        new AlertDialog.Builder(this)
                .setTitle(t.title)
                .setItems(new String[]{"立即播放", "加入队列", "加入歌单…", "删除文件…"}, (d, w) -> {
                    if (w == 0) playTrack(t);
                    else if (w == 1) addToQueue(t);
                    else if (w == 2) pickSheetFor(t);
                    else deleteTrackFile(t);
                })
                .show();
    }

    /**
     * 把这个音频文件从本机磁盘上真删掉，然后从曲库和队列里一起摘掉。
     * 主要给「在线解析 / 本地转换」产出的那些文件做清理用，删了就找不回来。
     */
    private void deleteTrackFile(final Track t) {
        if (t == null || t.path == null || t.path.isEmpty()) {
            toast("这条没有本地文件");
            return;
        }
        Uri u;
        try {
            u = Uri.parse(t.path);
        } catch (Exception e) {
            toast("路径不对，删不了");
            return;
        }
        String scheme = u.getScheme();
        // 曲库记录存的是绝对路径（scheme 为 null），那是有文件的，能删。
        // 只有真正的 http(s) 在线地址才没有本地文件。
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            removeFromLists(t);
            toast("这是个在线地址，没有本地文件，已从列表移除");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("删除文件")
                .setMessage(t.display() + "\n\n本机上的这个音频文件会被真删掉，删了找不回来。")
                .setPositiveButton("删掉", (d, w) -> {
                    final boolean ok = Converter.tryDeleteSource(MainActivity.this, u);
                    runOnUiThread(() -> {
                        if (!ok) {
                            toast("没删掉，可能没有写权限");
                            return;
                        }
                        for (int i = queue.size() - 1; i >= 0; i--) {
                            if (queue.get(i).key().equals(t.key())) Core.removeAt(i);
                        }
                        reloadQueue();
                        for (int i = lib.size() - 1; i >= 0; i--) {
                            if (lib.get(i).key().equals(t.key())) lib.remove(i);
                        }
                        Core.setLibrary(Track.listToJson(lib));
                        applyFilter(etSearch.getText().toString());
                        toast("已删除");
                    });
                })
                .setNegativeButton("算了", null)
                .show();
    }

    /** 只把这条从曲库/队列里摘掉，不碰磁盘 */
    private void removeFromLists(final Track t) {
        runOnUiThread(() -> {
            for (int i = queue.size() - 1; i >= 0; i--) {
                if (queue.get(i).key().equals(t.key())) Core.removeAt(i);
            }
            reloadQueue();
            for (int i = lib.size() - 1; i >= 0; i--) {
                if (lib.get(i).key().equals(t.key())) lib.remove(i);
            }
            Core.setLibrary(Track.listToJson(lib));
            applyFilter(etSearch.getText().toString());
        });
    }

    private void addToQueue(Track t) {
        String r = Core.addTracks("[" + t.toJson() + "]");
        reloadQueue();
        int added = 0;
        try {
            added = new JSONObject(r).optInt("added", 0);
        } catch (Exception ignore) {
        }
        toast(added > 0 ? "已加入队列" : "队列里已经有这首了");
    }

    // ================================================================ 队列

    private void reloadQueue() {
        queue.clear();
        queue.addAll(Track.fromJsonArray(Core.playlist()));
        if (queueAdapter != null) queueAdapter.notifyDataSetChanged();
        if (svc != null) svc.setPlaylist(new ArrayList<>(queue));
        if (queue.isEmpty() && tvNow != null) {
            tvNow.setText("还没在放歌");
            tvArtist.setText("曲库是空的，先扫一下");
        }
    }

    private void queueMenu(final int pos) {
        final Track t = queue.get(pos);
        new AlertDialog.Builder(this)
                .setTitle(t.title)
                .setItems(new String[]{"播放", "上移", "下移", "从队列移除", "删除文件…"}, (d, w) -> {
                    if (w == 0) {
                        if (svc != null) svc.playAt(pos);
                    } else if (w == 1) {
                        Core.moveTrack(pos, Math.max(0, pos - 1));
                        reloadQueue();
                    } else if (w == 2) {
                        Core.moveTrack(pos, Math.min(queue.size() - 1, pos + 1));
                        reloadQueue();
                    } else if (w == 3) {
                        Core.removeAt(pos);
                        reloadQueue();
                    } else {
                        deleteTrackFile(t);
                    }
                })
                .show();
    }

    private void confirmClearQueue() {
        new AlertDialog.Builder(this)
                .setMessage("把当前队列清空？歌单和曲库不受影响。")
                .setPositiveButton("清空", (d, w) -> {
                    Core.clearPlaylist();
                    reloadQueue();
                })
                .setNegativeButton("算了", null)
                .show();
    }

    private String repeatName(int m) {
        if (m == 0) return "不循环";
        if (m == 1) return "列表循环";
        return "单曲循环";
    }

    // ================================================================ 歌单

    public static class Sheet {
        public long id;
        public String name = "";
        public int count;
    }

    private void reloadSheets() {
        sheets.clear();
        try {
            JSONArray a = new JSONArray(Core.listsJson());
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Sheet s = new Sheet();
                s.id = o.optLong("id");
                s.name = o.optString("name", "歌单");
                s.count = o.optInt("count", 0);
                sheets.add(s);
            }
        } catch (Exception ignore) {
        }
        sheetAdapter.notifyDataSetChanged();
    }

    private void askNewSheet() {
        final EditText et = new EditText(this);
        et.setHint("歌单名，比如「通勤」");
        et.setSingleLine(true);
        et.setTextColor(Ui.TEXT);
        et.setHintTextColor(0xFF6C7A89);
        new AlertDialog.Builder(this)
                .setTitle("新建歌单")
                .setView(et)
                .setPositiveButton("建", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) n = "新歌单";
                    Core.createList(n);
                    reloadSheets();
                    toast("歌单「" + n + "」建好了");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void askRenameSheet(final long id) {
        String cur = "";
        for (Sheet s : sheets) if (s.id == id) cur = s.name;
        final EditText et = new EditText(this);
        et.setText(cur);
        et.setSingleLine(true);
        et.setTextColor(Ui.TEXT);
        new AlertDialog.Builder(this)
                .setTitle("改个名字")
                .setView(et)
                .setPositiveButton("改", (d, w) -> {
                    Core.renameList(id, et.getText().toString());
                    reloadSheets();
                    if (openSheetId == id) {
                        refreshSheetTracks(id);
                    }
                    toast("改好了");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void onSheetClick(int pos) {
        if (openSheetId < 0) {
            if (pos >= 0 && pos < sheets.size()) sheetMenu(sheets.get(pos));
        } else {
            if (pos >= 0 && pos < sheetTracks.size()) {
                Track t = sheetTracks.get(pos);
                playTrack(t);
            }
        }
    }

    private void sheetMenu(final Sheet s) {
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(s.name + "（" + s.count + " 首）")
                .setItems(new String[]{"播放全部", "追加到当前队列", "查看曲目", "重命名", "删除歌单"},
                        (dg, w) -> {
                            if (w == 0) {
                                int n = Core.loadList(s.id, true);
                                reloadQueue();
                                if (n > 0 && svc != null) svc.playAt(0);
                                toast("开播：" + n + " 首");
                            } else if (w == 1) {
                                int n = Core.loadList(s.id, false);
                                reloadQueue();
                                toast("队列现在 " + n + " 首");
                            } else if (w == 2) {
                                openSheet(s.id);
                            } else if (w == 3) {
                                askRenameSheet(s.id);
                            } else {
                                new AlertDialog.Builder(this)
                                        .setMessage("删掉歌单「" + s.name + "」？里面的歌不会从曲库消失。")
                                        .setPositiveButton("删", (d2, w2) -> {
                                            Core.deleteList(s.id);
                                            reloadSheets();
                                            toast("已删除");
                                        })
                                        .setNegativeButton("算了", null)
                                        .show();
                            }
                        })
                .create();
        d.show();
    }

    private void openSheet(long id) {
        openSheetId = id;
        tvBack.setVisibility(View.VISIBLE);
        refreshSheetTracks(id);
        Ui.switchIn(listSheets);
    }

    private void refreshSheetTracks(long id) {
        sheetTracks.clear();
        sheetTracks.addAll(Track.fromJsonArray(Core.listTracks(id)));
        String name = "歌单";
        for (Sheet s : sheets) if (s.id == id) name = s.name;
        tvSheetTitle.setText(name + " · " + sheetTracks.size() + " 首");
        sheetAdapter.notifyDataSetChanged();
        if (sheetTracks.isEmpty()) toast("这个歌单还是空的，长按歌曲可以往里放");
    }

    private void backToSheets() {
        openSheetId = -1;
        tvBack.setVisibility(View.GONE);
        tvSheetTitle.setText("我的歌单");
        reloadSheets();
        Ui.switchIn(listSheets);
    }

    private void sheetTrackMenu(final Track t, final int pos) {
        new AlertDialog.Builder(this)
                .setTitle(t.title)
                .setItems(new String[]{"播放", "从歌单移除"}, (d, w) -> {
                    if (w == 0) playTrack(t);
                    else {
                        Core.removeFromList(openSheetId, pos);
                        refreshSheetTracks(openSheetId);
                        reloadSheets();
                    }
                })
                .show();
    }

    /** 在曲库长按「加入歌单」时选目标 */
    private void pickSheetFor(final Track t) {
        reloadSheets();
        final List<String> names = new ArrayList<>();
        for (Sheet s : sheets) names.add(s.name + "（" + s.count + " 首）");
        names.add("＋ 新建歌单…");
        new AlertDialog.Builder(this)
                .setTitle("加到哪个歌单")
                .setItems(names.toArray(new String[0]), (d, w) -> {
                    if (w >= 0 && w < sheets.size()) {
                        String r = Core.addToList(sheets.get(w).id, "[" + t.toJson() + "]");
                        reloadSheets();
                        int added = 0;
                        try {
                            added = new JSONObject(r).optInt("added", 0);
                        } catch (Exception ignore) {
                        }
                        toast(added > 0 ? "已加入「" + sheets.get(w).name + "」" : "歌单里已经有这首了");
                    } else {
                        final EditText et = new EditText(this);
                        et.setHint("歌单名");
                        et.setSingleLine(true);
                        et.setTextColor(Ui.TEXT);
                        new AlertDialog.Builder(this)
                                .setTitle("新建歌单")
                                .setView(et)
                                .setPositiveButton("建", (d2, w2) -> {
                                    String n = et.getText().toString().trim();
                                    if (n.isEmpty()) n = "新歌单";
                                    long id = Core.createList(n);
                                    Core.addToList(id, "[" + t.toJson() + "]");
                                    reloadSheets();
                                    toast("已建「" + n + "」并放进去");
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .show();
    }

    private void askSaveQueueToSheet() {
        reloadSheets();
        if (queue.isEmpty()) {
            toast("队列是空的，先加几首");
            return;
        }
        final List<String> names = new ArrayList<>();
        for (Sheet s : sheets) names.add(s.name + "（" + s.count + " 首）");
        names.add("＋ 新建歌单…");
        new AlertDialog.Builder(this)
                .setTitle("把当前 " + queue.size() + " 首存进")
                .setItems(names.toArray(new String[0]), (d, w) -> {
                    if (w >= 0 && w < sheets.size()) {
                        int n = Core.saveQueueToList(sheets.get(w).id);
                        reloadSheets();
                        toast("「" + sheets.get(w).name + "」现在有 " + n + " 首");
                    } else {
                        final EditText et = new EditText(this);
                        et.setHint("歌单名");
                        et.setSingleLine(true);
                        et.setTextColor(Ui.TEXT);
                        new AlertDialog.Builder(this)
                                .setTitle("新建歌单")
                                .setView(et)
                                .setPositiveButton("存", (d2, w2) -> {
                                    String n = et.getText().toString().trim();
                                    if (n.isEmpty()) n = "新歌单";
                                    long id = Core.createList(n);
                                    int c = Core.saveQueueToList(id);
                                    reloadSheets();
                                    toast("存好了：" + n + " · " + c + " 首");
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .show();
    }

    // ================================================================ 在线子库

    private void startNetJob() {
        if (netBusy) {
            toast("上一个还在跑，稍等");
            return;
        }
        final String input = etUrl.getText().toString().trim();
        if (input.isEmpty()) {
            toast("先粘一条链接");
            return;
        }

        // 视频号 / YouTube 的页面数据不在 HTML 里，纯 HTTP 解析拿不到地址，
        // 必须开一个真浏览器（WebView）让它自己去请求，我们在网络层截住。
        if (NetSource.needsBrowser(input)) {
            startBrowserGrab(input);
            return;
        }

        netBusy = true;
        netBar.setVisibility(View.VISIBLE);
        netBar.setPct(0f);
        tvNetInfo.setText("");
        setNetStatus("正在解析链接…");

        new Thread(() -> {
            try {
                final NetSource.Info info = NetSource.resolve(input);
                runFromInfo(info);
            } catch (final Exception e) {
                onNetFail(e);
            } finally {
                netBusy = false;
            }
        }).start();
    }

    /** 用内置浏览器打开页面，把真实媒体流地址截下来，然后走同一套下载/转换 */
    private void startBrowserGrab(final String input) {
        final String pageUrl = NetSource.firstUrlOf(input);
        if (pageUrl == null) {
            toast("没从里面认出 http 链接");
            return;
        }
        netBusy = true;
        netBar.setVisibility(View.VISIBLE);
        netBar.setPct(0.03f);
        tvNetInfo.setText("");
        setNetStatus(NetSource.needsBrowser(input) && !WebGrab.hasCookie()
                ? "正在用内置浏览器打开页面。如果要在小窗里登录，登录完它会自己继续。"
                : "正在用内置浏览器打开页面抓流…");

        WebGrab.grab(this, pageUrl, 35, new WebGrab.Callback() {
            @Override
            public void onFound(final String u, final String title) {
                setNetStatus("抓到地址了，开始下载…");
                new Thread(() -> {
                    try {
                        NetSource.Info info = new NetSource.Info();
                        info.site = "browser";
                        info.title = (title == null || title.trim().isEmpty())
                                ? "在线视频" : title.trim();
                        info.url = u;
                        info.ext = guessExt(u);
                        info.referer = pageUrl;
                        runFromInfo(info);
                    } catch (final Exception e) {
                        onNetFail(e);
                    } finally {
                        netBusy = false;
                    }
                }).start();
            }

            @Override
            public void onFail(String msg) {
                netBusy = false;
                netBar.setVisibility(View.GONE);
                setNetStatus("没能抓到：" + msg);
            }
        });
    }

    private static String guessExt(String u) {
        String lu = u == null ? "" : u.toLowerCase();
        if (lu.contains(".m3u8")) return "m3u8";
        if (lu.contains(".m4a")) return "m4a";
        if (lu.contains(".mp3")) return "mp3";
        if (lu.contains(".webm")) return "webm";
        if (lu.contains(".flv")) return "flv";
        return "mp4";
    }

    /** 拿到 Info 之后统一走这里：下载 -> 抽音轨 -> 进曲库/队列（后台线程）*/
    private void runFromInfo(final NetSource.Info info) throws Exception {
        File tmp = null;
        try {
            runOnUiThread(() -> {
                tvNetInfo.setText("✔ " + info.describe());
                if (!info.note.isEmpty()) setNetStatus(info.note);
            });

            tmp = NetSource.download(this, info, (pct, msg) ->
                    runOnUiThread(() -> {
                        netBar.setPct(pct / 140f);
                        setNetStatus(msg);
                    }));

            final File f = tmp;
            runOnUiThread(() -> setNetStatus("正在把音轨抽出来转换…"));
            // 以前走 convertAs，只带文件名、不带任何设置，
            // 所以「转换设置」里选了什么格式/降噪，在线解析出来的永远是默认 MP3。
            // 现在改成读用户在设置里选的 Options。
            final Converter.Options nopt = ConvSetup.toOptions(this, info.title);
            nopt.deleteSource = false;  // 抓下来的是临时文件，下面 finally 会删
            Converter.Result r = Converter.convert(this, Uri.fromFile(f),
                    (pct, msg) -> runOnUiThread(() -> {
                        netBar.setPct(0.72f + pct / 100f * 0.28f);
                        setNetStatus(msg);
                    }), nopt);

            final String disp = r.display;
            // 做成一条 Track 塞进曲库缓存，并加入队列
            Track t = new Track(0, info.title, info.artist, "在线子库", r.uri.toString(), info.durSec);
            final String tj = t.toJson();
            Core.addTracks("[" + tj + "]");
            runOnUiThread(() -> {
                netBar.setPct(1f);
                setNetStatus("完成：" + disp);
                tvConv.setText("");
                reloadQueue();
                refreshLibrary();
                toast("搞定，已加入队列");
            });
        } finally {
            if (tmp != null) tmp.delete();
        }
    }

    private void onNetFail(final Exception e) {
        final String msg = NetSource.explain(e);
        lastNetError = msg;
        runOnUiThread(() -> {
            setNetStatus("失败：" + msg);
            netBar.setPct(0f);
            toast("没成功，看下面那行提示");
        });
    }

    private void setNetStatus(String s) {
        tvNetStatus.setText(s);
        tvNetStatus.setAlpha(0.4f);
        tvNetStatus.animate().alpha(1f).setDuration(180).start();
    }

    // ================================================================ 本地视频转 MP3

    private void pickVideo() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "video/*", "audio/*",
                "application/vnd.apple.mpegurl",     // .m3u8
                "application/x-mpegURL",
                "audio/mpegurl",
                "audio/x-mpegurl",
                "application/octet-stream",          // 有些 ROM 把 m3u8/ts 认成这个
                "application/x-mpeg",
                "video/mp2t"});
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast("没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (ConvSetup.handleResult(this, req, res, data)) return;
        if (req != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        askNameThenConvert(uri);
    }

    /** 转之前先让用户确认/改文件名 */
    private void askNameThenConvert(final Uri uri) {
        final String origin = Converter.queryDisplayName(this, uri);
        String base = origin;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);

        final EditText et = new EditText(this);
        et.setText(base);
        et.setSingleLine(true);
        et.setSelection(et.getText().length());
        et.setTextColor(Ui.TEXT);
        et.setHintTextColor(0xFF6C7A89);
        et.setBackground(Ui.round(Ui.PANEL, this, 10));
        et.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 4));
        box.addView(Ui.text(this, "原文件：" + origin, 11f, Ui.DIM));
        box.addView(et, new LinearLayout.LayoutParams(-1, -2));

        new android.app.AlertDialog.Builder(this)
                .setTitle("保存成什么名字")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("开始转换", (d, w) -> {
                    // 用户在名字里写了 xxx.wav / xxx.m4a，就把输出格式跟着改过来，
                    // 否则会出现「我明明写的是 wav，出来还是 mp3」
                    String typed = et.getText().toString();
                    String wantFmt = Converter.fmtOfExt(typed);
                    if (wantFmt != null && !wantFmt.equals(ConvSetup.outFormat(this))) {
                        ConvSetup.setOutFormat(this, wantFmt);
                        ConvSetup.refresh(this);
                        toast("输出格式跟着改成 " + Converter.labelOf(wantFmt) + " 了");
                    }
                    startConvert(uri, typed);
                })
                .show();
    }

    private void startConvert(final Uri uri, final String wantName) {
        final Converter.Options opts = ConvSetup.toOptions(this, wantName);
        tvConv.setText("准备中…");
        new Thread(() -> {
            try {
                Converter.Result r = Converter.convert(this, uri,
                        (pct, msg) -> runOnUiThread(() -> tvConv.setText(msg + "  " + pct + "%")),
                        opts);
                final String extra;
                if (!opts.deleteSource) extra = "";
                else extra = r.sourceDeleted ? "（原视频已删除）" : "（原视频没删掉，可能没权限）";
                runOnUiThread(() -> {
                    tvConv.setText("完成：" + r.display + extra);
                    toast(Converter.labelOf(opts.outFormat) + " 已存好");
                    refreshLibrary();
                    reloadQueue();
                });
            } catch (final Exception e) {
                final String m = e.getMessage() == null ? e.toString() : e.getMessage();
                runOnUiThread(() -> {
                    tvConv.setText("失败：" + m);
                    toast("转不了：" + m);
                });
            }
        }).start();
    }

    private String queryName(Uri uri) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME));
            }
        } catch (Exception ignore) {
        }
        return name == null ? uri.getLastPathSegment() : name;
    }

    // ================================================================ 播放回调

    private void hookService(int tries) {
        PlayerService s = PlayerService.INSTANCE;
        if (s != null) {
            svc = s;
            s.setListener(this);
            s.setPlaylist(new ArrayList<>(queue));
            return;
        }
        if (tries < 40) h.postDelayed(() -> hookService(tries + 1), 150);
    }

    @Override
    public void onTrackChanged(int index, Track t) {
        if (t == null) return;
        tvNow.setText(t.title);
        tvArtist.setText(t.artist == null || t.artist.isEmpty() ? "未知歌手" : t.artist);
        tvNow.setAlpha(0.3f);
        tvNow.animate().alpha(1f).setDuration(260).start();
        btnPlay.setText("❚❚");
        if (disc != null) disc.setSpinning(true);
        Ui.springBack(btnPlay);
    }

    @Override
    public void onPlayError(Track t, String reason) {
        String name = (t == null || t.title == null || t.title.isEmpty()) ? "这首歌" : t.title;
        toast(name + " 播不了：" + reason);
        tvNow.setText(name);
        btnPlay.setText("▶");
        if (disc != null) disc.setSpinning(false);
    }

    @Override
    public void onStateChanged(boolean playing) {
        btnPlay.setText(playing ? "❚❚" : "▶");
        if (disc != null) disc.setSpinning(playing);
    }

    @Override
    public void onProgress(int posMs, int durMs) {
        if (dragging) return;
        if (durMs > 0) {
            playBar.setPct(posMs / (float) durMs);
            tvTime.setText(Ui.fmtTime(posMs));
        }
        // 详情面板开着的时候每 2 秒同步一次「已播到 / 大小」这类信息
        if (nowPanel != null && nowPanel.isOpen()) {
            panelTick++;
            if (panelTick % 4 == 0) nowPanel.refresh();
        }
    }

    // ================================================================ 适配器

    /** 曲目卡片 */
    private class TrackAdapter extends BaseAdapter {
        private final List<Track> data;
        private final boolean showSheetHint;

        TrackAdapter(List<Track> d, boolean hint) {
            data = d;
            showSheetHint = hint;
        }

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public Object getItem(int i) {
            return data.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            LinearLayout card = new LinearLayout(MainActivity.this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setBackground(Ui.round(Ui.PANEL, MainActivity.this, 13));
            card.setPadding(Ui.dp(MainActivity.this, 14), Ui.dp(MainActivity.this, 11),
                    Ui.dp(MainActivity.this, 12), Ui.dp(MainActivity.this, 11));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.setMargins(0, Ui.dp(MainActivity.this, 3), 0, Ui.dp(MainActivity.this, 3));
            card.setLayoutParams(clp);

            Track t = data.get(pos);

            // 序号圆点
            TextView idx = Ui.text(MainActivity.this, String.valueOf(pos + 1), 11f, Ui.ACCENT);
            idx.setGravity(Gravity.CENTER);
            idx.setBackground(oval(0xFF1D3346));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    Ui.dp(MainActivity.this, 26), Ui.dp(MainActivity.this, 26));
            ilp.setMargins(0, 0, Ui.dp(MainActivity.this, 12), 0);
            card.addView(idx, ilp);

            LinearLayout mid = new LinearLayout(MainActivity.this);
            mid.setOrientation(LinearLayout.VERTICAL);
            TextView tt = Ui.text(MainActivity.this, t.title, 14f, Ui.TEXT);
            tt.setSingleLine(true);
            tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            String a = (t.artist == null || t.artist.trim().isEmpty() || "<unknown>".equals(t.artist))
                    ? "未知歌手" : t.artist;
            TextView sub = Ui.text(MainActivity.this, a
                    + (t.dur > 0 ? "  ·  " + Ui.fmtTime(t.dur) : ""), 11f, Ui.DIM);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(tt);
            mid.addView(sub);
            card.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

            if (showSheetHint) {
                TextView more = Ui.text(MainActivity.this, "⋯", 16f, Ui.DIM);
                more.setPadding(Ui.dp(MainActivity.this, 8), 0, Ui.dp(MainActivity.this, 4), 0);
                card.addView(more);
            }

            Ui.popInList(card, pos);
            return card;
        }
    }

    /** 歌单卡片（歌单列表 / 歌单内曲目 两种模式共用一个 ListView） */
    private class SheetAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return openSheetId < 0 ? sheets.size() : sheetTracks.size();
        }

        @Override
        public Object getItem(int i) {
            return openSheetId < 0 ? sheets.get(i) : sheetTracks.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View cv, ViewGroup parent) {
            LinearLayout card = new LinearLayout(MainActivity.this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(Ui.dp(MainActivity.this, 14), Ui.dp(MainActivity.this, 13),
                    Ui.dp(MainActivity.this, 13), Ui.dp(MainActivity.this, 13));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            clp.setMargins(0, Ui.dp(MainActivity.this, 3), 0, Ui.dp(MainActivity.this, 3));
            card.setLayoutParams(clp);

            if (openSheetId < 0) {
                Sheet s = sheets.get(pos);
                card.setBackground(Ui.grad(MainActivity.this, Ui.CARD, 0xFF16232F, 14));

                LinearLayout mid = new LinearLayout(MainActivity.this);
                mid.setOrientation(LinearLayout.VERTICAL);
                TextView tt = Ui.title(MainActivity.this, s.name, 14.5f);
                tt.setSingleLine(true);
                tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                mid.addView(tt);
                mid.addView(Ui.text(MainActivity.this, s.count + " 首", 11f, Ui.DIM));
                card.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView go = Ui.text(MainActivity.this, "▶", 13f, Ui.ACCENT);
                go.setGravity(Gravity.CENTER);
                go.setBackground(oval(0xFF1D3346));
                LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                        Ui.dp(MainActivity.this, 34), Ui.dp(MainActivity.this, 34));
                card.addView(go, glp);
            } else {
                Track t = sheetTracks.get(pos);
                card.setBackground(Ui.round(Ui.PANEL, MainActivity.this, 13));
                TextView idx = Ui.text(MainActivity.this, String.valueOf(pos + 1), 11f, Ui.ACCENT);
                idx.setGravity(Gravity.CENTER);
                idx.setBackground(oval(0xFF1D3346));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        Ui.dp(MainActivity.this, 26), Ui.dp(MainActivity.this, 26));
                ilp.setMargins(0, 0, Ui.dp(MainActivity.this, 12), 0);
                card.addView(idx, ilp);

                LinearLayout mid = new LinearLayout(MainActivity.this);
                mid.setOrientation(LinearLayout.VERTICAL);
                TextView tt = Ui.text(MainActivity.this, t.title, 14f, Ui.TEXT);
                tt.setSingleLine(true);
                tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                mid.addView(tt);
                mid.addView(Ui.text(MainActivity.this, t.artist, 11f, Ui.DIM));
                card.addView(mid, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            Ui.popInList(card, pos);
            return card;
        }
    }

    // ================================================================ 权限 / 杂项

    private String permName() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasPerm() {
        return checkSelfPermission(permName()) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_PERM) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
                refreshLibrary();
            } else {
                toast("没给音频权限，曲库会是空的");
            }
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
