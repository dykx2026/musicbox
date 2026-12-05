package com.dfy.rustplayer.pc;

import org.json.JSONObject;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JWindow;
import javax.swing.JSlider;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * 「音乐盒 · 电脑版」主界面。
 *
 * 版式照手机端搬：手机底部四栏（曲库 / 在线 / 歌单 / 队列）放到最左侧当一个常驻菜单，
 * 右边是竖版单列内容（跟手机一屏一样），最下面是播放条。功能与手机端一一对应，
 * 另外保留原来的「视频转音频」批量转换页。
 */
public final class PcApp extends JFrame {

    // ---------------------------------------------------------------- 配色（照手机 Steam 蓝黑）
    static final Color BG = new Color(0x171A21);
    static final Color PANEL = new Color(0x1B2838);
    static final Color CARD = new Color(0x21374B);
    static final Color CARD_HI = new Color(0x2A475E);
    static final Color ACCENT = new Color(0x66C0F4);
    static final Color ACCENT2 = new Color(0x1A9FFF);
    static final Color TEXT = new Color(0xC7D5E0);
    static final Color DIM = new Color(0xB2C0CC);
    static final Color MUTED = new Color(0x93A3B3);
    static final Color DARK = new Color(0x0E141B);
    static final Color SIDE = new Color(0x131A22);
    static final Color SIDE_HI = new Color(0x1B2838);

    static final String FONT_UI = "Microsoft YaHei UI";
    static final int CONTENT_MAX = 640;      // 竖版内容最大宽度，再宽也不拉满

    // ---------------------------------------------------------------- 数据
    private PcStore.State st;
    private final PcPlayer player = new PcPlayer();

    private final List<Track> lib = new ArrayList<>();
    private final List<Track> shown = new ArrayList<>();
    private final List<Track> queue = new ArrayList<>();
    private final List<PcStore.Sheet> sheets = new ArrayList<>();
    private long openSheetId = -1;
    private List<Track> sheetTracks = new ArrayList<>();

    private int fmtIdx = 0;
    private int modeIdx = 0;
    private File outDir;
    private byte[] cover;
    private File coverFile;

