package com.dfy.rustplayer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 用内置 WebView 打开一个「必须登录才给看」的页面，把真实媒体地址抓出来。
 *
 * 为什么要这么干：微信视频号（channels.weixin.qq.com）是 Vue SPA，
 * 页面数据走 worker RPC + 登录态签名，纯 HTTP 抓 HTML 拿不到任何可播地址。
 * 但在 WebView 里它就是一个普通网页：登录一次之后，浏览器自己会去请求
 * 真正的视频流，我们只要在那一瞬间把 URL 截下来。
 *
 * 两条腿走路：
 *   1) shouldInterceptRequest —— 网络层直接拦，最准，重定向后的地址也拿得到
 *   2) onPageFinished 后读 performance.getEntriesByType('resource') —— 兜底，
 *      有些流是 Web Worker / MediaSource 里发的，网络层拦不到但性能条目里有
 *
 * 调用必须在 UI 线程。回调也在 UI 线程。
 */
public final class WebGrab {

    public interface Callback {
        /** url = 抓到的媒体地址；title = 尽力从页面里读到的标题（可能为空） */
        void onFound(String url, String title);

        void onFail(String msg);
    }

    /** 视频号网页版只认桌面浏览器：移动 UA 下二维码那块不渲染 */
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /** 太小的分片不要（视频号的流有 2 秒一个的 ts，取第一个完整 mp4/m4a 更好） */
    private static final Pattern MEDIA = Pattern.compile(
            "(?i)\\.(mp4|m4a|mp3|m3u8|flv|webm|aac)(\\?|$)|"
                    + "googlevideo\\.com/videoplayback|"
                    + "finder\\.video\\.qq\\.com|"
                    + "sns-video-|"
                    + "/playwm|/play\\?");

    private static final Pattern TS_SEG = Pattern.compile("(?i)\\.ts(\\?|$)");

    private final Activity act;
    private final String pageUrl;
    private final int timeoutMs;
    private final Callback cb;

    private Dialog dlg;
    private WebView wv;
    private TextView tvTip;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Set<String> seen = new LinkedHashSet<>();
    private boolean done;

    private WebGrab(Activity act, String pageUrl, int timeoutMs, Callback cb) {
        this.act = act;
        this.pageUrl = pageUrl;
        this.timeoutMs = timeoutMs;
        this.cb = cb;
    }

    public static void grab(Activity act, String pageUrl, int timeoutSec, Callback cb) {
        new WebGrab(act, pageUrl, Math.max(8, timeoutSec) * 1000, cb).start();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void start() {
        if (act.isFinishing()) {
            cb.onFail("界面已经关了");
            return;
        }

        dlg = new Dialog(act, android.R.style.Theme_Translucent_NoTitleBar);
        dlg.setCancelable(true);

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.grad(act, Ui.CARD, 0xFF16232F, 16));
        int pad = Ui.dp(act, 14);
        box.setPadding(pad, pad, pad, pad);

        tvTip = Ui.text(act, "正在用内置浏览器打开页面…", 12.5f, Ui.DIM);
        box.addView(tvTip);

        FrameLayout holder = new FrameLayout(act);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(act, 260));
        hl.topMargin = Ui.dp(act, 10);
        box.addView(holder, hl);

