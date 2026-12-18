package com.ygbao.xp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "YgbaoHideWM";
    private static final String PKG = "cnpc.zyrf.zyygb";
    private static final String PREFS = "ygbao_tweaks";
    private static final String KEY_HIDE = "hide_watermark";
    private static final String BRIDGE_NAME = "__lspNative";

    // uusafe 水印 Drawable / 暗色水印 SurfaceView
    private static final String WM_DRAWABLE = "com.uusafe.wrapper.model.s.d";
    private static final String WM_SURFACE = "com.uusafe.wrapper.model.s.c";

    private static volatile boolean hideEnabled = true;
    private static final Set<View> foregroundViews = newSet();
    private static final Set<View> surfaceWindows = newSet();
    private static final Set<WebView> webViews = newSet();

    private static final String JS = """
        (function(){
          var on0 = (window.__lspHideState !== false);
          if (window.__lspSetHide) { window.__lspSetHide(on0); return; }
          window.__lspHideWm = on0;
          function marked(el){
            var t = el.textContent || '';
            return /\\d{4}-\\d{2}-\\d{2}/.test(t) || /\\d{6,}/.test(t);
          }
          function apply(on){
            window.__lspHideWm = !!on;
            var els = document.querySelectorAll('.water-mark-text-copy');
            for (var i=0; i<els.length; i++) {
              var el = els[i];
              if (!marked(el)) continue;
              if (on) {
                if (el.getAttribute('data-lsp-display') === null) {
                  el.setAttribute('data-lsp-display', el.style.display || '');
                }
                el.style.setProperty('display','none','important');
              } else {
                var d = el.getAttribute('data-lsp-display');
                el.style.removeProperty('display');
                if (d) el.style.display = d;
                el.removeAttribute('data-lsp-display');
              }
            }
            var c = document.getElementById('lsp-hide-wm-cb');
            if (c) {
              var want = on ? '✓' : '';
              if (c.textContent !== want) c.textContent = want;
              var aria = on ? 'true' : 'false';
              if (c.getAttribute('aria-checked') !== aria) c.setAttribute('aria-checked', aria);
            }
          }
          function ensureCheckbox(){
            var scan = document.querySelector('.van-nav-bar__right .van-icon-scan');
            if (!scan) return;
            var old = document.getElementById('lsp-hide-wm-cb');
            var sr = scan.getBoundingClientRect();
            if (old) {
              var want = window.__lspHideWm ? '✓' : '';
              if (old.textContent !== want) old.textContent = want;
              var aria = window.__lspHideWm ? 'true' : 'false';
              if (old.getAttribute('aria-checked') !== aria) old.setAttribute('aria-checked', aria);
              return;
            }
            var host = scan.parentElement;
            if (!host) return;
            if (getComputedStyle(host).position === 'static') host.style.position = 'relative';
            var hr = host.getBoundingClientRect();
            var left = sr.left - hr.left - host.clientLeft - 30;
            var top = sr.top - hr.top - host.clientTop;
            var cb = document.createElement('span');
            cb.id = 'lsp-hide-wm-cb';
            cb.setAttribute('role', 'checkbox');
            cb.setAttribute('aria-checked', window.__lspHideWm ? 'true' : 'false');
            cb.textContent = window.__lspHideWm ? '✓' : '';
            cb.style.cssText = 'width:22px !important;height:22px !important;margin:0 !important;padding:0 !important;position:absolute !important;left:' + left + 'px;top:' + top + 'px;z-index:2147483647 !important;box-sizing:border-box !important;border:2px solid #ff7918 !important;border-radius:4px !important;background:transparent !important;color:#ff7918 !important;font-size:18px !important;line-height:18px !important;text-align:center !important;font-weight:bold !important;cursor:pointer !important;';
            cb.addEventListener('click', function(e){
              e.preventDefault(); e.stopPropagation();
              var on = !window.__lspHideWm;
              apply(on);
              try { if (window.__lspNative && window.__lspNative.setHide) window.__lspNative.setHide(on); } catch(e2) {}
            });
            host.insertBefore(cb, scan);
          }
          window.__lspSetHide = function(on){
            apply(on);
            ensureCheckbox();
          };
          window.__lspSetHide(on0);
          setInterval(function(){ ensureCheckbox(); apply(window.__lspHideWm); }, 1500);
        })();
        """;

    private final Set<String> hookedClients = new HashSet<>();
    private final Set<WebView> bridged = newSet();

    @SuppressWarnings("unchecked")
    private static <T> Set<T> newSet() {
        return Collections.newSetFromMap(new WeakHashMap<T, Boolean>());
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!PKG.equals(lpparam.packageName)) return;

        // 读取上次开关状态
        try {
            XposedHelpers.findAndHookMethod("android.app.Application", lpparam.classLoader,
                    "attach", Context.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Context ctx = (Context) param.args[0];
                                hideEnabled = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                                        .getBoolean(KEY_HIDE, true);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("application attach hook failed: " + t);
        }

        hookNativeWatermark(lpparam);
        hookWebView(lpparam);
    }

    /* ---------- App 层原生水印（uusafe） ---------- */

    private void hookNativeWatermark(final XC_LoadPackage.LoadPackageParam lpparam) {
        // 1) 亮色水印：uusafe 把 com.uusafe.wrapper.model.s.d 设为窗口的 foreground。
        try {
            XposedHelpers.findAndHookMethod(View.class, "onDrawForeground", Canvas.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        View v = (View) param.thisObject;
                        Drawable fg = v.getForeground();
                        if (fg != null && WM_DRAWABLE.equals(fg.getClass().getName())) {
                            foregroundViews.add(v);
                            if (hideEnabled) param.setResult(null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("onDrawForeground hook failed: " + t);
        }

        // 2) 暗色水印：uusafe 添加 class 为 s.c 的 SurfaceView 窗口（title = uu_wm）。
        //    保留窗口但按开关设置可见性，以便随时显示/隐藏。
        try {
            XposedHelpers.findAndHookMethod("android.view.WindowManagerImpl", lpparam.classLoader,
                    "addView", View.class, ViewGroup.LayoutParams.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View v = (View) param.args[0];
                                if (v != null && WM_SURFACE.equals(v.getClass().getName())) {
                                    surfaceWindows.add(v);
                                    v.setVisibility(hideEnabled ? View.GONE : View.VISIBLE);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("WindowManagerImpl.addView hook failed: " + t);
        }

        // 防止 uusafe 之后重新把暗色水印窗口设为可见
        try {
            XposedHelpers.findAndHookMethod(View.class, "setVisibility", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        View v = (View) param.thisObject;
                        if (WM_SURFACE.equals(v.getClass().getName())) {
                            surfaceWindows.add(v);
                            if (hideEnabled) param.args[0] = View.GONE;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("setVisibility hook failed: " + t);
        }
    }

    /* ---------- 网页层 H5 水印 ---------- */

    private void hookWebView(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(WebView.class, "loadUrl", String.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    injectDelayed((WebView) param.thisObject, 800, 2000, 4000);
                }
            });
        } catch (Throwable t) { log("loadUrl hook failed: " + t); }

        try {
            XposedHelpers.findAndHookMethod(WebView.class, "loadUrl", String.class, Map.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    injectDelayed((WebView) param.thisObject, 800, 2000, 4000);
                }
            });
        } catch (Throwable t) { log("loadUrl(Map) hook failed: " + t); }

        try {
            XposedHelpers.findAndHookMethod(WebView.class, "loadDataWithBaseURL",
                    String.class, String.class, String.class, String.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            injectDelayed((WebView) param.thisObject, 300, 1000, 2500);
                        }
                    });
        } catch (Throwable t) { log("loadDataWithBaseURL hook failed: " + t); }

        // 基础 WebViewClient 方法（若客户端调用 super 即生效）
        hookWebViewClientClass(WebViewClient.class);

        // 捕获自定义 WebViewClient（覆盖但不调用 super 的情况）
        try {
            XposedHelpers.findAndHookMethod(WebView.class, "setWebViewClient", WebViewClient.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    WebViewClient c = (WebViewClient) param.args[0];
                    if (c != null) {
                        try {
                            hookConcreteClient(c.getClass());
                        } catch (Throwable t) {
                            log("hookConcreteClient failed: " + t);
                        }
                    }
                }
            });
        } catch (Throwable t) { log("setWebViewClient hook failed: " + t); }
    }

    private void injectDelayed(final WebView wv, final long... delays) {
        if (wv == null) return;
        webViews.add(wv);
        wv.post(new Runnable() {
            @Override
            public void run() {
                injectJS(wv);
            }
        });
        for (long d : delays) {
            if (d <= 0) continue;
            wv.postDelayed(new Runnable() {
                @Override
                public void run() {
                    injectJS(wv);
                }
            }, d);
        }
    }

    private void injectJS(final WebView wv) {
        try {
            webViews.add(wv);
            if (bridged.add(wv)) {
                try {
                    wv.addJavascriptInterface(new HideBridge(wv.getContext()), BRIDGE_NAME);
                } catch (Throwable ignored) {
                }
            }
            wv.evaluateJavascript("window.__lspHideState=" + hideEnabled + ";" + JS, null);
        } catch (Throwable ignored) {
        }
    }

    public static class HideBridge {
        private final Context ctx;
        HideBridge(Context ctx) {
            this.ctx = ctx;
        }
        @JavascriptInterface
        public void setHide(final boolean on) {
            try {
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        applyHideEnabled(ctx, on);
                    }
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private static void applyHideEnabled(Context ctx, boolean on) {
        hideEnabled = on;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_HIDE, on).apply();
        } catch (Throwable ignored) {
        }
        for (View v : new ArrayList<>(foregroundViews)) {
            try { v.invalidate(); } catch (Throwable ignored) { }
        }
        for (View v : new ArrayList<>(surfaceWindows)) {
            try { v.setVisibility(on ? View.GONE : View.VISIBLE); } catch (Throwable ignored) { }
        }
        for (WebView wv : new ArrayList<>(webViews)) {
            try {
                wv.evaluateJavascript("window.__lspSetHide && window.__lspSetHide(" + on + ")", null);
            } catch (Throwable ignored) {
            }
        }
    }

    private void hookWebViewClientClass(Class<?> cls) {
        try {
            XposedHelpers.findAndHookMethod(cls, "onPageFinished", WebView.class, String.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    injectDelayed((WebView) param.args[0], 0, 300, 1000);
                }
            });
        } catch (Throwable t) { log("onPageFinished hook failed: " + t); }
        try {
            XposedHelpers.findAndHookMethod(cls, "onPageStarted", WebView.class, String.class, Bitmap.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    injectDelayed((WebView) param.args[0], 500, 1500, 3000);
                }
            });
        } catch (Throwable t) { log("onPageStarted hook failed: " + t); }
    }

    private void hookConcreteClient(Class<?> c) {
        for (Class<?> cur = c; cur != null && cur != WebViewClient.class && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                cur.getDeclaredMethod("onPageFinished", WebView.class, String.class);
                String key = cur.getName() + "#onPageFinished";
                if (hookedClients.add(key)) {
                    XposedHelpers.findAndHookMethod(cur, "onPageFinished", WebView.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            injectDelayed((WebView) param.args[0], 0, 300, 1000);
                        }
                    });
                }
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) { log("concrete onPageFinished hook failed: " + t); }
            try {
                cur.getDeclaredMethod("onPageStarted", WebView.class, String.class, Bitmap.class);
                String key = cur.getName() + "#onPageStarted";
                if (hookedClients.add(key)) {
                    XposedHelpers.findAndHookMethod(cur, "onPageStarted", WebView.class, String.class, Bitmap.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            injectDelayed((WebView) param.args[0], 500, 1500, 3000);
                        }
                    });
                }
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) { log("concrete onPageStarted hook failed: " + t); }
        }
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }
}