    // ---------------------------------------------------------------- 界面组件
    private final CardLayout cards = new CardLayout();
    private final JPanel pageHost = new JPanel(cards);
    private final JLabel pageTitle = new JLabel("曲库");
    private final JLabel pageSub = new JLabel("");
    private final JPanel headRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));

    private NavItem navLib, navOnline, navSheet, navQueue, navConv, navSet;
    private JLabel lbOutDir2;
    private JLabel lbNetDir;

    // 曲库
    private final JTextField etSearch = new JTextField();
    private final DefaultListModel<Track> libModel = new DefaultListModel<>();
    private final JList<Track> libList = new JList<>(libModel);
    private final JLabel lbLibCount = new JLabel("0 首");
    private Chip[] sortChips;
    private static final String[] SORT_NAMES = {"默认", "首字母", "修改时间", "文件大小", "时长", "歌手"};
    private int sortMode = 0;

    // 队列
    private final DefaultListModel<Track> queueModel = new DefaultListModel<>();
    private final JList<Track> queueList = new JList<>(queueModel);
    private Chip btnShuffle, btnRepeat;
    private JLabel lbConvStatus = new JLabel("空闲");
    private Chip[] eqChips;                 // 详情面板里的音效预设
    private JLabel lbShuffleBtn, lbRepeatBtn, lbEqBtn;   // 播放条上的模式键

    // 歌单
    private final DefaultListModel<PcStore.Sheet> sheetModel = new DefaultListModel<>();
    private final JList<PcStore.Sheet> sheetList = new JList<>(sheetModel);
    private final DefaultListModel<Track> sheetTrackModel = new DefaultListModel<>();
    private final JList<Track> sheetTrackList = new JList<>(sheetTrackModel);
    private final JPanel sheetListWrap = new JPanel(new BorderLayout());
    private final JLabel lbSheetTitle = new JLabel("我的歌单");
    private final JLabel lbSheetBack = new JLabel("‹ 返回");

    // 在线
    private final JTextArea etUrl = new JTextArea(3, 30);
    private final JLabel lbNetTitle = new JLabel("—");
    private final JLabel lbNetSite = new JLabel("—");
    private final JLabel lbNetDur = new JLabel("—");
    private final JLabel lbNetState = new JLabel("粘一条链接进来开始解析");
    private final Bar netBar = new Bar(ACCENT);
    private JButton btnParse, btnGrab;
    private Chip[] netFmtChips;
    private Chip[] netModeChips;
    private NetSource.Info netInfo;
    private volatile boolean netBusy = false;

    // 转换
    private final DefaultListModel<File> fileModel = new DefaultListModel<>();
    private final JList<File> fileList = new JList<>(fileModel);
    private final JTextField etName = new JTextField();
    private final JLabel lbOutDir = new JLabel("与源文件同目录");
    private final JLabel lbCover = new JLabel("未设置");
    private final JLabel lbFmtDesc = new JLabel();
    private final JLabel lbModeDesc = new JLabel();
    private final JProgressBarX convBar = new JProgressBarX(ACCENT);
    private final JTextArea logA = new JTextArea(5, 30);
    private Chip[] fmtChips;
    private Chip[] modeChips;
    private ToggleSwitch swDelete;
    private volatile boolean convBusy = false;
    private final JButton btnStart = new JButton("开始转换");
    private final JButton btnCancel = new JButton("取消");

    // 播放条
    private final Disc disc = new Disc();
    private final JLabel lbNowTitle = new JLabel("还没在放歌");
    private final JLabel lbNowArtist = new JLabel("从曲库挑一首");
    private final JLabel lbTime = new JLabel("00:00");
    private final JLabel lbPlay = new JLabel();
    private final SeekBar seek = new SeekBar();
    private final JLabel lbSleep = new JLabel("定时");
    private final JSlider vol = new JSlider(0, 100, 80);

    private JDialog nowDialog;
    private Disc bigDisc;
    private JLabel bdTitle, bdArtist, bdTime, bdPlay;
    private SeekBar bdSeek;
    private JLabel bdSleep;

    private Timer uiTick;

    // ================================================================ 入口

    public static void main(String[] args) {
        System.setProperty("sun.java2d.uiScale.enabled", "true");
        try {
            javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignore) {
        }
        javax.swing.UIManager.put("ToolTip.background", new Color(0x21374B));
        javax.swing.UIManager.put("ToolTip.foreground", new Color(0xC7D5E0));
        javax.swing.UIManager.put("ToolTip.font", new Font(FONT_UI, Font.PLAIN, 11));
        javax.swing.UIManager.put("OptionPane.background", new Color(0x1B2838));
        javax.swing.UIManager.put("Panel.background", new Color(0x1B2838));
        javax.swing.UIManager.put("OptionPane.messageForeground", new Color(0xC7D5E0));
        SwingUtilities.invokeLater(() -> new PcApp().setVisible(true));
    }

    // ================================================================ 构造

    public PcApp() {
        super("音乐盒 · 电脑版");
        st = PcStore.load();
        lib.addAll(st.lib);
        queue.addAll(st.queue);
        sheets.addAll(st.sheets);
        outDir = st.outDir == null || st.outDir.isEmpty() ? null : new File(st.outDir);
        if (outDir != null) refreshDirLabels();

        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) {
                saveState();
                player.shutdown();
                dispose();
                System.exit(0);
            }
        });

        getContentPane().setBackground(BG);
        setLayout(new BorderLayout());
        add(sidebar(), BorderLayout.WEST);

        JPanel right = new JPanel(new BorderLayout());
        right.setBackground(BG);
        right.add(header(), BorderLayout.NORTH);

        pageHost.setBackground(BG);
        pageHost.setOpaque(true);
        pageHost.add(buildLibPage(), "lib");
        pageHost.add(buildOnlinePage(), "online");
        pageHost.add(buildSheetsPage(), "sheets");
        pageHost.add(buildQueuePage(), "queue");
        pageHost.add(buildConvPage(), "conv");
        pageHost.add(buildSettingsPage(), "set");
        right.add(pageHost, BorderLayout.CENTER);
        right.add(playbar(), BorderLayout.SOUTH);
        add(right, BorderLayout.CENTER);

        player.setListener(new PcPlayer.Listener() {
            @Override public void onTrack(Track t, int i) {
                SwingUtilities.invokeLater(() -> {
                    lbNowTitle.setText(t == null ? "还没在放歌" : t.title);
                    lbNowArtist.setText(t == null ? "从曲库挑一首"
                            : (t.artist == null || t.artist.trim().isEmpty() ? "未知歌手" : t.artist));
                    lbTime.setText("00:00");
                    seek.setPct(0);
                    refreshNowDialog();
                    libList.repaint();
                    queueList.repaint();
                    sheetTrackList.repaint();
                });
            }

            @Override public void onState(boolean playing) {
                SwingUtilities.invokeLater(() -> {
                    lbPlay.setIcon(Icons.of(playing ? "pause" : "play", new Color(0x0F1A24), 14));
                    if (bdPlay != null) bdPlay.setIcon(Icons.of(playing ? "pause" : "play", new Color(0x0F1A24), 20));
                    disc.setSpin(playing);
                    if (bigDisc != null) bigDisc.setSpin(playing);
                });
            }

            @Override public void onProgress(long mus, long total) {
                SwingUtilities.invokeLater(() -> {
                    if (!seek.dragging()) {
                        seek.setPct(total <= 0 ? 0 : mus / (double) total);
                    }
                    lbTime.setText(fmtTime(mus / 1_000_000.0));
                    if (bdSeek != null) {
                        if (!bdSeek.dragging()) {
                            bdSeek.setPct(total <= 0 ? 0 : mus / (double) total);
                        }
                        bdTime.setText(fmtTime(mus / 1_000_000.0) + " / " + fmtTime(total / 1_000_000.0));
                    }
                });
            }

            @Override public void onError(String msg) {
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(PcApp.this, msg,
                        "播放失败", JOptionPane.WARNING_MESSAGE));
            }

            @Override public void onSleepStop() {
                SwingUtilities.invokeLater(() -> {
                    lbSleep.setText("定时");
                    if (bdSleep != null) bdSleep.setText("定时");
                    JOptionPane.showMessageDialog(PcApp.this, "定时到了，已经停止播放。",
                            "定时停止", JOptionPane.INFORMATION_MESSAGE);
                });
            }
        });

        player.setVolume(st.volume);
        player.setRepeat(st.repeat);
        player.setShuffle(st.shuffle);
        vol.setValue(Math.round(st.volume * 100));

        rebuildQueueModel(false);
        reloadSheets();
        applyFilter("");
        refreshChips();
        initGlass();
        showPage("lib");

        setMinimumSize(new Dimension(940, 640));
        setSize(1120, 780);
        setLocationRelativeTo(null);

        // 每秒刷一次定时倒计时
        uiTick = new Timer(250, e -> {
            long r = player.sleepRemainMs();
            String s = r < 0 ? "定时" : fmtTime(r / 1000.0);
            lbSleep.setText(r < 0 ? "定时" : s);
            if (bdSleep != null) bdSleep.setText(lbSleep.getText());
        });
        uiTick.start();

        if (lib.isEmpty()) {
            SwingUtilities.invokeLater(this::firstScan);
        }
    }

    // ================================================================ 左侧栏（手机四栏搬过来）

    private JComponent sidebar() {
        JPanel p = new JPanel();
        p.setBackground(SIDE);
        p.setPreferredSize(new Dimension(190, 0));
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(20, 12, 14, 12));

        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brand.setOpaque(false);
        brand.setAlignmentX(Component.LEFT_ALIGNMENT);
        brand.add(new RoundLabel("♪", ACCENT2, Color.WHITE, 34));
        JPanel bt = new JPanel();
        bt.setOpaque(false);
        bt.setLayout(new BoxLayout(bt, BoxLayout.Y_AXIS));
        JLabel nm = new JLabel("音乐盒");
        nm.setForeground(TEXT);
        nm.setFont(new Font(FONT_UI, Font.BOLD, 16));
        JLabel ver = new JLabel("电脑版 · 3.0");
        ver.setForeground(MUTED);
        ver.setFont(new Font(FONT_UI, Font.PLAIN, 10));
        bt.add(nm);
        bt.add(ver);
        brand.add(bt);
        p.add(brand);
        p.add(Box.createVerticalStrut(22));

        navLib = navItem("曲库", "♫");
        navSheet = navItem("歌单", "≡");
        navQueue = navItem("队列", "▤");
        p.add(navLib);
        p.add(Box.createVerticalStrut(4));
        p.add(navSheet);
        p.add(Box.createVerticalStrut(4));
        p.add(navQueue);

        p.add(Box.createVerticalStrut(20));
        p.add(sideSection("工具"));
        p.add(Box.createVerticalStrut(6));
        navOnline = navItem("在线解析", "☁");
        p.add(navOnline);
        p.add(Box.createVerticalStrut(4));
        navConv = navItem("转换音轨", "↻");
        p.add(navConv);

        p.add(Box.createVerticalStrut(18));
        p.add(sideSection("设置"));
        p.add(Box.createVerticalStrut(6));
        navSet = navItem("存储位置", "\u2699");
        p.add(navSet);

        p.add(Box.createVerticalGlue());

        NavItem help = navItem("使用说明", "?");
        help.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { showHelp(); }
        });
        p.add(help);
        p.add(Box.createVerticalStrut(8));

        JLabel tip = new JLabel("<html><body style='width:150px'>本地播放 · 不联网<br>"
                + "所有解码在本机完成</body></html>");
        tip.setForeground(new Color(0x5A6570));
        tip.setFont(new Font(FONT_UI, Font.PLAIN, 10));
        tip.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(tip);
        return p;
    }

    private NavItem navItem(String text, String icon) {
        NavItem n = new NavItem(text, icon, false);
        n.setAlignmentX(Component.LEFT_ALIGNMENT);
        n.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                switch (text) {
                    case "曲库": showPage("lib"); break;
                    case "在线": showPage("online"); break;
                    case "歌单": showPage("sheets"); break;
                    case "队列": showPage("queue"); break;
                    case "在线解析": showPage("online"); break;
                    case "转换音轨": showPage("conv"); break;
                    case "存储位置": showPage("set"); break;
                    default: break;
                }
            }
        });
        return n;
    }

    private JLabel sideSection(String s) {
        JLabel l = new JLabel(s);
        l.setForeground(new Color(0x70757A));
        l.setFont(new Font(FONT_UI, Font.BOLD, 10));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setBorder(new EmptyBorder(0, 8, 0, 0));
        return l;
    }

    // ================================================================ 顶部标题

    private JComponent header() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(BG);
        p.setBorder(new EmptyBorder(18, 22, 8, 22));

        JPanel box = new JPanel();
        box.setOpaque(false);
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        // 竖版：标题按手机那样靠左，内容也在下面居中的窄栏里
        pageTitle.setForeground(TEXT);
        pageTitle.setFont(new Font(FONT_UI, Font.BOLD, 20));
        pageSub.setForeground(DIM);
        pageSub.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        pageSub.setBorder(new EmptyBorder(4, 0, 0, 0));
        box.add(pageTitle);
        box.add(pageSub);
        p.add(box, BorderLayout.WEST);

        headRight.setOpaque(false);
        headRight.setBorder(new EmptyBorder(6, 0, 0, 0));

        JPanel tools = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        tools.setOpaque(false);
        tools.add(headRight);
        p.add(tools, BorderLayout.EAST);
        return p;
    }

    private void showPage(String key) {
        cards.show(pageHost, key);
        if (navLib != null) navLib.setActive("lib".equals(key));
        if (navOnline != null) navOnline.setActive("online".equals(key));
        if (navSheet != null) navSheet.setActive("sheets".equals(key));
        if (navQueue != null) navQueue.setActive("queue".equals(key));
        if (navConv != null) navConv.setActive("conv".equals(key));
        if (navSet != null) navSet.setActive("set".equals(key));
        headRight.removeAll();
        switch (key) {
            case "lib":
                pageTitle.setText("曲库");
                pageSub.setText("本机音乐全在这里 · 双击就放");
                headRight.add(smallButton("重新扫描", e -> rescan()));
                headRight.add(smallButton("＋ 文件夹", e -> addLibFolder()));
                break;
            case "online":
                pageTitle.setText("在线");
                pageSub.setText("贴一条链接，抓成音频存到本机");
                break;
            case "sheets":
                pageTitle.setText("歌单");
                pageSub.setText("自己攒的曲目列表");
                break;
            case "queue":
                pageTitle.setText("队列");
                pageSub.setText("接下来要放的歌都在这");
                break;
            case "conv":
                pageTitle.setText("转换音轨");
                pageSub.setText("视频/音频提取音轨 · 6 种格式 · 降噪与人声分离");
                headRight.add(smallButton("打开输出目录", e -> openOutDir()));
                break;
            case "set":
                pageTitle.setText("存储位置");
                pageSub.setText("自己指定文件存到哪个盘、哪个文件夹");
                headRight.add(smallButton("打开当前目录", e -> openOutDir()));
                refreshDirLabels();
                break;
            default:
                break;
        }
        headRight.revalidate();
        headRight.repaint();
        pageEnter();
        fadeContent();
    }

    // ---------------------------------------------------------------- 动效

    /** 切页时标题从灰渐亮到白、副标题轻微上滑 */
    private void pageEnter() {
        final Color from = new Color(0x6B7681);
        final int[] f = {0};
        Timer t = new Timer(16, null);
        t.addActionListener(e -> {
            f[0]++;
            float k = Math.min(1f, f[0] / 12f);
            float ease = 1 - (1 - k) * (1 - k);
            pageTitle.setForeground(mix(from, TEXT, ease));
            pageSub.setBorder(new EmptyBorder(4 + (int) ((1 - ease) * 9), 0, 0, 0));
            if (k >= 1f) {
                pageTitle.setForeground(TEXT);
                pageSub.setBorder(new EmptyBorder(4, 0, 0, 0));
                t.stop();
            }
        });
        t.start();
    }

    private static Color mix(Color a, Color b, float k) {
        return new Color(
                (int) (a.getRed() + (b.getRed() - a.getRed()) * k),
                (int) (a.getGreen() + (b.getGreen() - a.getGreen()) * k),
                (int) (a.getBlue() + (b.getBlue() - a.getBlue()) * k));
    }

    private float fadeAlpha = 0f;
    private JComponent glass;

    private void initGlass() {
        glass = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                if (fadeAlpha <= 0.001f) return;
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setComposite(AlphaComposite.SrcOver.derive(Math.min(1f, fadeAlpha)));
                g2.setColor(BG);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.dispose();
            }
        };
        glass.setOpaque(false);
        glass.setVisible(false);
        getRootPane().setGlassPane(glass);
    }

    /** 换页时内容整体淡入 */
    private void fadeContent() {
        if (glass == null) return;
        fadeAlpha = 1f;
        glass.setVisible(true);
        final int[] f = {0};
        Timer t = new Timer(16, null);
        t.addActionListener(e -> {
            f[0]++;
            float k = Math.min(1f, f[0] / 13f);
            fadeAlpha = 1f - k * k;
            glass.repaint();
            if (k >= 1f) {
                fadeAlpha = 0f;
                glass.repaint();
                glass.setVisible(false);
                t.stop();
            }
        });
        t.start();
    }

    /** 竖版内容容器：居中、宽度上限 CONTENT_MAX，和手机一屏的感觉一致 */
    private JComponent vertical(JComponent inner, boolean scroll) {
        JPanel center = new JPanel(new GridBagLayout());
        center.setBackground(BG);
        inner.setOpaque(false);

        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.gridy = 0;
        gc.fill = GridBagConstraints.BOTH;
        gc.weightx = 1;
        gc.weighty = 1;
        gc.insets = new Insets(0, 16, 8, 16);
        if (scroll) {
            JScrollPane sp = new JScrollPane(inner);
            sp.setBorder(null);
            sp.setOpaque(false);
            sp.getViewport().setOpaque(false);
            sp.getVerticalScrollBar().setUnitIncrement(18);
            sp.setMaximumSize(new Dimension(CONTENT_MAX, Integer.MAX_VALUE));
            sp.setPreferredSize(new Dimension(CONTENT_MAX, 400));
            center.add(sp, gc);
        } else {
            inner.setMaximumSize(new Dimension(CONTENT_MAX, Integer.MAX_VALUE));
            center.add(inner, gc);
        }
        return center;
    }

    // ================================================================ 曲库页

    private JComponent buildLibPage() {
        JPanel p = new JPanel();
        p.setBackground(BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(2, 0, 0, 0));

        // 搜索
        JPanel srow = new JPanel(new BorderLayout(8, 0));
        srow.setOpaque(false);
        srow.setAlignmentX(Component.LEFT_ALIGNMENT);
        srow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        etSearch.setOpaque(false);
        etSearch.setBorder(new EmptyBorder(6, 12, 6, 12));
        etSearch.setForeground(TEXT);
        etSearch.setCaretColor(TEXT);
        etSearch.setFont(new Font(FONT_UI, Font.PLAIN, 13));
        etSearch.putClientProperty("JTextField.placeholderText", "搜歌名 / 歌手 / 专辑");
        JPanel sw = roundPanel(PANEL, 12);
        sw.setBorder(new EmptyBorder(2, 4, 2, 4));
        sw.add(etSearch, BorderLayout.CENTER);
        srow.add(sw, BorderLayout.CENTER);
        lbLibCount.setForeground(MUTED);
        lbLibCount.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        lbLibCount.setBorder(new EmptyBorder(0, 8, 0, 2));
        srow.add(lbLibCount, BorderLayout.EAST);
        p.add(srow);
        p.add(Box.createVerticalStrut(8));

        etSearch.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { applyFilter(etSearch.getText()); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { applyFilter(etSearch.getText()); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { applyFilter(etSearch.getText()); }
        });

        // 排序 chips
        JPanel sortRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        sortRow.setOpaque(false);
        sortRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        sortChips = new Chip[SORT_NAMES.length];
        for (int i = 0; i < SORT_NAMES.length; i++) {
            final int idx = i;
            Chip c = new Chip(SORT_NAMES[i], 11);
            c.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    sortMode = idx;
                    refreshChips();
                    applyFilter(etSearch.getText());
                }
            });
            sortChips[i] = c;
            sortRow.add(c);
        }
        JScrollPane sortSp = new JScrollPane(sortRow, JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sortSp.setBorder(null);
        sortSp.setOpaque(false);
        sortSp.getViewport().setOpaque(false);
        sortSp.setAlignmentX(Component.LEFT_ALIGNMENT);
        sortSp.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        sortSp.setPreferredSize(new Dimension(200, 30));
        p.add(sortSp);
        p.add(Box.createVerticalStrut(6));

        // 列表
        libList.setBackground(BG);
        libList.setCellRenderer(new TrackRenderer(TrackRenderer.LIB));
        libList.setFixedCellHeight(56);
        libList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        libList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int i = libList.locationToIndex(e.getPoint());
                if (i < 0 || i >= shown.size()) return;
                if (SwingUtilities.isRightMouseButton(e) || e.isPopupTrigger() || e.isMetaDown()) {
                    libMenu(shown.get(i), e.getX(), e.getY());
                    return;
                }
                // 单击即播（双击的第二下不再重复触发）
                if (e.getClickCount() == 1) {
                    playFromLib(shown.get(i));
                }
            }
        });
        JScrollPane sp = new JScrollPane(libList);
        sp.setBorder(null);
        sp.setBackground(BG);
        sp.getViewport().setBackground(BG);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(sp);

        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setBackground(BG);
        wrap.setBorder(new EmptyBorder(0, 14, 0, 14));
        wrap.add(p, BorderLayout.CENTER);

        JPanel outer = new JPanel(new GridBagLayout());
        outer.setBackground(BG);
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0; gc.gridy = 0;
        gc.fill = GridBagConstraints.BOTH;
        gc.weightx = 1; gc.weighty = 1;
        gc.insets = new Insets(0, 0, 0, 0);
        wrap.setMaximumSize(new Dimension(CONTENT_MAX, Integer.MAX_VALUE));
        wrap.setPreferredSize(new Dimension(CONTENT_MAX, 500));
        outer.add(wrap, gc);
        return outer;
    }

    private void playFromLib(Track t) {
        List<Track> list = new ArrayList<>(shown.isEmpty() ? lib : shown);
        int idx = list.indexOf(t);
        if (idx >= 0) player.playList(list, idx);
        syncQueueFromPlayer();
    }

    private void libMenu(Track t, int x, int y) {
        JPopupMenu m = darkMenu();
        JMenuItem play = item("播放");
        play.addActionListener(e -> playFromLib(t));
        m.add(play);
        JMenuItem nextUp = item("下一首播放");
        nextUp.addActionListener(e -> player.insertNext(t));
        m.add(nextUp);
        JMenuItem addQ = item("加入队列");
        addQ.addActionListener(e -> {
            player.enqueue(t);
            syncQueueFromPlayer();
        });
        m.add(addQ);
        JMenuItem addS = item("加入歌单…");
        addS.addActionListener(e -> pickSheetFor(t));
        m.add(addS);
        m.addSeparator();
        JMenuItem locate = item("在文件夹中显示");
        locate.addActionListener(e -> {
            try {
                new ProcessBuilder("explorer", "/select,", t.path).start();
            } catch (Exception ignore) {
            }
        });
        m.add(locate);
        JMenuItem rm = item("从曲库移除（不删文件）");
        rm.addActionListener(e -> {
            lib.remove(t);
            applyFilter(etSearch.getText());
            saveState();
        });
        m.add(rm);
        JMenuItem hardDel = item("删除文件（连磁盘一起删）…");
        hardDel.addActionListener(e -> hardDelete(t));
        m.add(hardDel);
        m.show(libList, x, y);
    }

    /**
     * 把这个音频文件从磁盘真删掉，同时从曲库和队列里摘掉。
     * 主要清理「在线解析 / 本地转换」生成的文件，删了找不回来。
     */
    private void hardDelete(Track t) {
        if (t == null || t.path == null || t.path.isEmpty()) {
            JOptionPane.showMessageDialog(this, "这条没有本地文件", "删除", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (t.path.startsWith("http") || t.path.startsWith("rtmp")) {
            JOptionPane.showMessageDialog(this, "这是在线链接，不是本地文件，删不了", "删除",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        int r = JOptionPane.showConfirmDialog(this,
                "<html>把本机上这个音频文件真删掉？<br><br><b>" + t.title + "</b><br>"
                        + t.path + "<br><br>删了就找不回来。</html>",
                "删除文件", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (r != JOptionPane.OK_OPTION) return;

        File f = new File(t.path);
        // 正在播这首就得先停，否则 Windows 上文件被占用删不掉
        Track cur = player.current();
        if (cur != null && cur.path != null && cur.path.equals(t.path)) {
            player.stop();
        }
        boolean ok = f.exists() && f.delete();
        if (!ok) {
            JOptionPane.showMessageDialog(this,
                    "没删掉：文件可能正被别的程序占用，或者没有权限。\n" + t.path,
                    "删除失败", JOptionPane.WARNING_MESSAGE);
            return;
        }
        // 曲库
        for (int i = lib.size() - 1; i >= 0; i--) {
            if (lib.get(i).key().equals(t.key())) lib.remove(i);
        }
        applyFilter(etSearch.getText());
        // 队列
        List<Track> q = new ArrayList<>(player.queue());
        for (int i = q.size() - 1; i >= 0; i--) {
            if (q.get(i).key().equals(t.key())) player.removeAt(i);
        }
        syncQueueFromPlayer();
        saveState();
        log("已删除文件：" + f.getName());
    }

    // ================================================================ 在线页

    private JComponent buildOnlinePage() {
        JPanel p = new JPanel();
        p.setBackground(BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        p.add(card(tipCard()));
        p.add(Box.createVerticalStrut(10));

        // 链接输入
        JPanel inCard = newCard();
        inCard.setLayout(new BoxLayout(inCard, BoxLayout.Y_AXIS));
        inCard.add(sectionTitle("粘贴链接"));
        inCard.add(Box.createVerticalStrut(6));
        JLabel h = hint("B站 / 快手 / 小红书 / 直链。整段分享文字直接粘也行。");
        inCard.add(h);
        inCard.add(Box.createVerticalStrut(8));

        etUrl.setLineWrap(true);
        etUrl.setWrapStyleWord(true);
        etUrl.setBackground(PANEL);
        etUrl.setForeground(TEXT);
        etUrl.setCaretColor(TEXT);
        etUrl.setFont(new Font(FONT_UI, Font.PLAIN, 13));
        etUrl.setBorder(new EmptyBorder(8, 10, 8, 10));
        JScrollPane usp = new JScrollPane(etUrl);
        usp.setBorder(new RoundedBorder(new Color(0x2A475E), 10));
        usp.getViewport().setBackground(PANEL);
        usp.setMaximumSize(new Dimension(Integer.MAX_VALUE, 76));
        usp.setPreferredSize(new Dimension(300, 76));
        usp.setAlignmentX(Component.LEFT_ALIGNMENT);
        inCard.add(usp);
        inCard.add(Box.createVerticalStrut(8));

        JPanel brow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        brow.setOpaque(false);
        brow.setAlignmentX(Component.LEFT_ALIGNMENT);
        brow.add(smallButton("粘贴剪贴板", e -> pasteClip()));
        brow.add(smallButton("清空", e -> {
            etUrl.setText("");
            netInfo = null;
            lbNetTitle.setText("—");
            lbNetSite.setText("—");
            lbNetDur.setText("—");
            lbNetState.setText("粘一条链接进来开始解析");
            if (btnGrab != null) btnGrab.setEnabled(false);
        }));
        btnParse = smallButton("解析", e -> doParse());
        brow.add(btnParse);
        inCard.add(brow);
        inCard.add(Box.createVerticalStrut(6));
        lbNetDir = new JLabel("保存到：" + (outDir == null ? "与源文件同目录" : outDir.getAbsolutePath()));
        lbNetDir.setForeground(MUTED);
        lbNetDir.setFont(new Font(FONT_UI, Font.PLAIN, 10));
        lbNetDir.setAlignmentX(Component.LEFT_ALIGNMENT);
        lbNetDir.setCursor(new Cursor(Cursor.HAND_CURSOR));
        lbNetDir.setToolTipText("点这里改保存位置");
        lbNetDir.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { pickOutDir(); }
        });
        inCard.add(lbNetDir);
        p.add(card(inCard));
        p.add(Box.createVerticalStrut(10));

        // 结果卡
        JPanel res = newCard();
        res.setLayout(new BoxLayout(res, BoxLayout.Y_AXIS));
        res.add(sectionTitle("解析结果"));
        res.add(Box.createVerticalStrut(8));
        lbNetTitle.setForeground(TEXT);
        lbNetTitle.setFont(new Font(FONT_UI, Font.BOLD, 13));
        lbNetTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        res.add(lbNetTitle);
        res.add(Box.createVerticalStrut(6));
        JPanel meta = new JPanel(new FlowLayout(FlowLayout.LEFT, 18, 0));
        meta.setOpaque(false);
        meta.setAlignmentX(Component.LEFT_ALIGNMENT);
        meta.add(kv("站点", lbNetSite));
        meta.add(kv("时长", lbNetDur));
        res.add(meta);
        res.add(Box.createVerticalStrut(10));

        netBar.setAlignmentX(Component.LEFT_ALIGNMENT);
        netBar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 8));
        netBar.setPreferredSize(new Dimension(200, 8));
        res.add(netBar);
        res.add(Box.createVerticalStrut(6));
        lbNetState.setForeground(DIM);
        lbNetState.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        lbNetState.setAlignmentX(Component.LEFT_ALIGNMENT);
        res.add(lbNetState);
        res.add(Box.createVerticalStrut(10));

        // 格式与处理方式（和转换页共用同一份设置）
        res.add(sectionLabel("输出格式"));
        res.add(Box.createVerticalStrut(4));
        netFmtChips = new Chip[PcConverter.FORMAT_LABEL.length];
        JPanel fr = new JPanel(new GridLayout(1, netFmtChips.length, 4, 0));
        fr.setOpaque(false);
        fr.setAlignmentX(Component.LEFT_ALIGNMENT);
        fr.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        for (int i = 0; i < netFmtChips.length; i++) {
            final int idx = i;
            Chip c = new Chip(PcConverter.FORMAT_LABEL[i], 10);
            c.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    fmtIdx = idx;
                    refreshChips();
                }
            });
            netFmtChips[i] = c;
            fr.add(c);
        }
        res.add(fr);
        res.add(Box.createVerticalStrut(8));

        res.add(sectionLabel("处理方式"));
        res.add(Box.createVerticalStrut(4));
        netModeChips = new Chip[PcConverter.MODE_NAME.length];
        JPanel mr = new JPanel(new GridLayout(1, netModeChips.length, 4, 0));
        mr.setOpaque(false);
        mr.setAlignmentX(Component.LEFT_ALIGNMENT);
        mr.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        for (int i = 0; i < netModeChips.length; i++) {
            final int idx = i;
            Chip c = new Chip(PcConverter.MODE_NAME[i], 10);
            c.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    modeIdx = idx;
                    refreshChips();
                }
            });
            netModeChips[i] = c;
            mr.add(c);
        }
        res.add(mr);
        res.add(Box.createVerticalStrut(10));

        btnGrab = smallButton("下载并转成音频", e -> doGrab());
        btnGrab.setEnabled(false);
        btnGrab.setPreferredSize(new Dimension(200, 34));
        btnGrab.setAlignmentX(Component.LEFT_ALIGNMENT);
        res.add(btnGrab);
        p.add(card(res));

        return vertical(p, true);
    }

    private JComponent tipCard() {
        JPanel c = newCard();
        c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
        c.add(sectionTitle("在线子库"));
        c.add(Box.createVerticalStrut(6));
        JLabel d = new JLabel("<html><body style='width:540px'>"
                + "贴一条链接，自动把里面的音轨抓下来存到本机，并加入播放队列。<br><br>"
                + "能认：<br>"
                + "· B站：视频页 / 各种短链（b23.tv、bili2233.cn）/ 裸 BV 号 / av 号 / 多P<br>"
                + "· 快手：分享短链 / short-video 链接<br>"
                + "· 小红书：xhslink 短链 / explore 链接（仅视频笔记，要 Cookie）<br>"
                + "· 通用：mp3 / m4a / mp4 / m3u8 等直链<br><br>"
                + "视频号和 YouTube 见手机版说明（视频号需要第二台设备扫码，YouTube 需要梯子）。"
                + "</body></html>");
        d.setForeground(DIM);
        d.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        d.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.add(d);
        return c;
    }

    // ================================================================ 歌单页

    private JComponent buildSheetsPage() {
        JPanel p = new JPanel();
        p.setBackground(BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        JPanel head = new JPanel(new BorderLayout(8, 0));
        head.setOpaque(false);
        head.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        lbSheetTitle.setForeground(TEXT);
        lbSheetTitle.setFont(new Font(FONT_UI, Font.BOLD, 15));
        lbSheetBack.setForeground(DIM);
        lbSheetBack.setFont(new Font(FONT_UI, Font.PLAIN, 12));
        lbSheetBack.setBorder(new EmptyBorder(2, 0, 2, 10));
        lbSheetBack.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        lbSheetBack.setVisible(false);
        lbSheetBack.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { backToSheets(); }
        });
        JButton add = smallButton("＋ 新建", e -> {
            if (openSheetId >= 0) renameSheet(openSheetId);
            else newSheet();
        });
        JPanel hl = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        hl.setOpaque(false);
        hl.add(lbSheetBack);
        head.add(lbSheetTitle, BorderLayout.WEST);
        head.add(hl, BorderLayout.CENTER);
        head.add(add, BorderLayout.EAST);
        p.add(head);
        p.add(Box.createVerticalStrut(6));

        sheetList.setBackground(BG);
        sheetList.setCellRenderer(new SheetRenderer());
        sheetList.setFixedCellHeight(52);
        sheetList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int i = sheetList.locationToIndex(e.getPoint());
                if (i < 0 || i >= sheetModel.size()) return;
                if (SwingUtilities.isRightMouseButton(e) || e.isPopupTrigger() || e.isMetaDown()) {
                    sheetMenu(sheetModel.get(i), e.getX(), e.getY());
                } else if (e.getClickCount() == 1) {
                    openSheet(sheetModel.get(i).id);
                }
            }
        });

        sheetTrackList.setBackground(BG);
        sheetTrackList.setCellRenderer(new TrackRenderer(TrackRenderer.SHEET));
        sheetTrackList.setFixedCellHeight(56);
        sheetTrackList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int i = sheetTrackList.locationToIndex(e.getPoint());
                if (i < 0 || i >= sheetTrackModel.size()) return;
                Track t = sheetTrackModel.get(i);
                if (SwingUtilities.isRightMouseButton(e) || e.isPopupTrigger() || e.isMetaDown()) {
                    sheetTrackMenu(t, e.getX(), e.getY());
                } else if (e.getClickCount() == 1) {
                    List<Track> list = new ArrayList<>(sheetTracks);
                    player.playList(list, list.indexOf(t));
                    syncQueueFromPlayer();
                }
            }
        });

        JScrollPane lsp = new JScrollPane(sheetList);
        lsp.setBorder(null);
        lsp.setBackground(BG);
        lsp.getViewport().setBackground(BG);
        lsp.getVerticalScrollBar().setUnitIncrement(16);

        JScrollPane tsp = new JScrollPane(sheetTrackList);
        tsp.setBorder(null);
        tsp.setBackground(BG);
        tsp.getViewport().setBackground(BG);
        tsp.getVerticalScrollBar().setUnitIncrement(16);

        sheetListWrap.setOpaque(false);
        sheetListWrap.add(lsp, BorderLayout.CENTER);
        sheetListWrap.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel tspWrap = new JPanel(new BorderLayout());
        tspWrap.setOpaque(false);
        tspWrap.add(tsp, BorderLayout.CENTER);
        tspWrap.setVisible(false);
        final JPanel tracksWrap = tspWrap;

        // 两个视图叠一层，切歌单时换显示（只做一个钩子）
        JPanel stack = new JPanel(new CardLayout());
        stack.setOpaque(false);
        stack.setAlignmentX(Component.LEFT_ALIGNMENT);
        stack.add(sheetListWrap, "list");
        stack.add(tracksWrap, "tracks");
        this.sheetStack = stack;

        p.add(stack);

        JPanel outer = new JPanel(new GridBagLayout());
        outer.setBackground(BG);
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0; gc.gridy = 0;
        gc.fill = GridBagConstraints.BOTH;
        gc.weightx = 1; gc.weighty = 1;
        JPanel bw = new JPanel(new BorderLayout());
        bw.setBackground(BG);
        bw.setBorder(new EmptyBorder(0, 14, 8, 14));
        bw.add(p, BorderLayout.CENTER);
        bw.setMaximumSize(new Dimension(CONTENT_MAX, Integer.MAX_VALUE));
        bw.setPreferredSize(new Dimension(CONTENT_MAX, 500));
        outer.add(bw, gc);
        return outer;
    }

    private JPanel sheetStack;

    // ================================================================ 队列页

    private JComponent buildQueuePage() {
        JPanel p = new JPanel();
        p.setBackground(BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        JPanel bar = new JPanel(new GridLayout(1, 4, 6, 0));
        bar.setOpaque(false);
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        btnShuffle = new Chip("随机 关", 11);
        btnRepeat = new Chip("列表循环", 11);
        Chip save = new Chip("存为歌单", 11);
        Chip clr = new Chip("清空", 11);
        btnShuffle.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                boolean on = !player.shuffleOn();
                player.setShuffle(on);
                btnShuffle.setText(on ? "随机 开" : "随机 关");
                refreshChips();
            }
        });
        btnRepeat.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                player.setRepeat((player.repeatMode() + 1) % 3);
                btnRepeat.setText(repeatName(player.repeatMode()));
                refreshChips();
            }
        });
        save.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { saveQueueToSheet(); }
        });
        clr.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (queueModel.isEmpty()) return;
                if (JOptionPane.showConfirmDialog(PcApp.this, "把队列清空？", "清空队列",
                        JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                    player.clear();
                    syncQueueFromPlayer();
                }
            }
        });
        bar.add(btnShuffle);
        bar.add(btnRepeat);
        bar.add(save);
        bar.add(clr);
        p.add(bar);
        p.add(Box.createVerticalStrut(8));

        queueList.setBackground(BG);
        queueList.setCellRenderer(new TrackRenderer(TrackRenderer.QUEUE));
        queueList.setFixedCellHeight(56);
        queueList.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int i = queueList.locationToIndex(e.getPoint());
                if (i < 0 || i >= queueModel.size()) return;
                if (SwingUtilities.isRightMouseButton(e) || e.isPopupTrigger() || e.isMetaDown()) {
                    queueMenu(i, e.getX(), e.getY());
                } else if (e.getClickCount() == 1) {
                    player.playAt(i);
                }
            }
        });
        JScrollPane sp = new JScrollPane(queueList);
        sp.setBorder(null);
        sp.setBackground(BG);
        sp.getViewport().setBackground(BG);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        sp.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(sp);

        JPanel outer = new JPanel(new GridBagLayout());
        outer.setBackground(BG);
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = 0; gc.gridy = 0;
        gc.fill = GridBagConstraints.BOTH;
        gc.weightx = 1; gc.weighty = 1;
        JPanel bw = new JPanel(new BorderLayout());
        bw.setBackground(BG);
        bw.setBorder(new EmptyBorder(0, 14, 8, 14));
        bw.add(p, BorderLayout.CENTER);
        bw.setMaximumSize(new Dimension(CONTENT_MAX, Integer.MAX_VALUE));
        bw.setPreferredSize(new Dimension(CONTENT_MAX, 500));
        outer.add(bw, gc);
        return outer;
    }

    private void queueMenu(int pos, int x, int y) {
        JPopupMenu m = darkMenu();
        JMenuItem play = item("播放");
        play.addActionListener(e -> player.playAt(pos));
        m.add(play);
        JMenuItem rm = item("从队列移除");
        rm.addActionListener(e -> {
            player.removeAt(pos);
            syncQueueFromPlayer();
        });
        m.add(rm);
        JMenuItem hardDel = item("删除文件（连磁盘一起删）…");
        final Track qt = (pos >= 0 && pos < player.queue().size()) ? player.queue().get(pos) : null;
        hardDel.addActionListener(e -> hardDelete(qt));
        m.add(hardDel);
        m.show(queueList, x, y);
    }

    // ================================================================ 转换页

    // ================================================================ 存储位置页

    private JComponent buildSettingsPage() {
        JPanel p = new JPanel();
        p.setBackground(BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        JPanel c1 = newCard();
        c1.setLayout(new BoxLayout(c1, BoxLayout.Y_AXIS));
        c1.add(sectionTitle("自定义存储位置"));
        c1.add(Box.createVerticalStrut(6));
        c1.add(hint("转出来的音频、在线解析下载的文件，都存到这个文件夹。"));
        c1.add(Box.createVerticalStrut(10));

        lbOutDir2 = new JLabel(outDir == null ? "与源文件同目录" : outDir.getAbsolutePath());
        lbOutDir2.setForeground(TEXT);
        lbOutDir2.setFont(new Font(FONT_UI, Font.PLAIN, 12));
        c1.add(rowLine(lbOutDir2,
                smallButton("选择文件夹…", e -> pickOutDir()),
                smallButton("用默认", e -> clearOutDir()),
                smallButton("打开", e -> openOutDir())));
        c1.add(Box.createVerticalStrut(10));
        c1.add(hint("选一次就会记住，下次打开程序还是这个目录。"));
        p.add(card(c1));
        p.add(Box.createVerticalStrut(10));

        JPanel c2 = newCard();
        c2.setLayout(new BoxLayout(c2, BoxLayout.Y_AXIS));
        c2.add(sectionTitle("说明"));
        c2.add(Box.createVerticalStrut(6));
        c2.add(hint("格式、降噪、封面、转完删源这些，在「转换音轨」和「在线解析」页里各自设置。"));
        p.add(card(c2));

        return vertical(p, true);
    }

    private void refreshDirLabels() {
        String v = outDir == null ? "与源文件同目录" : outDir.getAbsolutePath();
        if (lbOutDir != null) lbOutDir.setText(v);
        if (lbOutDir2 != null) lbOutDir2.setText(v);
        if (lbNetDir != null) lbNetDir.setText("保存到：" + v);
    }

    private void clearOutDir() {
        outDir = null;
        st.outDir = "";
        saveState();
        refreshDirLabels();
        log("输出目录改回：与源文件同目录");
    }

    private JComponent buildConvPage() {
        JPanel p = new JPanel();
        p.setBackground(BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));

        // 文件卡
        JPanel fc = newCard();
        fc.setLayout(new BoxLayout(fc, BoxLayout.Y_AXIS));
        fc.add(sectionTitle("待处理文件"));
        fc.add(Box.createVerticalStrut(4));
        fc.add(hint("把视频或音频拖到窗口里也行"));
        fc.add(Box.createVerticalStrut(8));

        fileList.setBackground(PANEL);
        fileList.setForeground(TEXT);
        fileList.setFont(new Font(FONT_UI, Font.PLAIN, 12));
        fileList.setFixedCellHeight(26);
        fileList.setCellRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> l, Object v, int i,
                                                                    boolean sel, boolean focus) {
                JLabel lb = (JLabel) super.getListCellRendererComponent(l, v, i, sel, focus);
                lb.setBackground(sel ? CARD_HI : PANEL);
                lb.setForeground(TEXT);
                lb.setOpaque(true);
                if (v instanceof File) {
                    File f = (File) v;
                    lb.setText("  " + f.getName());
                    lb.setToolTipText(f.getAbsolutePath());
                }
                lb.setBorder(new EmptyBorder(3, 8, 3, 8));
                return lb;
            }
        });
        JScrollPane fsp = new JScrollPane(fileList);
        fsp.setBorder(new RoundedBorder(new Color(0x2A475E), 10));
        fsp.getViewport().setBackground(PANEL);
        fsp.setPreferredSize(new Dimension(300, 130));
        fsp.setMaximumSize(new Dimension(Integer.MAX_VALUE, 160));
        fsp.setAlignmentX(Component.LEFT_ALIGNMENT);
        fc.add(fsp);
        fc.add(Box.createVerticalStrut(8));
        JPanel frow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        frow.setOpaque(false);
        frow.setAlignmentX(Component.LEFT_ALIGNMENT);
        frow.add(smallButton("＋ 添加文件", e -> pickFiles()));
        frow.add(smallButton("移除选中", e -> {
            for (File f : fileList.getSelectedValuesList()) fileModel.removeElement(f);
        }));
        frow.add(smallButton("清空", e -> fileModel.clear()));
        fc.add(frow);
        p.add(card(fc));
        p.add(Box.createVerticalStrut(10));

        // 设置卡
        JPanel sc = newCard();
        sc.setLayout(new BoxLayout(sc, BoxLayout.Y_AXIS));
        sc.add(sectionTitle("转换设置"));
        sc.add(Box.createVerticalStrut(8));

        sc.add(sectionLabel("处理方式"));
        sc.add(Box.createVerticalStrut(4));
        modeChips = new Chip[PcConverter.MODE_NAME.length];
        JPanel mr = new JPanel(new GridLayout(1, modeChips.length, 4, 0));
        mr.setOpaque(false);
        mr.setAlignmentX(Component.LEFT_ALIGNMENT);
        mr.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        for (int i = 0; i < modeChips.length; i++) {
            final int idx = i;
            Chip c = new Chip(PcConverter.MODE_NAME[i], 10);
            c.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    modeIdx = idx;
                    refreshChips();
                }
            });
            modeChips[i] = c;
            mr.add(c);
        }
        sc.add(mr);
        sc.add(Box.createVerticalStrut(4));
        lbModeDesc.setForeground(MUTED);
        lbModeDesc.setFont(new Font(FONT_UI, Font.PLAIN, 10));
        lbModeDesc.setAlignmentX(Component.LEFT_ALIGNMENT);
        sc.add(lbModeDesc);
        sc.add(Box.createVerticalStrut(10));

        sc.add(sectionLabel("输出格式"));
        sc.add(Box.createVerticalStrut(4));
        fmtChips = new Chip[PcConverter.FORMAT_LABEL.length];
        JPanel fr = new JPanel(new GridLayout(1, fmtChips.length, 4, 0));
        fr.setOpaque(false);
        fr.setAlignmentX(Component.LEFT_ALIGNMENT);
        fr.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        for (int i = 0; i < fmtChips.length; i++) {
            final int idx = i;
            Chip c = new Chip(PcConverter.FORMAT_LABEL[i], 10);
            c.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    fmtIdx = idx;
                    refreshChips();
                }
            });
            fmtChips[i] = c;
            fr.add(c);
        }
        sc.add(fr);
        sc.add(Box.createVerticalStrut(4));
        lbFmtDesc.setForeground(MUTED);
        lbFmtDesc.setFont(new Font(FONT_UI, Font.PLAIN, 10));
        lbFmtDesc.setAlignmentX(Component.LEFT_ALIGNMENT);
        sc.add(lbFmtDesc);
        sc.add(Box.createVerticalStrut(10));

        sc.add(sectionLabel("输出文件名"));
        sc.add(Box.createVerticalStrut(4));
        etName.setOpaque(false);
        etName.setBorder(new EmptyBorder(6, 10, 6, 10));
        etName.setForeground(TEXT);
        etName.setCaretColor(TEXT);
        etName.setFont(new Font(FONT_UI, Font.PLAIN, 12));
        etName.setToolTipText("留空 = 跟源文件同名；多个文件会自动加 -1 -2");
        JPanel nw = roundPanel(PANEL, 10);
        nw.add(etName, BorderLayout.CENTER);
        nw.setAlignmentX(Component.LEFT_ALIGNMENT);
        nw.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        sc.add(nw);
        sc.add(Box.createVerticalStrut(10));

        sc.add(sectionLabel("保存目录"));
        sc.add(Box.createVerticalStrut(4));
        sc.add(rowLine(lbOutDir, smallButton("选择…", e -> pickOutDir()),
                smallButton("默认", e -> {
                    outDir = null;
                    lbOutDir.setText("与源文件同目录");
                })));
        sc.add(Box.createVerticalStrut(8));
        sc.add(sectionLabel("封面（只对 MP3 生效）"));
        sc.add(Box.createVerticalStrut(4));
        sc.add(rowLine(lbCover, smallButton("选图…", e -> pickCover()),
                smallButton("清除", e -> {
                    cover = null;
                    lbCover.setText("未设置");
                })));
        sc.add(Box.createVerticalStrut(10));

        JPanel delRow = new JPanel(new BorderLayout(8, 0));
        delRow.setOpaque(false);
        delRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        delRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        JLabel dl = new JLabel("转完删掉源视频");
        dl.setForeground(TEXT);
        dl.setFont(new Font(FONT_UI, Font.PLAIN, 12));
        swDelete = new ToggleSwitch();
        delRow.add(dl, BorderLayout.WEST);
        delRow.add(swDelete, BorderLayout.EAST);
        sc.add(delRow);
        sc.add(Box.createVerticalStrut(12));

        JPanel run = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        run.setOpaque(false);
        run.setAlignmentX(Component.LEFT_ALIGNMENT);
        stylePrimary(btnStart);
        btnStart.addActionListener(e -> startAll());
        styleGhost(btnCancel);
        btnCancel.setEnabled(false);
        btnCancel.addActionListener(e -> {
            PcConverter.requestCancel();
            log("已请求取消…");
        });
        run.add(btnStart);
        run.add(btnCancel);
        sc.add(run);
        p.add(card(sc));
        p.add(Box.createVerticalStrut(10));

        // 进度 + 日志
        JPanel pc = newCard();
        pc.setLayout(new BoxLayout(pc, BoxLayout.Y_AXIS));
        convBar.setAlignmentX(Component.LEFT_ALIGNMENT);
        convBar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 14));
        convBar.setPreferredSize(new Dimension(200, 14));
        pc.add(convBar);
        pc.add(Box.createVerticalStrut(8));
        lbConvStatus.setForeground(MUTED);
        lbConvStatus.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        lbConvStatus.setAlignmentX(Component.LEFT_ALIGNMENT);
        pc.add(lbConvStatus);
        p.add(card(pc));

        return vertical(p, true);
    }

    // ================================================================ 播放条

    private JComponent playbar() {
        JPanel outer = new JPanel(new BorderLayout(0, 5)) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                java.awt.GradientPaint gp = new java.awt.GradientPaint(0, 0, CARD_HI,
                        0, getHeight(), new Color(0x172230));
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(new Color(0x2A475E));
                g2.drawLine(0, 0, getWidth(), 0);
                g2.dispose();
            }
        };
        outer.setOpaque(false);
        outer.setBorder(new EmptyBorder(6, 16, 10, 16));

        seek.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel sWrap = new JPanel(new BorderLayout());
        sWrap.setOpaque(false);
        sWrap.add(seek, BorderLayout.CENTER);
        sWrap.setBorder(new EmptyBorder(0, 0, 2, 0));
        outer.add(sWrap, BorderLayout.NORTH);

        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);

        // 左：唱片 + 标题
        JPanel left = new JPanel(new BorderLayout(10, 0));
        left.setOpaque(false);
        disc.setPreferredSize(new Dimension(44, 44));
        disc.setMinimumSize(new Dimension(44, 44));
        disc.setMaximumSize(new Dimension(44, 44));
        left.add(disc, BorderLayout.WEST);

        JPanel tbox = new JPanel();
        tbox.setOpaque(false);
        tbox.setLayout(new BoxLayout(tbox, BoxLayout.Y_AXIS));
        lbNowTitle.setForeground(TEXT);
        lbNowTitle.setFont(new Font(FONT_UI, Font.BOLD, 13));
        lbNowArtist.setForeground(DIM);
        lbNowArtist.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        tbox.add(Box.createVerticalGlue());
        tbox.add(lbNowTitle);
        tbox.add(lbNowArtist);
        tbox.add(Box.createVerticalGlue());
        left.add(tbox, BorderLayout.CENTER);
        MouseAdapter openNow = new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { openNowDialog(); }
        };
        disc.addMouseListener(openNow);
        tbox.addMouseListener(openNow);
        lbNowTitle.addMouseListener(openNow);
        lbNowArtist.addMouseListener(openNow);
        left.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        row.add(left, BorderLayout.CENTER);

        // 右：时间 + 控制 + 音量 + 定时
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        right.setOpaque(false);
        lbTime.setForeground(DIM);
        lbTime.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        right.add(lbTime);
        right.add(ctrl("◀◀", e -> player.prev()));
        stylePlay(lbPlay);
        lbPlay.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (player.current() == null && !queue.isEmpty()) player.playAt(0);
                else player.toggle();
            }
        });
        right.add(lbPlay);
        right.add(ctrl("▶▶", e -> player.next()));

        lbShuffleBtn = modeBtn("shuffle", "随机播放", () -> {
            player.setShuffle(!player.shuffleOn());
            paintModeBtns();
        });
        right.add(lbShuffleBtn);
        lbRepeatBtn = modeBtn("repeat", "循环模式：点一下切换", () -> {
            player.setRepeat((player.repeatMode() + 1) % 3);
            paintModeBtns();
        });
        right.add(lbRepeatBtn);
        lbEqBtn = modeBtn("eq", "音效预设", () ->
                eqMenu(lbEqBtn, lbEqBtn.getWidth() / 2, -8));
        right.add(lbEqBtn);

        JLabel volIcon = new JLabel();
        volIcon.setIcon(Icons.of("volume", DIM, 15));
        volIcon.setToolTipText("音量");
        right.add(volIcon);
        vol.setOpaque(false);
        vol.setPreferredSize(new Dimension(76, 22));
        vol.addChangeListener(e -> player.setVolume(vol.getValue() / 100f));
        right.add(vol);

        lbSleep.setForeground(DIM);
        lbSleep.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        lbSleep.setIcon(Icons.of("alarm", DIM, 13));
        lbSleep.setIconTextGap(4);
        lbSleep.setBorder(new EmptyBorder(4, 6, 4, 6));
        lbSleep.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        lbSleep.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { sleepMenu(lbSleep, e.getX(), e.getY()); }
        });
        right.add(lbSleep);

        row.add(right, BorderLayout.EAST);
        outer.add(row, BorderLayout.CENTER);

        seek.setOnSeek(pct -> {
            long dur = player.durationMus();
            if (dur > 0) player.seekTo((long) (dur * pct));
        });
        return outer;
    }

    private void stylePlay(JLabel l) {
        l.setOpaque(false);
        l.setForeground(new Color(0x0F1A24));
        l.setText("");
        l.setIcon(Icons.of("play", new Color(0x0F1A24), 14));
        l.setHorizontalAlignment(JLabel.CENTER);
        l.setVerticalAlignment(JLabel.CENTER);
        l.setFont(new Font(FONT_UI, Font.BOLD, 14));
        l.setPreferredSize(new Dimension(38, 38));
        l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        l.setBorder(new EmptyBorder(0, 0, 0, 0));
    }

    private JLabel ctrl(String s, java.awt.event.ActionListener al) {
        JLabel l = new JLabel() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(CARD);
                g2.fillOval(0, (getHeight() - 30) / 2, 30, 30);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        l.setHorizontalAlignment(JLabel.CENTER);
        l.setVerticalAlignment(JLabel.CENTER);
        l.setForeground(TEXT);
        l.setIcon(Icons.of(s, TEXT, 12));
        l.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        l.setPreferredSize(new Dimension(30, 30));
        l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        l.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { al.actionPerformed(null); }
        });
        return l;
    }

    /** 播放条上的圆形小按钮（随机 / 循环 / 音效） */
    private JLabel modeBtn(String icon, String tip, Runnable onClick) {
        JLabel l = new JLabel() {
            @Override protected void paintComponent(Graphics g) {
                if (getBackground() != null && isOpaque()) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                            RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(getBackground());
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                    g2.dispose();
                }
                super.paintComponent(g);
            }
        };
        l.setIcon(Icons.of(icon, MUTED, 15));
        l.setToolTipText(tip);
        l.setHorizontalAlignment(JLabel.CENTER);
        l.setVerticalAlignment(JLabel.CENTER);
        l.setPreferredSize(new Dimension(28, 28));
        l.setOpaque(false);
        l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        l.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) { onClick.run(); }

            @Override public void mouseEntered(MouseEvent e) {
                l.setBackground(CARD_HI);
                l.setOpaque(true);
                l.repaint();
            }

            @Override public void mouseExited(MouseEvent e) {
                l.setOpaque(false);
                l.repaint();
            }
        });
        return l;
    }

    /** 随机 / 循环两个键的亮灭跟着播放器状态走 */
    private void paintModeBtns() {
        if (lbShuffleBtn != null) {
            boolean on = player.shuffleOn();
            lbShuffleBtn.setIcon(Icons.of("shuffle", on ? ACCENT : MUTED, 15));
            lbShuffleBtn.setToolTipText(on ? "随机播放：开" : "随机播放：关");
        }
        if (lbRepeatBtn != null) {
            int m = player.repeatMode();
            lbRepeatBtn.setIcon(Icons.of(m == PcPlayer.REPEAT_ONE ? "repeat1" : "repeat",
                    m == PcPlayer.REPEAT_ORDER ? MUTED : ACCENT, 15));
            lbRepeatBtn.setToolTipText("循环模式：" + repeatName(m) + "（点一下切换）");
        }
        if (lbEqBtn != null) {
            int e = player.eqPreset();
            lbEqBtn.setIcon(Icons.of("eq", e == 0 ? MUTED : ACCENT, 15));
            lbEqBtn.setToolTipText("音效：" + PcPlayer.EQ_NAMES[e]);
        }
        if (eqChips != null) {
            for (int i = 0; i < eqChips.length; i++) eqChips[i].setOn(i == player.eqPreset());
        }
    }

    /** 音效预设菜单 */
    private void eqMenu(Component invoker, int x, int y) {
        JPopupMenu m = darkMenu();
        JMenuItem head = new JMenuItem("音效预设（正在播放时立即生效）");
        head.setEnabled(false);
        m.add(head);
        m.addSeparator();
        for (int i = 0; i < PcPlayer.EQ_NAMES.length; i++) {
            final int idx = i;
            JMenuItem mi = item(PcPlayer.EQ_NAMES[i] + (player.eqPreset() == i ? "  ✓" : ""));
            mi.addActionListener(e -> {
                player.setEqPreset(idx);
                paintModeBtns();
            });
            m.add(mi);
        }
        m.show(invoker, x, y);
    }

    private void sleepMenu(Component invoker, int x, int y) {
        JPopupMenu m = darkMenu();
        JMenuItem off = item("关闭定时");
        off.addActionListener(e -> {
            player.setSleepMinutes(0);
            lbSleep.setText("定时");
        });
        m.add(off);
        m.addSeparator();
        int[] mins = {15, 30, 45, 60, 90, 120};
        for (int v : mins) {
            JMenuItem mi = item(v + " 分钟后停止");
            mi.addActionListener(e -> player.setSleepMinutes(v));
            m.add(mi);
        }
        JMenuItem custom = item("自定义…");
        custom.addActionListener(e -> {
            String s = JOptionPane.showInputDialog(this, "多少分钟后停止播放？", "定时停止",
                    JOptionPane.QUESTION_MESSAGE);
            if (s == null) return;
            try {
                int v = Integer.parseInt(s.trim());
                if (v > 0) player.setSleepMinutes(v);
            } catch (Exception ignore) {
            }
        });
        m.add(custom);
        m.show(invoker, x, y);
    }

    // ================================================================ 播放详情面板（上拉那些）

    private void openNowDialog() {
        if (nowDialog == null) {
            nowDialog = new JDialog(this, "正在播放", false);
            nowDialog.setUndecorated(false);
            nowDialog.getContentPane().setBackground(BG);
            nowDialog.setSize(420, 520);
            nowDialog.setLocationRelativeTo(this);

            JPanel p = new JPanel();
            p.setBackground(PANEL);
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            p.setBorder(new EmptyBorder(20, 24, 20, 24));

            bigDisc = new Disc();
            bigDisc.setPreferredSize(new Dimension(180, 180));
            bigDisc.setMinimumSize(new Dimension(180, 180));
            bigDisc.setMaximumSize(new Dimension(180, 180));
            bigDisc.setAlignmentX(Component.CENTER_ALIGNMENT);
            p.add(bigDisc);
            p.add(Box.createVerticalStrut(16));

            bdTitle = new JLabel("还没在放歌");
            bdTitle.setForeground(TEXT);
            bdTitle.setFont(new Font(FONT_UI, Font.BOLD, 17));
            bdTitle.setAlignmentX(Component.CENTER_ALIGNMENT);
            p.add(bdTitle);
            p.add(Box.createVerticalStrut(4));

            bdArtist = new JLabel("从曲库挑一首");
            bdArtist.setForeground(DIM);
            bdArtist.setFont(new Font(FONT_UI, Font.PLAIN, 12));
            bdArtist.setAlignmentX(Component.CENTER_ALIGNMENT);
            p.add(bdArtist);
            p.add(Box.createVerticalStrut(18));

            bdSeek = new SeekBar();
            bdSeek.setAlignmentX(Component.CENTER_ALIGNMENT);
            bdSeek.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
            bdSeek.setPreferredSize(new Dimension(320, 18));
            p.add(bdSeek);
            p.add(Box.createVerticalStrut(4));

            bdTime = new JLabel("00:00 / 00:00");
            bdTime.setForeground(DIM);
            bdTime.setFont(new Font(FONT_UI, Font.PLAIN, 11));
            bdTime.setAlignmentX(Component.CENTER_ALIGNMENT);
            p.add(bdTime);
            p.add(Box.createVerticalStrut(14));

            JPanel ctl = new JPanel(new FlowLayout(FlowLayout.CENTER, 16, 0));
            ctl.setOpaque(false);
            ctl.setAlignmentX(Component.CENTER_ALIGNMENT);
            ctl.add(ctrl("◀◀", e -> player.prev()));
            bdPlay = new JLabel();
            stylePlay(bdPlay);
            bdPlay.setPreferredSize(new Dimension(56, 56));
            bdPlay.setFont(new Font(FONT_UI, Font.BOLD, 18));
            bdPlay.setOpaque(true);
            bdPlay.setBackground(ACCENT);
            bdPlay.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (player.current() == null && !queue.isEmpty()) player.playAt(0);
                    else player.toggle();
                }
            });
            ctl.add(bdPlay);
            ctl.add(ctrl("▶▶", e -> player.next()));
            p.add(ctl);
            p.add(Box.createVerticalStrut(18));

            JPanel volRow = new JPanel(new BorderLayout(8, 0));
            volRow.setOpaque(false);
            volRow.setAlignmentX(Component.CENTER_ALIGNMENT);
            volRow.setMaximumSize(new Dimension(320, 28));
            JLabel vl = new JLabel("音量");
            vl.setForeground(DIM);
            vl.setFont(new Font(FONT_UI, Font.PLAIN, 11));
            JSlider v2 = new JSlider(0, 100, vol.getValue());
            v2.setOpaque(false);
            v2.addChangeListener(e -> {
                vol.setValue(v2.getValue());
                player.setVolume(v2.getValue() / 100f);
            });
            volRow.add(vl, BorderLayout.WEST);
            volRow.add(v2, BorderLayout.CENTER);
            p.add(volRow);
            p.add(Box.createVerticalStrut(10));

            bdSleep = new JLabel("定时");
            bdSleep.setForeground(ACCENT);
            bdSleep.setFont(new Font(FONT_UI, Font.PLAIN, 12));
            bdSleep.setAlignmentX(Component.CENTER_ALIGNMENT);
            bdSleep.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            bdSleep.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    sleepMenu(bdSleep, e.getX(), e.getY());
                }
            });
            p.add(bdSleep);
            p.add(Box.createVerticalStrut(6));

            JLabel eqTip = new JLabel("音效");
            eqTip.setForeground(DIM);
            eqTip.setFont(new Font(FONT_UI, Font.BOLD, 11));
            eqTip.setAlignmentX(Component.CENTER_ALIGNMENT);
            p.add(eqTip);
            p.add(Box.createVerticalStrut(6));

            JPanel eqGrid = new JPanel(new GridLayout(2, 4, 5, 5));
            eqGrid.setOpaque(false);
            eqGrid.setAlignmentX(Component.CENTER_ALIGNMENT);
            eqGrid.setMaximumSize(new Dimension(360, 66));
            eqChips = new Chip[PcPlayer.EQ_NAMES.length];
            for (int i = 0; i < PcPlayer.EQ_NAMES.length; i++) {
                final int idx = i;
                Chip c = new Chip(PcPlayer.EQ_NAMES[i], 10);
                c.addMouseListener(new MouseAdapter() {
                    @Override public void mouseClicked(MouseEvent e) {
                        player.setEqPreset(idx);
                        paintModeBtns();
                        if (player.current() == null) {
                            JOptionPane.showMessageDialog(nowDialog, "先放一首歌，音效才听得到。",
                                    "音效", JOptionPane.INFORMATION_MESSAGE);
                        }
                    }
                });
                eqChips[i] = c;
                eqGrid.add(c);
            }
            p.add(eqGrid);
            p.add(Box.createVerticalStrut(12));

            JLabel addQ = new JLabel("加入队列");
            addQ.setForeground(DIM);
            addQ.setFont(new Font(FONT_UI, Font.PLAIN, 11));
            addQ.setAlignmentX(Component.CENTER_ALIGNMENT);
            addQ.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addQ.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    Track t = player.current();
                    if (t != null) {
                        player.enqueue(t);
                        syncQueueFromPlayer();
                    }
                }
            });
            p.add(addQ);

            bdSeek.setOnSeek(pct -> {
                long dur = player.durationMus();
                if (dur > 0) player.seekTo((long) (dur * pct));
            });

            nowDialog.setContentPane(new JScrollPane(p));
            refreshNowDialog();
        }
        refreshNowDialog();
        nowDialog.setVisible(true);
    }

    private void refreshNowDialog() {
        if (nowDialog == null || bdTitle == null) return;
        Track t = player.current();
        bdTitle.setText(t == null ? "还没在放歌" : t.title);
        bdArtist.setText(t == null ? "从曲库挑一首"
                : (t.artist == null || t.artist.trim().isEmpty() ? "未知歌手" : t.artist));
        bdPlay.setText(player.isPlaying() ? "❚❚" : "▶");
        if (bigDisc != null) bigDisc.setSpin(player.isPlaying());
    }

    // ================================================================ 行为：曲库

    private void firstScan() {
        List<File> dirs = new ArrayList<>();
        File music = new File(System.getProperty("user.home"), "Music");
        File desktop = new File(System.getProperty("user.home"), "Desktop");
        File dl = new File(System.getProperty("user.home"), "Downloads");
        for (File d : new File[]{music, desktop, dl}) if (d.isDirectory()) dirs.add(d);
        doScan(dirs, "第一次使用，先扫一下常见目录");
    }

    private void rescan() {
        List<File> dirs = new ArrayList<>(st.dirs);
        if (dirs.isEmpty()) {
            firstScan();
            return;
        }
        doScan(dirs, "重新扫描");
    }

    private void addLibFolder() {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("选一个音乐文件夹加进曲库");
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File d = fc.getSelectedFile();
        if (d == null) return;
        for (File e : st.dirs) if (e.equals(d)) {
            doScan(st.dirs, "再扫一遍");
            return;
        }
        st.dirs.add(d);
        doScan(st.dirs, "扫描 " + d.getAbsolutePath());
    }

    private void doScan(List<File> dirs, String why) {
        if (dirs.isEmpty()) return;
        pageSub.setText(why + "…");
        headRight.repaint();
        new Thread(() -> {
            List<Track> found = PcStore.scan(dirs);
            // 沿用上次已知的时长，省得每次重扫
            java.util.Map<String, Integer> durMap = new java.util.HashMap<>();
            for (Track t : lib) if (t.dur > 0) durMap.put(t.path, t.dur);
            for (Track t : found) {
                Integer d = durMap.get(t.path);
                if (d != null) t.dur = d;
            }
            SwingUtilities.invokeLater(() -> {
                lib.clear();
                lib.addAll(found);
                st.lib = new ArrayList<>(lib);
                applyFilter(etSearch.getText());
                pageSub.setText("扫描完成，共 " + lib.size() + " 首");
                saveState();
            });
            // 慢慢补时长（后台，不挡界面）
            new Thread(() -> {
                int n = 0;
                for (Track t : found) {
                    if (t.dur > 0) continue;
                    int d = PcPlayer.probeDuration(new File(t.path));
                    if (d > 0) {
                        t.dur = d;
                        n++;
                        if (n % 20 == 0) SwingUtilities.invokeLater(() -> libList.repaint());
                    }
                }
                SwingUtilities.invokeLater(() -> {
                    libList.repaint();
                    st.lib = new ArrayList<>(lib);
                    saveState();
                });
            }, "probe").start();
        }, "scan").start();
    }

    private void applyFilter(String q) {
        String s = q == null ? "" : q.trim().toLowerCase();
        shown.clear();
        for (Track t : lib) {
            if (s.isEmpty()
                    || t.title.toLowerCase().contains(s)
                    || t.artist.toLowerCase().contains(s)
                    || t.album.toLowerCase().contains(s)
                    || t.path.toLowerCase().contains(s)) {
                shown.add(t);
            }
        }
        sortShown();
        libModel.clear();
        for (Track t : shown) libModel.addElement(t);
        lbLibCount.setText(shown.size() + " 首");
    }

    private void sortShown() {
        switch (sortMode) {
            case 1:
                shown.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
                break;
            case 2:
                shown.sort((a, b) -> Long.compare(b.mtime, a.mtime));
                break;
            case 3:
                shown.sort((a, b) -> Long.compare(b.size, a.size));
                break;
            case 4:
                shown.sort((a, b) -> Integer.compare(b.dur, a.dur));
                break;
            case 5:
                shown.sort((a, b) -> a.artist.compareToIgnoreCase(b.artist));
                break;
            default:
                break;
        }
    }

    // ================================================================ 行为：歌单

    private void reloadSheets() {
        sheetModel.clear();
        for (PcStore.Sheet s : sheets) sheetModel.addElement(s);
    }

    private void newSheet() {
        String n = JOptionPane.showInputDialog(this, "新歌单叫什么名字？", "新建歌单",
                JOptionPane.QUESTION_MESSAGE);
        if (n == null || n.trim().isEmpty()) return;
        PcStore.Sheet s = new PcStore.Sheet(st.nextSheetId++, n.trim());
        sheets.add(s);
        st.sheets = new ArrayList<>(sheets);
        reloadSheets();
        saveState();
    }

    private void renameSheet(long id) {
        PcStore.Sheet s = findSheet(id);
        if (s == null) return;
        String n = JOptionPane.showInputDialog(this, "改成什么名字？", s.name);
        if (n == null || n.trim().isEmpty()) return;
        s.name = n.trim();
        reloadSheets();
        lbSheetTitle.setText(s.name);
        saveState();
    }

    private PcStore.Sheet findSheet(long id) {
        for (PcStore.Sheet s : sheets) if (s.id == id) return s;
        return null;
    }

    private void openSheet(long id) {
        PcStore.Sheet s = findSheet(id);
        if (s == null) return;
        openSheetId = id;
        sheetTracks = s.tracks;
        sheetTrackModel.clear();
        for (Track t : sheetTracks) sheetTrackModel.addElement(t);
        lbSheetTitle.setText(s.name + "  (" + sheetTracks.size() + ")");
        lbSheetBack.setVisible(true);
        CardLayout cl = (CardLayout) sheetStack.getLayout();
        cl.show(sheetStack, "tracks");
    }

    private void backToSheets() {
        openSheetId = -1;
        lbSheetTitle.setText("我的歌单");
        lbSheetBack.setVisible(false);
        CardLayout cl = (CardLayout) sheetStack.getLayout();
        cl.show(sheetStack, "list");
    }

    private void sheetMenu(PcStore.Sheet s, int x, int y) {
        JPopupMenu m = darkMenu();
        JMenuItem open = item("打开");
        open.addActionListener(e -> openSheet(s.id));
        m.add(open);
        JMenuItem playAll = item("全部播放");
        playAll.addActionListener(e -> {
            if (s.tracks.isEmpty()) return;
            player.playList(new ArrayList<>(s.tracks), 0);
            syncQueueFromPlayer();
        });
        m.add(playAll);
        JMenuItem ren = item("重命名");
        ren.addActionListener(e -> renameSheet(s.id));
        m.add(ren);
        JMenuItem del = item("删除歌单");
        del.addActionListener(e -> {
            if (JOptionPane.showConfirmDialog(this, "删掉歌单「" + s.name + "」？（曲目文件不删）",
                    "删除歌单", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            sheets.remove(s);
            st.sheets = new ArrayList<>(sheets);
            reloadSheets();
            if (openSheetId == s.id) backToSheets();
            saveState();
        });
        m.add(del);
        m.show(sheetList, x, y);
    }

    private void sheetTrackMenu(Track t, int x, int y) {
        JPopupMenu m = darkMenu();
        JMenuItem play = item("播放");
        play.addActionListener(e -> {
            player.playList(new ArrayList<>(sheetTracks), sheetTracks.indexOf(t));
            syncQueueFromPlayer();
        });
        m.add(play);
        JMenuItem addQ = item("加入队列");
        addQ.addActionListener(e -> {
            player.enqueue(t);
            syncQueueFromPlayer();
        });
        m.add(addQ);
        JMenuItem rm = item("从这个歌单移除");
        rm.addActionListener(e -> {
            PcStore.Sheet s = findSheet(openSheetId);
            if (s != null) {
                s.tracks.remove(t);
                openSheet(s.id);
                saveState();
            }
        });
        m.add(rm);
        m.show(sheetTrackList, x, y);
    }

    private void pickSheetFor(Track t) {
        if (sheets.isEmpty()) {
            int r = JOptionPane.showConfirmDialog(this, "还没有歌单，现在建一个？", "加入歌单",
                    JOptionPane.YES_NO_OPTION);
            if (r == JOptionPane.YES_OPTION) newSheet();
            if (sheets.isEmpty()) return;
        }
        String[] names = new String[sheets.size()];
        for (int i = 0; i < sheets.size(); i++) names[i] = sheets.get(i).name;
        String pick = (String) JOptionPane.showInputDialog(this, "加到哪个歌单？", "加入歌单",
                JOptionPane.QUESTION_MESSAGE, null, names, names[0]);
        if (pick == null) return;
        for (PcStore.Sheet s : sheets) {
            if (s.name.equals(pick)) {
                for (Track x : s.tracks) if (x.path.equals(t.path)) return;
                s.tracks.add(t);
                st.sheets = new ArrayList<>(sheets);
                saveState();
                break;
            }
        }
    }

    private void saveQueueToSheet() {
        if (queue.isEmpty()) {
            JOptionPane.showMessageDialog(this, "队列是空的");
            return;
        }
        String n = JOptionPane.showInputDialog(this, "存成哪个歌单？", "存为歌单",
                JOptionPane.QUESTION_MESSAGE);
        if (n == null || n.trim().isEmpty()) return;
        PcStore.Sheet s = new PcStore.Sheet(st.nextSheetId++, n.trim());
        s.tracks = new ArrayList<>(queue);
        sheets.add(s);
        st.sheets = new ArrayList<>(sheets);
        reloadSheets();
        saveState();
    }

    // ================================================================ 行为：队列

    private void syncQueueFromPlayer() {
        queue.clear();
        queue.addAll(player.queue());
        queueModel.clear();
        for (Track t : queue) queueModel.addElement(t);
        queueList.repaint();
    }

    private void rebuildQueueModel(boolean loadToPlayer) {
        queueModel.clear();
        for (Track t : queue) queueModel.addElement(t);
        if (loadToPlayer) {
            player.enqueue(queue);
        }
    }

    // ================================================================ 行为：在线

    private void pasteClip() {
        try {
            Object o = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                    .getData(java.awt.datatransfer.DataFlavor.stringFlavor);
            if (o != null) etUrl.setText(String.valueOf(o));
        } catch (Exception ignore) {
        }
    }

    private void doParse() {
        String raw = etUrl.getText().trim();
        if (raw.isEmpty()) {
            lbNetState.setText("先粘一条链接进来");
            return;
        }
        if (netBusy) return;
        netBusy = true;
        btnParse.setEnabled(false);
        btnGrab.setEnabled(false);
        netBar.setIndeterminate(true);
        lbNetState.setText("解析中…");

        new Thread(() -> {
            try {
                final NetSource.Info info = NetSource.resolve(raw);
                SwingUtilities.invokeLater(() -> {
                    netInfo = info;
                    lbNetTitle.setText(info.title == null || info.title.trim().isEmpty()
                            ? "（无标题）" : info.title);
                    lbNetSite.setText(info.site == null || info.site.isEmpty() ? "直链" : info.site);
                    lbNetDur.setText(info.durSec > 0 ? fmtTime(info.durSec) : "—");
                    lbNetState.setText("解析成功，可以下载了");
                    btnGrab.setEnabled(true);
                });
            } catch (Exception ex) {
                final String m = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                SwingUtilities.invokeLater(() -> {
                    netInfo = null;
                    lbNetState.setText("解析失败：" + m);
                });
            } finally {
                SwingUtilities.invokeLater(() -> {
                    netBusy = false;
                    btnParse.setEnabled(true);
                    netBar.setIndeterminate(false);
                });
            }
        }, "net-parse").start();
    }

    private void doGrab() {
        if (netInfo == null || netBusy) return;
        netBusy = true;
        btnGrab.setEnabled(false);
        btnParse.setEnabled(false);
        netBar.setIndeterminate(true);
        netBar.setValue(0);
        lbNetState.setText("准备下载…");

        final NetSource.Info info = netInfo;
        final File dir = outDir;
        final String fmt = PcConverter.FORMATS[Math.max(0, Math.min(fmtIdx, PcConverter.FORMATS.length - 1))];
        final int mode = modeIdx;
        final byte[] cv = cover;
        final boolean del = swDelete != null && swDelete.isOn();

        new Thread(() -> {
            File tmp = null;
            try {
                tmp = NetSource.download(info, (pct, msg) -> SwingUtilities.invokeLater(() -> {
                    netBar.setIndeterminate(pct <= 0);
                    if (pct > 0) netBar.setValue(pct);
                    lbNetState.setText(msg + (pct > 0 ? "  " + pct + "%" : ""));
                }));
                final File src = tmp;
                SwingUtilities.invokeLater(() -> {
                    netBar.setIndeterminate(true);
                    lbNetState.setText("下载完成，开始转码…");
                });
                String nm = (info.title == null || info.title.trim().isEmpty()) ? null : info.title.trim();
                PcConverter.Result r = PcConverter.convert(src, dir, nm, fmt, mode, cv, del,
                        (pct, msg) -> SwingUtilities.invokeLater(() -> {
                            netBar.setIndeterminate(false);
                            netBar.setValue(pct);
                            lbNetState.setText(msg);
                        }));
                SwingUtilities.invokeLater(() -> {
                    netBar.setIndeterminate(false);
                    netBar.setValue(100);
                    lbNetState.setText("完成：" + r.file.getAbsolutePath());
                    // 顺手加进曲库 + 队列
                    Track t = new Track(0, stripExt(r.file.getName()), "", "", r.file.getAbsolutePath(), 0);
                    t.dur = PcPlayer.probeDuration(r.file);
                    if (!libContains(t.path)) {
                        lib.add(t);
                        shown.add(t);
                        libModel.addElement(t);
                        lbLibCount.setText(shown.size() + " 首");
                        st.lib = new ArrayList<>(lib);
                    }
                    player.enqueue(t);
                    syncQueueFromPlayer();
                    saveState();
                });
            } catch (Throwable ex) {
                final String m = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                SwingUtilities.invokeLater(() -> {
                    netBar.setIndeterminate(false);
                    lbNetState.setText("失败：" + m);
                });
            } finally {
                if (tmp != null) tmp.delete();
                SwingUtilities.invokeLater(() -> {
                    netBusy = false;
                    btnGrab.setEnabled(true);
                    btnParse.setEnabled(true);
                    netBar.setIndeterminate(false);
                });
            }
        }, "net-grab").start();
    }

    private boolean libContains(String path) {
        for (Track t : lib) if (t.path.equals(path)) return true;
        return false;
    }

    private static String stripExt(String n) {
        int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(0, d) : n;
    }

    // ================================================================ 行为：转换

    private void pickFiles() {
        JFileChooser fc = new JFileChooser();
        fc.setMultiSelectionEnabled(true);
        fc.setFileFilter(new FileNameExtensionFilter(
                "视频/音频 (mp4 mkv webm mov flv avi m4a mp3 wav flac ogg aac ts)",
                "mp4", "m4v", "mkv", "webm", "mov", "flv", "avi", "wmv", "ts", "m2ts",
                "m4a", "mp3", "wav", "flac", "ogg", "aac", "opus", "wma"));
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            for (File f : fc.getSelectedFiles()) addFile(f);
        }
    }

    private void addFile(File f) {
        if (f == null || !f.isFile()) return;
        for (int i = 0; i < fileModel.size(); i++) if (fileModel.get(i).equals(f)) return;
        fileModel.addElement(f);
    }

    private void pickOutDir() {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            outDir = fc.getSelectedFile();
            st.outDir = outDir.getAbsolutePath();
            saveState();
            refreshDirLabels();
            log("输出目录已设为：" + outDir.getAbsolutePath());
        }
    }

    private void pickCover() {
        JFileChooser fc = new JFileChooser();
        fc.setFileFilter(new FileNameExtensionFilter("图片 (jpg png bmp gif)", "jpg", "jpeg", "png", "bmp", "gif"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            byte[] b = toJpeg(fc.getSelectedFile());
            if (b == null) {
                log("这张图读不了，换一张试试");
                return;
            }
            cover = b;
            coverFile = fc.getSelectedFile();
            lbCover.setText(coverFile.getName() + " (" + (b.length / 1024) + " KB)");
        } catch (Exception e) {
            log("封面处理失败：" + e.getMessage());
        }
    }

    private static byte[] toJpeg(File f) throws Exception {
        BufferedImage img = ImageIO.read(f);
        if (img == null) return null;
        BufferedImage rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
        g.drawImage(img, 0, 0, null);
        g.dispose();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        ImageIO.write(rgb, "jpg", bo);
        return bo.toByteArray();
    }

    private void startAll() {
        if (convBusy) return;
        if (fileModel.isEmpty()) {
            log("先添加要转换的文件");
            return;
        }
        final List<File> files = new ArrayList<>();
        for (int i = 0; i < fileModel.size(); i++) files.add(fileModel.get(i));

        final String fmt = PcConverter.FORMATS[fmtIdx];
        final int mode = modeIdx;
        final byte[] cov = cover;
        final File dir = outDir;
        final boolean delSrc = swDelete != null && swDelete.isOn();
        final String wantName = etName.getText() == null ? "" : etName.getText().trim();
        final boolean multi = files.size() > 1;

        convBusy = true;
        btnStart.setEnabled(false);
        btnCancel.setEnabled(true);
        convBar.setValue(0);
        logA.setText("");

        Thread worker = new Thread(() -> {
            int okCount = 0;
            int failCount = 0;
            long t0 = System.currentTimeMillis();
            for (int i = 0; i < files.size(); i++) {
                if (PcConverter.isCancelled()) break;
                File in = files.get(i);
                final int idx = i;
                String nm = wantName.isEmpty() ? null
                        : (multi ? wantName + "-" + (i + 1) : wantName);
                try {
                    PcConverter.Result r = PcConverter.convert(in, dir, nm, fmt, mode, cov, delSrc,
                            (pct, msg) -> SwingUtilities.invokeLater(() -> {
                                int base = idx * 100 / files.size();
                                int span = 100 / files.size();
                                convBar.setValue(Math.min(100, base + pct * span / 100));
                                convBar.setText((idx + 1) + " / " + files.size() + "   " + msg);
                            }));
                    okCount++;
                    final String line = "[完成] " + in.getName() + " → " + r.file.getName()
                            + "   " + fmtSize(r.bytes) + " · " + r.rate + "Hz"
                            + (r.sourceDeleted ? " · 已删源" : "");
                    log(line);
                } catch (PcConverter.Cancelled c) {
                    log("已取消");
                    break;
                } catch (Exception e) {
                    failCount++;
                    final String line = "[失败] " + in.getName() + "：" + e.getMessage();
                    log(line);
                }
            }
            long ms = System.currentTimeMillis() - t0;
            final int okf = okCount, failf = failCount;
            SwingUtilities.invokeLater(() -> {
                convBar.setValue(100);
                convBar.setText("完成 " + okf + " 个" + (failf > 0 ? "，失败 " + failf + " 个" : "")
                        + "   用时 " + (ms / 1000.0) + " 秒");
                btnStart.setEnabled(true);
                btnCancel.setEnabled(false);
                convBusy = false;
            });
        }, "convert");
        worker.setDaemon(true);
        worker.start();
    }

    private static String fmtSize(long b) {
        if (b >= 1024 * 1024) return String.format("%.1f MB", b / 1048576.0);
        if (b >= 1024) return String.format("%.0f KB", b / 1024.0);
        return b + " B";
    }

    private void log(String s) {
        SwingUtilities.invokeLater(() -> {
            logA.append(s + "\n");
            logA.setCaretPosition(logA.getDocument().getLength());
            if (lbConvStatus != null) lbConvStatus.setText(s);
        });
    }

    private void openOutDir() {
        File d = outDir != null ? outDir : new File(System.getProperty("user.home"), "Music");
        if (!d.exists()) d.mkdirs();
        try {
            java.awt.Desktop.getDesktop().open(d);
        } catch (Exception ex) {
            log("打不开目录：" + ex.getMessage());
        }
    }

    private void showHelp() {
        JOptionPane.showMessageDialog(this,
                "左侧是栏目（跟手机底部四栏对应）：曲库 / 在线 / 歌单 / 队列，最下面还有转换音轨。\n\n"
                        + "· 曲库：先点右上「＋ 文件夹」把音乐目录加进来，双击播放，右键有更多操作\n"
                        + "· 在线：贴 B站 / 快手 / 小红书 / 直链，解析后下载并转成音频\n"
                        + "· 歌单：新建 / 重命名 / 删除，右键曲目可移除\n"
                        + "· 队列：随机、三档循环、存为歌单\n"
                        + "· 底部：点唱片或标题展开播放详情；右下角「定时」可以设几分钟后自动停\n\n"
                        + "点列表右键 = 手机上的长按菜单。\n"
                        + "所有解码都在本机完成，不联网、不上传。",
                "使用说明", JOptionPane.INFORMATION_MESSAGE);
    }

    // ================================================================ 保存

    private void saveState() {
        try {
            st.lib = new ArrayList<>(lib);
            st.sheets = new ArrayList<>(sheets);
            st.queue = new ArrayList<>(player.queue().isEmpty() ? queue : player.queue());
            st.volume = player.volume();
            st.repeat = player.repeatMode();
            st.shuffle = player.shuffleOn();
            st.outDir = outDir == null ? "" : outDir.getAbsolutePath();
            PcStore.save(st);
        } catch (Exception ignore) {
        }
    }

    // ================================================================ 小工具

    static String fmtTime(double sec) {
        if (sec < 0 || Double.isNaN(sec)) sec = 0;
        int s = (int) Math.round(sec);
        int h = s / 3600, m = (s % 3600) / 60, ss = s % 60;
        if (h > 0) return h + ":" + String.format("%02d:%02d", m, ss);
        return String.format("%02d:%02d", m, ss);
    }

    private String repeatName(int m) {
        if (m == PcPlayer.REPEAT_ONE) return "单曲循环";
        if (m == PcPlayer.REPEAT_ORDER) return "顺序播放";
        return "列表循环";
    }

    private void refreshChips() {
        if (sortChips != null) {
            for (int i = 0; i < sortChips.length; i++) sortChips[i].setOn(i == sortMode);
        }
        if (modeChips != null) for (int i = 0; i < modeChips.length; i++) modeChips[i].setOn(i == modeIdx);
        if (netModeChips != null) for (int i = 0; i < netModeChips.length; i++) netModeChips[i].setOn(i == modeIdx);
        if (fmtChips != null) for (int i = 0; i < fmtChips.length; i++) fmtChips[i].setOn(i == fmtIdx);
        if (netFmtChips != null) for (int i = 0; i < netFmtChips.length; i++) netFmtChips[i].setOn(i == fmtIdx);
        if (btnShuffle != null) btnShuffle.setOn(player.shuffleOn());
        if (btnRepeat != null) {
            btnRepeat.setText(repeatName(player.repeatMode()));
            btnRepeat.setOn(player.repeatMode() != PcPlayer.REPEAT_ORDER);
        }
        paintModeBtns();
        lbFmtDesc.setText(htmlWrap(PcConverter.FORMAT_DESC[fmtIdx], 520));
        lbModeDesc.setText(htmlWrap(PcConverter.MODE_DESC[modeIdx], 520));
    }

    private static String htmlWrap(String s, int w) {
        return "<html><body style='width:" + w + "px'>" + s.replace("\n", "<br>") + "</body></html>";
    }

    private JPanel newCard() {
        CardBox c = new CardBox();
        c.setBorder(new EmptyBorder(14, 16, 14, 16));
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private JComponent card(JComponent inner) {
        inner.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        return inner;
    }

    private JLabel sectionTitle(String s) {
        JLabel l = new JLabel(s);
        l.setForeground(TEXT);
        l.setFont(new Font(FONT_UI, Font.BOLD, 14));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private JLabel sectionLabel(String s) {
        JLabel l = new JLabel(s);
        l.setForeground(DIM);
        l.setFont(new Font(FONT_UI, Font.BOLD, 11));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private JLabel hint(String s) {
        JLabel l = new JLabel(s);
        l.setForeground(MUTED);
        l.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private JComponent kv(String k, JLabel v) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JLabel l = new JLabel(k);
        l.setForeground(MUTED);
        l.setFont(new Font(FONT_UI, Font.PLAIN, 10));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        v.setForeground(TEXT);
        v.setFont(new Font(FONT_UI, Font.PLAIN, 12));
        v.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.add(l);
        p.add(Box.createVerticalStrut(2));
        p.add(v);
        return p;
    }

    private JPanel rowLine(JLabel value, JButton... buttons) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        value.setForeground(TEXT);
        value.setFont(new Font(FONT_UI, Font.PLAIN, 11));
        row.add(value, BorderLayout.CENTER);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        right.setOpaque(false);
        for (JButton b : buttons) right.add(b);
        row.add(right, BorderLayout.EAST);
        return row;
    }

    private JPanel roundPanel(Color bg, int radius) {
        JPanel p = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(bg);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), radius * 2, radius * 2);
                g2.dispose();
            }
        };
        p.setOpaque(false);
        return p;
    }

    private JButton smallButton(String s, java.awt.event.ActionListener al) {
        JButton b = new SmallButton(s);
        b.addActionListener(al);
        return b;
    }

    private void stylePrimary(JButton b) {
        b.setBackground(ACCENT);
        b.setForeground(new Color(0x0F1A24));
        b.setFont(new Font(FONT_UI, Font.BOLD, 12));
        b.setBorder(new EmptyBorder(8, 18, 8, 18));
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    private void styleGhost(JButton b) {
        b.setBackground(CARD);
        b.setForeground(TEXT);
        b.setFont(new Font(FONT_UI, Font.PLAIN, 12));
        b.setBorder(new EmptyBorder(8, 14, 8, 14));
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    private JPopupMenu darkMenu() {
        return new DarkMenu();
    }

    private JMenuItem item(String s) {
        return new DarkItem(s);
    }

    static final Color MENU_BG = new Color(0x1F2F3F);
    static final Color MENU_HOVER = new Color(0x2E4c66);
    static final Color MENU_LINE = new Color(0x31465B);
    static final Color MENU_TEXT = new Color(0xE9F2F8);

    /** 自绘深色右键菜单：内边距宽松、淡入、分隔线柔和 */
    static final class DarkMenu extends JPopupMenu {
        DarkMenu() {
            setOpaque(true);
            setBackground(MENU_BG);
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(1, 1, 1, 1, MENU_LINE),
                    new EmptyBorder(6, 6, 6, 6)));
            setFont(new Font(FONT_UI, Font.PLAIN, 12));
            addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
                @Override public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
                    SwingUtilities.invokeLater(() -> {
                        Window w = SwingUtilities.getWindowAncestor(DarkMenu.this);
                        if (!(w instanceof JWindow)) return;   // 轻量弹层就别动，免得把整窗淡掉
                        try {
                            w.setOpacity(0.25f);
                            final long t0 = System.currentTimeMillis();
                            Timer tm = new Timer(12, null);
                            tm.addActionListener(a -> {
                                float k = Math.min(1f, (System.currentTimeMillis() - t0) / 120f);
                                // ease-out
                                float v = 1f - (1f - k) * (1f - k);
                                try { w.setOpacity(0.25f + 0.75f * v); } catch (Exception ignore) { }
                                if (k >= 1f) tm.stop();
                            });
                            tm.start();
                        } catch (Exception ignore) { }
                    });
                }
                @Override public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) { }
                @Override public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) { }
            });
        }

        @Override public void addSeparator() {
            JPanel sep = new JPanel() {
                @Override protected void paintComponent(Graphics g) {
                    g.setColor(MENU_LINE);
                    g.fillRect(6, getHeight() / 2, Math.max(0, getWidth() - 12), 1);
                }
            };
            sep.setOpaque(false);
            sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 11));
            sep.setPreferredSize(new Dimension(10, 11));
            sep.setAlignmentX(0f);
            add(sep);
        }
    }

    /** 菜单项：圆角悬停高亮 + 实色文字 */
    static final class DarkItem extends JMenuItem {
        private boolean hover;

        DarkItem(String s) {
            super(s);
            setOpaque(false);
            setForeground(MENU_TEXT);
            setFont(new Font(FONT_UI, Font.PLAIN, 12));
            setBorder(new EmptyBorder(8, 12, 8, 22));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(MENU_BG);
            g2.fillRect(0, 0, getWidth(), getHeight());
            if (hover) {
                g2.setColor(MENU_HOVER);
                g2.fillRoundRect(2, 1, Math.max(0, getWidth() - 4), Math.max(0, getHeight() - 3), 8, 8);
            }
            g2.dispose();
            setForeground(hover ? Color.WHITE : MENU_TEXT);
            super.paintComponent(g);
        }
    }

    // ================================================================ 自绘控件

    /** 深色圆角卡片 */
    static final class CardBox extends JPanel {
        CardBox() {
            setOpaque(false);
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(CARD);
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
            g2.setColor(new Color(0x2A475E));
            g2.setStroke(new BasicStroke(1f));
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** 选项芯片：选中蓝底，未选深色 */
    static final class Chip extends JLabel {
        private boolean on;

        Chip(String text, int size) {
            super(text);
            setOpaque(false);
            setHorizontalAlignment(CENTER);
            setVerticalAlignment(CENTER);
            setFont(new Font(FONT_UI, Font.PLAIN, size));
            setBorder(new EmptyBorder(6, 8, 6, 8));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        void setOn(boolean b) {
            on = b;
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(on ? new Color(0x1D3346) : PANEL);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
            if (on) {
                g2.setColor(ACCENT2);
                g2.setStroke(new BasicStroke(1f));
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
            }
            g2.dispose();
            setForeground(on ? ACCENT : DIM);
            super.paintComponent(g);
        }
    }

    /** 左侧导航项 */
    static final class NavItem extends JLabel {
        private boolean active;
        private final String kind;
        private float hoverA = 0f;
        private Timer hoverTimer;

        NavItem(String text, String icon, boolean active) {
            super(text);
            this.kind = icon;
            this.active = active;
            setForeground(active ? ACCENT : TEXT);
            setFont(new Font(FONT_UI, active ? Font.BOLD : Font.PLAIN, 14));
            setIcon(Icons.of(icon, active ? ACCENT : TEXT, 17));
            setIconTextGap(10);
            setBorder(new EmptyBorder(9, 12, 9, 10));
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { fadeTo(1f); }
                @Override public void mouseExited(MouseEvent e) { fadeTo(0f); }
            });
        }

        /** 悬停高亮做渐入渐出，不是硬切 */
        private void fadeTo(float target) {
            if (hoverTimer != null && hoverTimer.isRunning()) hoverTimer.stop();
            hoverTimer = new Timer(16, null);
            hoverTimer.addActionListener(e -> {
                float d = target - hoverA;
                if (Math.abs(d) < 0.06f) {
                    hoverA = target;
                    hoverTimer.stop();
                } else {
                    hoverA += d * 0.3f;
                }
                repaint();
            });
            hoverTimer.start();
        }

        void setActive(boolean b) {
            if (active == b) return;
            active = b;
            setForeground(b ? ACCENT : TEXT);
            setFont(new Font(FONT_UI, b ? Font.BOLD : Font.PLAIN, 14));
            setIcon(Icons.of(kind, b ? ACCENT : TEXT, 17));
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (active) {
                g2.setColor(SIDE_HI);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                g2.setColor(ACCENT2);
                g2.fillRoundRect(0, 6, 3, getHeight() - 12, 3, 3);
            } else if (hoverA > 0.01f) {
                Color hc = new Color(0x1A222C);
                g2.setColor(new Color(hc.getRed(), hc.getGreen(), hc.getBlue(),
                        Math.min(255, (int) (hoverA * 255))));
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** 圆标（品牌 / 按钮底） */
    static final class RoundLabel extends JLabel {
        private final Color bg;
        private final int size;

        RoundLabel(String text, Color bg, Color fg, int size) {
            super("", CENTER);
            this.bg = bg;
            this.size = size;
            setForeground(fg);
            setIcon(Icons.of(text, fg, Math.max(14, size / 2)));
            setFont(new Font(FONT_UI, Font.BOLD, 16));
            setPreferredSize(new Dimension(size, size));
            setOpaque(false);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(bg);
            g2.fillOval(0, 0, size, size);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** 开关 */
    static final class ToggleSwitch extends JComponent {
        private boolean on = false;
        private final int w = 42, h = 22;

        ToggleSwitch() {
            setPreferredSize(new Dimension(w, h));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    on = !on;
                    repaint();
                }
            });
        }

        boolean isOn() {
            return on;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(on ? ACCENT2 : new Color(0x3B4B5C));
            g2.fillRoundRect(0, 0, w, h, h, h);
            g2.setColor(Color.WHITE);
            int kx = on ? w - h + 2 : 2;
            g2.fillOval(kx, 2, h - 4, h - 4);
            g2.dispose();
        }
    }

    /** 细进度条/可拖的进度条基类 */
    static class Bar extends JComponent {
        private final Color color;
        private double pct = 0;

        Bar(Color c) {
            this.color = c;
            setOpaque(false);
        }

        void setPct(double p) {
            pct = Math.max(0, Math.min(1, p));
            repaint();
        }

        void setValue(int v) {
            setPct(v / 100.0);
        }

        void setIndeterminate(boolean b) {
            // 仅做视觉占位：不确定态画一条跑的竖条
            pct = b ? 0.15 : pct;
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int hh = 4;
            int y = (getHeight() - hh) / 2;
            g2.setColor(new Color(0x2A475E));
            g2.fillRoundRect(0, y, getWidth(), hh, hh, hh);
            g2.setColor(color);
            g2.fillRoundRect(0, y, (int) (getWidth() * pct), hh, hh, hh);
            g2.dispose();
        }
    }

    static final class JProgressBarX extends JComponent {
        private final Color color;
        private double pct = 0;
        private String text = "";

        JProgressBarX(Color c) {
            this.color = c;
            setOpaque(false);
        }

        void setValue(int v) {
            pct = Math.max(0, Math.min(100, v)) / 100.0;
            repaint();
        }

        void setText(String s) {
            text = s;
            repaint();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int hh = 8;
            int y = 2;
            g2.setColor(new Color(0x2A475E));
            g2.fillRoundRect(0, y, getWidth(), hh, hh, hh);
            g2.setColor(color);
            g2.fillRoundRect(0, y, (int) (getWidth() * pct), hh, hh, hh);
            g2.setFont(new Font(FONT_UI, Font.PLAIN, 10));
            g2.setColor(DIM);
            g2.drawString(text, 0, y + hh + 12);
            g2.dispose();
        }
    }

    /** 可点可拖的进度条 */
    static final class SeekBar extends JComponent {
        private double pct = 0;
        private boolean dragging = false;
        private java.util.function.DoubleConsumer onSeek;

        SeekBar() {
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(200, 14));
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    dragging = true;
                    pct = clamp(e.getX());
                    repaint();
                }

                @Override public void mouseDragged(MouseEvent e) {
                    pct = clamp(e.getX());
                    repaint();
                }

                @Override public void mouseReleased(MouseEvent e) {
                    dragging = false;
                    pct = clamp(e.getX());
                    repaint();
                    if (onSeek != null) onSeek.accept(pct);
                }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        void setOnSeek(java.util.function.DoubleConsumer c) {
            onSeek = c;
        }

        boolean dragging() {
            return dragging;
        }

        void setPct(double p) {
            if (dragging) return;
            pct = Math.max(0, Math.min(1, p));
            repaint();
        }

        private double clamp(int x) {
            return Math.max(0, Math.min(1, x / (double) Math.max(1, getWidth())));
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int hh = 4;
            int y = (getHeight() - hh) / 2;
            g2.setColor(new Color(0x3B4B5C));
            g2.fillRoundRect(0, y, getWidth(), hh, hh, hh);
            int w = (int) (getWidth() * pct);
            g2.setColor(ACCENT);
            g2.fillRoundRect(0, y, w, hh, hh, hh);
            g2.setColor(Color.WHITE);
            int d = 10;
            g2.fillOval(Math.max(0, Math.min(getWidth() - d, w - d / 2)), (getHeight() - d) / 2, d, d);
            g2.dispose();
        }
    }

    /** 唱片：转起来的小圆盘 */
    static final class Disc extends JComponent {
        private double angle = 0;
        private boolean spin = false;
        private final Timer t;

        Disc() {
            setOpaque(false);
            t = new Timer(50, e -> {
                if (spin) {
                    angle += 0.05;
                    repaint();
                }
            });
            t.start();
        }

        void setSpin(boolean b) {
            spin = b;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int d = Math.min(getWidth(), getHeight()) - 2;
            if (d <= 4) {
                g2.dispose();
                return;
            }
            int x = (getWidth() - d) / 2;
            int y = (getHeight() - d) / 2;
            g2.setColor(new Color(0x0E141B));
            g2.fillOval(x, y, d, d);
            g2.setStroke(new BasicStroke(1.5f));
            g2.setColor(new Color(0x2A475E));
            for (int i = 1; i <= 3; i++) {
                int dd = d - i * 4;
                if (dd <= 4) break;
                g2.drawOval(x + (d - dd) / 2, y + (d - dd) / 2, dd, dd);
            }
            // 中间的音符，随播放轻微转动
            g2.rotate(angle, getWidth() / 2.0, getHeight() / 2.0);
            g2.setColor(ACCENT2);
            g2.fillOval(x + d / 4, y + d / 4, d / 2, d / 2);
            g2.setColor(new Color(0x0F1A24));
            int isz = Math.max(10, (int) (d * 0.34));
            Icons.of("note", new Color(0x0F1A24), isz).paintIcon(null, g2,
                    (getWidth() - isz) / 2, (getHeight() - isz) / 2);
            g2.dispose();
        }
    }

    /** 列表行：两行（标题 / 副标题）+ 时长；当前播放高亮 */
    static final class TrackRenderer extends JPanel implements javax.swing.ListCellRenderer<Track> {
        static final int LIB = 0, QUEUE = 1, SHEET = 2;

        private final int kind;
        private final JLabel t1 = new JLabel();
        private final JLabel t2 = new JLabel();
        private final JLabel dur = new JLabel();
        private boolean sel;

        TrackRenderer(int kind) {
            this.kind = kind;
            setLayout(new BorderLayout(10, 0));
            setOpaque(true);
            setBorder(new EmptyBorder(8, 10, 8, 10));

            JPanel left = new JPanel();
            left.setOpaque(false);
            left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
            t1.setFont(new Font(FONT_UI, Font.BOLD, 13));
            t2.setFont(new Font(FONT_UI, Font.PLAIN, 11));
            left.add(Box.createVerticalGlue());
            left.add(t1);
            left.add(t2);
            left.add(Box.createVerticalGlue());
            add(left, BorderLayout.CENTER);

            dur.setFont(new Font(FONT_UI, Font.PLAIN, 11));
            dur.setHorizontalAlignment(JLabel.RIGHT);
            add(dur, BorderLayout.EAST);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Track> list, Track t,
                                                      int index, boolean isSelected, boolean cellHasFocus) {
            sel = isSelected;
            t1.setText(t.title);
            String a = (t.artist == null || t.artist.trim().isEmpty()) ? "未知歌手" : t.artist;
            t2.setText(a + (t.album == null || t.album.isEmpty() ? "" : "  ·  " + t.album));
            dur.setText(t.dur > 0 ? fmtTime(t.dur) : "");
            // 正在播放：标题变蓝
            PcApp app = null;
            boolean now = false;
            if (list != null && list.getParent() != null) {
                // 通过反射拿不到 app，直接用静态弱引用
                now = nowPlayingPath != null && nowPlayingPath.equals(t.path);
            }
            if (now) {
                t1.setForeground(ACCENT);
                t2.setForeground(ACCENT2);
            } else {
                t1.setForeground(TEXT);
                t2.setForeground(DIM);
            }
            dur.setForeground(MUTED);
            setBackground(isSelected ? CARD_HI : BG);
            return this;
        }
    }

    /** 当前播放的路径，渲染时给高亮用（静态，全局只有一个播放器） */
    static volatile String nowPlayingPath = null;

    {
        // 定期把当前曲目同步给渲染器
        new Timer(800, e -> {
            Track t = player.current();
            nowPlayingPath = t == null ? null : t.path;
        }).start();
    }

    /** 歌单行 */
    static final class SheetRenderer extends JPanel implements javax.swing.ListCellRenderer<PcStore.Sheet> {
        private final JLabel t1 = new JLabel();
        private final JLabel t2 = new JLabel();

        SheetRenderer() {
            setLayout(new BorderLayout(8, 0));
            setOpaque(true);
            setBorder(new EmptyBorder(9, 12, 9, 12));
            JPanel left = new JPanel();
            left.setOpaque(false);
            left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
            t1.setFont(new Font(FONT_UI, Font.BOLD, 13));
            t2.setFont(new Font(FONT_UI, Font.PLAIN, 11));
            left.add(Box.createVerticalGlue());
            left.add(t1);
            left.add(t2);
            left.add(Box.createVerticalGlue());
            add(left, BorderLayout.CENTER);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends PcStore.Sheet> list,
                                                      PcStore.Sheet s, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            t1.setText(s.name);
            t1.setForeground(TEXT);
            t2.setText(s.tracks.size() + " 首");
            t2.setForeground(DIM);
            setBackground(isSelected ? CARD_HI : BG);
            return this;
        }
    }

    /** 小号描边按钮 */
    static final class SmallButton extends JButton {
        private boolean hover;

        SmallButton(String s) {
            super(s);
            setForeground(ACCENT);
            setFont(new Font(FONT_UI, Font.PLAIN, 11));
            setBorder(new EmptyBorder(6, 12, 6, 12));
            setContentAreaFilled(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(hover ? new Color(0x1D3346) : new Color(0x16222E));
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
            g2.setColor(ACCENT2);
            g2.setStroke(new BasicStroke(1f));
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 14, 14);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** 圆角描边 */
    static final class RoundedBorder extends javax.swing.border.AbstractBorder {
        private final Color c;
        private final int r;

        RoundedBorder(Color c, int r) {
            this.c = c;
            this.r = r;
        }

        @Override public void paintBorder(Component comp, Graphics g, int x, int y, int w, int h) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(c);
            g2.setStroke(new BasicStroke(1f));
            g2.drawRoundRect(x, y, w - 1, h - 1, r * 2, r * 2);
            g2.dispose();
        }

        @Override public Insets getBorderInsets(Component c) {
            return new Insets(r / 2, r / 2, r / 2, r / 2);
        }
    }
}