        TextView cancel = Ui.text(act, "取消", 13f, Ui.ACCENT);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, Ui.dp(act, 12), 0, Ui.dp(act, 4));
        cancel.setOnClickListener(v -> finish(null, null, "你取消了"));
        box.addView(cancel);

        wv = new WebView(act);
        holder.addView(wv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // 要抓的页面（视频号 / YouTube）都是按桌面浏览器做的：
        // 用移动 UA 会进移动端分支，页面干脆不给可播地址
        s.setUserAgentString(DESKTOP_UA);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 视频在抓取窗口里会自己放出声，直接把整个 WebView 静音
        wv.setSoundEffectsEnabled(false);
        try {
            wv.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        } catch (Throwable ignore) {
        }

        // 登录态：让 WebView 自己带 CookieManager 里的 cookie
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                try {
                    String u = req.getUrl().toString();
                    consider(u);
                } catch (Throwable ignore) {
                }
                return null; // 不拦内容，照常加载
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                ui.postDelayed(() -> harvest(view, "页面已加载"), 1200);
                // 再等一轮：有些流是点了播放才请求的
                ui.postDelayed(() -> harvest(view, "再找一次"), 4000);
            }
        });

        dlg.setOnDismissListener(d -> {
            if (!done) finish(null, null, "窗口被关了");
        });

        FrameLayout root = new FrameLayout(act);
        root.setPadding(Ui.dp(act, 16), Ui.dp(act, 60), Ui.dp(act, 16), Ui.dp(act, 60));
        root.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(root);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.55f;
            w.setAttributes(lp);
        }
        dlg.show();

        ui.postDelayed(() -> {
            if (!done) {
                if (seen.isEmpty()) {
                    finish(null, null, "等了 " + (timeoutMs / 1000) + " 秒没抓到媒体流。"
                            + "可能需要先在这个窗口里登录/点一下播放；也可能是这条链接本身没有视频。");
                } else {
                    finish(best(), null, null);
                }
            }
        }, timeoutMs);

        wv.loadUrl(pageUrl);
    }

    /** 网络层拦到一个候选地址 */
    private void consider(String u) {
        if (u == null || u.length() < 12) return;
        if (seen.contains(u)) return;
        if (MEDIA.matcher(u).find()) {
            seen.add(u);
            if (tvTip != null) tvTip.setText("抓到候选地址，等它加载完…");
            // 第一个命中的通常就是主视频流，但给页面 1.5 秒再补一个更准的
            ui.postDelayed(() -> finish(best(), null, null), 1500);
        } else if (TS_SEG.matcher(u).find()) {
            seen.add(u);
        }
    }

    /** 页面里读 performance 资源条目 */
    private void harvest(WebView view, String why) {
        if (done || view == null) return;
        final String js = "(function(){try{"
                + "var a=performance.getEntriesByType('resource')||[];"
                + "var o=[];for(var i=0;i<a.length;i++){o.push(a[i].name);}"
                + "var v=document.querySelectorAll('video');"
                + "for(var j=0;j<v.length;j++){o.push('VIDEO_SRC:'+(v.currentSrc||v.src||''));}"
                + "var t=document.title||'';"
                + "return JSON.stringify({u:o,t:t});"
                + "}catch(e){return ''}})()";
        view.evaluateJavascript(js, value -> {
            if (done || value == null || value.length() < 4) return;
            try {
                int ti = value.indexOf("\"t\":\"");
                if (ti > 0) {
                    int te = value.indexOf('"', ti + 5);
                    if (te > ti) lastTitle = value.substring(ti + 5, te).trim();
                }
                int i = 0;
                while ((i = value.indexOf("\"", i)) >= 0) {
                    int j = value.indexOf("\"", i + 1);
                    if (j < 0) break;
                    String u = value.substring(i + 1, j);
                    if (u.startsWith("VIDEO_SRC:")) {
                        u = u.substring(10);
                        if (u.startsWith("http")) consider(u);
                    } else if (u.startsWith("http")) {
                        consider(u);
                    }
                    i = j + 1;
                }
            } catch (Throwable ignore) {
            }
        });
    }

    private volatile String lastTitle = "";

    /** 在候选里挑一个最像主流的 */
    private String best() {
        String best = null;
        int bestScore = -1;
        for (String u : seen) {
            int sc = 0;
            String lu = u.toLowerCase();
            if (lu.contains(".m3u8")) sc += 30;
            if (lu.contains(".mp4")) sc += 25;
            if (lu.contains(".m4a")) sc += 24;
            if (lu.contains("googlevideo")) sc += 28;
            if (lu.contains("finder.video.qq.com")) sc += 28;
            if (lu.contains("sns-video")) sc += 26;
            if (lu.contains("playwm")) sc += 10;
            if (TS_SEG.matcher(lu).find()) sc -= 20;
            if (lu.contains("mime_type=video")) sc += 22;   // YouTube
            if (lu.contains("mime_type=audio")) sc += 26;
            if (u.length() > best.length() + 40) sc += 1;
            if (sc > bestScore) {
                bestScore = sc;
                best = u;
            }
        }
        return best;
    }

    private void finish(String url, String title, String err) {
        if (done) return;
        done = true;
        ui.removeCallbacksAndMessages(null);
        try {
            if (wv != null) {
                wv.stopLoading();
                ViewGroup parent = (ViewGroup) wv.getParent();
                if (parent != null) parent.removeView(wv);
                wv.destroy();
            }
        } catch (Throwable ignore) {
        }
        try {
            if (dlg != null && dlg.isShowing()) dlg.dismiss();
        } catch (Throwable ignore) {
        }
        if (url != null && !url.isEmpty()) {
            String t = (title == null || title.isEmpty()) ? lastTitle : title;
            cb.onFound(url, t == null ? "" : t);
        } else {
            cb.onFail(err == null ? "没抓到媒体地址" : err);
        }
    }

    /** 清掉所有站点 Cookie（退出登录用） */
    public static void logout() {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
        } catch (Throwable ignore) {
        }
    }

    /** 有没有可能已经登录过（只看有没有 key） */
    public static boolean hasCookie() {
        try {
            String c = CookieManager.getInstance().getCookie("https://channels.weixin.qq.com");
            if (c == null || c.length() < 8) return false;
            // 登录前页面自己也会种不少 cookie（lang / deviceid 之类），
            // 只判长度会把「没登录」误报成「已登录」。这里只认登录态那几个。
            String low = c.toLowerCase();
            return low.contains("sessionid") || low.contains("wxuin") || low.contains("bizuin")
                    || low.contains("session_key") || low.contains("wxfed");
        } catch (Throwable t) {
            return false;
        }
    }
}
