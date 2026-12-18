package com.ygbao.xp;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "YgbaoHideWM";
    private static final String PKG = "cnpc.zyrf.zyygb";
    // uusafe 水印 Drawable / 暗色水印 SurfaceView
    private static final String WM_DRAWABLE = "com.uusafe.wrapper.model.s.d";
    private static final String WM_SURFACE = "com.uusafe.wrapper.model.s.c";

    // 只隐藏带日期（姓名+工号+日期）的 H5 水印，保留“信息仅用于个人核对”等提示
    private static final String JS =
        "(function(){" +
        "if(window.__lspHideWm)return;" +
        "window.__lspHideWm=true;" +
        "function hide(){" +
        "try{var els=document.querySelectorAll('.water-mark-text-copy');" +
        "for(var i=0;i<els.length;i++){var t=els[i].textContent||'';" +
        "if(/\\d{4}-\\d{2}-\\d{2}/.test(t)||/\\d{6,}/.test(t)){els[i].style.setProperty('display','none','important');}}" +
        "}catch(e){}}" +
        "hide();" +
        "setInterval(hide,300);" +
        "try{new MutationObserver(hide).observe(document.documentElement,{childList:true,subtree:true,characterData:true});}catch(e){}" +
        "})();";

    private final Set<String> hookedClients = new HashSet<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!PKG.equals(lpparam.packageName)) return;
        log("hooked package: " + lpparam.packageName);

        hookNativeWatermark(lpparam);
        hookWebView(lpparam);
    }

    /* ---------- App 层原生水印（uusafe） ---------- */

    private void hookNativeWatermark(final XC_LoadPackage.LoadPackageParam lpparam) {
        // 1) 亮色水印：uusafe 把 com.uusafe.wrapper.model.s.d 设为窗口 DecorView 的 foreground。
        //    拦截 View.onDrawForeground 即不再绘制该 Drawable，不影响其他 foreground。
        try {
            XposedHelpers.findAndHookMethod(View.class, "onDrawForeground", Canvas.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        View v = (View) param.thisObject;
                        Drawable fg = v.getForeground();
                        if (fg != null && WM_DRAWABLE.equals(fg.getClass().getName())) {
                            param.setResult(null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("hooked View.onDrawForeground");
        } catch (Throwable t) {
            log("onDrawForeground hook failed: " + t);
        }

        // 2) 暗色水印：uusafe 添加 class 为 s.c 的 SurfaceView 窗口（title = uu_wm）。
        //    在 WindowManagerImpl.addView 跳过，避免误伤同名的应用锁窗口（i.j/i.a）。
        try {
            XposedHelpers.findAndHookMethod("android.view.WindowManagerImpl", lpparam.classLoader,
                    "addView", View.class, ViewGroup.LayoutParams.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                View v = (View) param.args[0];
                                if (v != null && WM_SURFACE.equals(v.getClass().getName())) {
                                    log("skip dark watermark window " + v.getClass().getName());
                                    param.setResult(null);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            log("hooked WindowManagerImpl.addView");
        } catch (Throwable t) {
            log("WindowManagerImpl.addView hook failed: " + t);
        }
    }

    /* ---------- 网页层 H5 水印 ---------- */

    private void hookWebView(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(WebView.class, "loadUrl", String.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    final WebView wv = (WebView) param.thisObject;
                    injectDelayed(wv, 800, 2000, 4000, 8000);
                }
            });
        } catch (Throwable t) { log("loadUrl hook failed: " + t); }

        try {
            XposedHelpers.findAndHookMethod(WebView.class, "loadUrl", String.class, Map.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    final WebView wv = (WebView) param.thisObject;
                    injectDelayed(wv, 800, 2000, 4000, 8000);
                }
            });
        } catch (Throwable t) { log("loadUrl(Map) hook failed: " + t); }

        try {
            XposedHelpers.findAndHookMethod(WebView.class, "loadDataWithBaseURL",
                    String.class, String.class, String.class, String.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            final WebView wv = (WebView) param.thisObject;
                            injectDelayed(wv, 300, 1000, 2500);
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

        log("webview hooks installed");
    }

    private void hookWebViewClientClass(Class<?> cls) {
        try {
            XposedHelpers.findAndHookMethod(cls, "onPageFinished", WebView.class, String.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    WebView wv = (WebView) param.args[0];
                    injectDelayed(wv, 0, 300, 1000);
                }
            });
        } catch (Throwable t) { log("onPageFinished hook failed: " + t); }
        try {
            XposedHelpers.findAndHookMethod(cls, "onPageStarted", WebView.class, String.class, Bitmap.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    WebView wv = (WebView) param.args[0];
                    injectDelayed(wv, 500, 1500, 3000);
                }
            });
        } catch (Throwable t) { log("onPageStarted hook failed: " + t); }
    }

    private void hookConcreteClient(Class<?> c) {
        // 找具体类声明的 onPageFinished / onPageStarted，跳过已 hook 的 WebViewClient
        for (Class<?> cur = c; cur != null && cur != WebViewClient.class && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                cur.getDeclaredMethod("onPageFinished", WebView.class, String.class);
                String key = cur.getName() + "#onPageFinished";
                if (hookedClients.add(key)) {
                    XposedHelpers.findAndHookMethod(cur, "onPageFinished", WebView.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            WebView wv = (WebView) param.args[0];
                            injectDelayed(wv, 0, 300, 1000);
                        }
                    });
                    log("hooked concrete " + key);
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
                            WebView wv = (WebView) param.args[0];
                            injectDelayed(wv, 500, 1500, 3000);
                        }
                    });
                    log("hooked concrete " + key);
                }
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) { log("concrete onPageStarted hook failed: " + t); }
        }
    }

    private void injectDelayed(final WebView wv, final long... delays) {
        if (wv == null) return;
        wv.post(new Runnable() {
            @Override
            public void run() {
                try {
                    wv.evaluateJavascript(JS, null);
                } catch (Throwable ignored) {
                }
            }
        });
        for (long d : delays) {
            if (d <= 0) continue;
            wv.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        wv.evaluateJavascript(JS, null);
                    } catch (Throwable ignored) {
                    }
                }
            }, d);
        }
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }
}
