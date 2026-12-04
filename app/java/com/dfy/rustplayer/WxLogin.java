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
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.OutputStream;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 视频号登录窗：内置浏览器打开 channels.weixin.qq.com，用微信扫码登录。
 *
 * 登录态直接落在系统 WebView 的 CookieManager 里（App 内持久化），
 * 之后 WebGrab 抓流时浏览器自动带上，不需要用户复制粘贴任何 Cookie。
 *
 * 说明（App 里也会如实显示）：这是微信官方网页版的登录，不是破解。
 * 视频号本身没有对第三方开放的接口，这是唯一合法且能用的路子。
 */
public final class WxLogin {

    public interface Callback {
        void onDone(boolean loggedIn);
    }

    private static final String HOME = "https://channels.weixin.qq.com/login.html";

    /** 视频号网页版只认桌面浏览器：移动 UA 下二维码那块不渲染 */
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";


    private WxLogin() {
    }

    public static void show(Activity act, Callback cb) {
        Dialog dlg = new Dialog(act, android.R.style.Theme_Translucent_NoTitleBar);
        dlg.setCancelable(true);

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.grad(act, Ui.CARD, 0xFF16232F, 16));

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(act, 14), Ui.dp(act, 12), Ui.dp(act, 10), Ui.dp(act, 8));

        TextView t = Ui.title(act, "登录视频号", 15);
        top.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView saveQr = Ui.text(act, "存二维码", 12.5f, 0xFF7FE3FF);
        saveQr.setPadding(Ui.dp(act, 10), Ui.dp(act, 6), Ui.dp(act, 10), Ui.dp(act, 6));
        top.addView(saveQr);

        TextView close = Ui.text(act, "完成", 13f, Ui.ACCENT);
        close.setPadding(Ui.dp(act, 12), Ui.dp(act, 6), Ui.dp(act, 8), Ui.dp(act, 6));
        top.addView(close);
        box.addView(top);

        TextView tip = Ui.text(act, "视频号没有对第三方 App 开放的接口，只能走微信官方网页版扫码登录。"
                        + "\n注意：这个二维码必须用「另一台设备」上的微信扫。"
                        + "同一台手机存图再进相册扫，会被微信风控直接拦住，登不上去。"
                        + "\n如果你只有这一台手机：这个功能用不了，换个平台吧（B站/快手/小红书）。",
                11.5f, Ui.DIM);
        tip.setPadding(Ui.dp(act, 14), 0, Ui.dp(act, 14), Ui.dp(act, 8));
        box.addView(tip);

        final WebView wv = new WebView(act);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        box.addView(wv, wl);

        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // 必须伪装成桌面 Chrome：视频号网页版是给电脑浏览器做的，
        // 移动 UA 下页面走移动端分支，二维码那一块直接不渲染。
        s.setUserAgentString(DESKTOP_UA);
        try {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        } catch (Throwable ignore) {
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);

        final Handler ui = new Handler(Looper.getMainLooper());
        final boolean[] closed = {false};

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                super.onPageFinished(v, url);
                if (WebGrab.hasCookie()) {
                    tip.setText("看起来已经登录了，点右上角「完成」就行。");
                    tip.setTextColor(Ui.ACCENT);
                }
            }

            @Override
            public void onReceivedError(WebView v, int errCode, String desc, String failingUrl) {
                super.onReceivedError(v, errCode, desc, failingUrl);
                tip.setText("页面打不开（" + desc + "）。视频号网页版有时会限流，过一会儿再试。");
                tip.setTextColor(0xFFFF6B6B);
            }
        });

        // 轮询登录态：拿到 cookie 就把提示变绿
        final Runnable poll = new Runnable() {
            @Override
            public void run() {
                if (closed[0]) return;
                if (WebGrab.hasCookie()) {
                    tip.setText("已登录，点右上角「完成」开始用。");
                    tip.setTextColor(Ui.ACCENT);
                }
                ui.postDelayed(this, 1500);
            }
        };
        ui.postDelayed(poll, 1500);

        Runnable closeAll = () -> {
            if (closed[0]) return;
            closed[0] = true;
            ui.removeCallbacksAndMessages(null);
            boolean ok = WebGrab.hasCookie();
            try {
                cm.flush();
            } catch (Throwable ignore) {
            }
            try {
                ViewGroup p = (ViewGroup) wv.getParent();
                if (p != null) p.removeView(wv);
                wv.destroy();
            } catch (Throwable ignore) {
            }
            try {
                if (dlg.isShowing()) dlg.dismiss();
            } catch (Throwable ignore) {
            }
            cb.onDone(ok);
        };

        saveQr.setOnClickListener(v -> saveQrToGallery(act, wv, tip));
        close.setOnClickListener(v -> closeAll.run());
        dlg.setOnDismissListener(d -> closeAll.run());

        FrameLayout root = new FrameLayout(act);
        root.setPadding(Ui.dp(act, 10), Ui.dp(act, 40), Ui.dp(act, 10), Ui.dp(act, 40));
        root.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.setContentView(root);

        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.6f;
            w.setAttributes(lp);
        }
        dlg.show();
        wv.loadUrl(HOME);
    }

    /** 只找页面里"正方形、够大"的 canvas，那就是二维码本身 */
    private static final String JS_QR = "(function(){"
            + "var cs=document.querySelectorAll('canvas');"
            + "for(var i=0;i<cs.length;i++){"
            + "var c=cs[i];if(c.width>=100&&c.height>=100&&Math.abs(c.width-c.height)<10){"
            + "try{return c.toDataURL('image/png');}catch(e){}}"
            + "}"
            + "return '';})()";

    /** 先把页面里的二维码 canvas 导出存相册；拿不到再退回整页截图 */
    private static void saveQrToGallery(Activity act, WebView wv, TextView tip) {
        wv.evaluateJavascript(JS_QR, ret -> {
            String dataUrl = null;
            try {
                if (ret != null && ret.length() > 64) {
                    String r = ret.trim();
                    if (r.startsWith("\"") && r.endsWith("\"")) r = r.substring(1, r.length() - 1);
                    r = r.replace("\\/", "/");
                    if (r.startsWith("data:image")) dataUrl = r;
                }
            } catch (Throwable ignore) {
            }
            if (dataUrl != null) {
                if (saveDataUrl(act, dataUrl, tip)) return;
            }
            savePageShot(act, wv, tip);
        });
    }

    /** 直接把 data:image/png;base64,... 写进相册 */
    private static boolean saveDataUrl(Activity act, String dataUrl, TextView tip) {
        try {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return false;
            byte[] bin = android.util.Base64.decode(
                    dataUrl.substring(comma + 1), android.util.Base64.DEFAULT);
            if (bin.length < 512) return false;
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "wx_qr_" + System.currentTimeMillis() + ".png");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/音乐盒");
            }
            Uri u = act.getContentResolver()
                    .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u == null) return false;
            try (OutputStream os = act.getContentResolver().openOutputStream(u)) {
                if (os == null) return false;
                os.write(bin);
                os.flush();
            }
            tip.setText("二维码已存进相册（Pictures/音乐盒）。\n"
                    + "打开微信 → 扫一扫 → 右下角「相册」→ 选这张图就登上了。");
            tip.setTextColor(0xFF3DDC97);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 兜底：整页截图（二维码没渲染成 canvas 时用这个） */
    private static void savePageShot(Activity act, WebView wv, TextView tip) {
        Bitmap bmp = null;
        try {
            int w = wv.getWidth(), h = wv.getHeight();
            if (w <= 0 || h <= 0) {
                tip.setText("页面还没加载出来，等二维码显示出来再点。");
                tip.setTextColor(0xFFFFC65C);
                return;
            }
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            wv.draw(new Canvas(bmp));

            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "wx_qr_" + System.currentTimeMillis() + ".png");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/音乐盒");
            }
            Uri u = act.getContentResolver()
                    .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new Exception("相册不让写");
            try (OutputStream os = act.getContentResolver().openOutputStream(u)) {
                if (os == null) throw new Exception("打不开相册文件");
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.flush();
            }
            tip.setText("二维码已存到相册（Pictures/音乐盒）。\n"
                    + "现在打开微信 → 扫一扫 → 右下角「相册」→ 选这张图，就能登录。");
            tip.setTextColor(0xFF3DDC97);
        } catch (Throwable t) {
            tip.setText("存图失败：" + t.getMessage() + "\n（也可以直接截屏，微信扫一扫 → 相册选那张截图）");
            tip.setTextColor(0xFFFF6B6B);
        } finally {
            if (bmp != null) bmp.recycle();
        }
    }
}
