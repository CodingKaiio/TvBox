package com.quick.tvbox.base;

import android.content.Context;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;

import androidx.core.os.HandlerCompat;
import androidx.multidex.MultiDexApplication;

import com.hjq.permissions.XXPermissions;
import com.orhanobut.hawk.Hawk;
import com.p2p.P2PClass;
import com.quick.tvbox.catvod.crawler.JsLoader;
import com.quick.tvbox.data.AppDataManager;
import com.quick.tvbox.quickjs.android.QuickJSLoader;
import com.quick.tvbox.server.ControlManager;
import com.quick.tvbox.server.WebController;
import com.quick.tvbox.ui.compose.image.TvBoxCoilLoader;
import com.quick.tvbox.util.EpgUtil;
import com.quick.tvbox.util.FileUtils;
import com.quick.tvbox.util.HawkConfig;
import com.quick.tvbox.util.LOG;
import com.quick.tvbox.util.LocaleHelper;
import com.quick.tvbox.util.OkGoHelper;
import com.quick.tvbox.util.SubtitleHelper;

public class App extends MultiDexApplication {
    private static App instance;
    private static P2PClass p;
    public static String burl;
    private static String dashData;
    private static WebController server = null;
    private final Handler handler;

    public App() {
        instance = this;
        handler = HandlerCompat.createAsync(Looper.getMainLooper());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        SubtitleHelper.initSubtitleColor(this);
        initParams();
        initLocale();
        OkGoHelper.init();
        XXPermissions.setCheckMode(false);
        EpgUtil.init();
        ControlManager.init(this);
        AppDataManager.init();
        FileUtils.cleanPlayerCache();
        QuickJSLoader.init();
        TvBoxCoilLoader.init(this);
    }

    public static P2PClass getp2p() {
        try {
            if (p == null) {
                p = new P2PClass(FileUtils.getExternalCachePath());
            }
            return p;
        } catch (Exception e) {
            LOG.e(e.toString());
            return null;
        }
    }

    private void initParams() {
        Hawk.init(this).build();
        Hawk.put(HawkConfig.DEBUG_OPEN, false);

        // 首页选项
        putDefault(HawkConfig.HOME_SHOW_SOURCE, true);
        putDefault(HawkConfig.HOME_SEARCH_POSITION, false);
        putDefault(HawkConfig.HOME_MENU_POSITION, true);
        putDefault(HawkConfig.HOME_REC, 1);
        putDefault(HawkConfig.HOME_REC_STYLE, true);
        putDefault(HawkConfig.HOME_NUM, 4);
        // 播放器选项（统一默认纯 Media3 ExoPlayer = 2）
        putDefault(HawkConfig.SHOW_PREVIEW, true);
        putDefault(HawkConfig.PLAY_SCALE, 0);
        putDefault(HawkConfig.BACKGROUND_PLAY_TYPE, 0);
        putDefault(HawkConfig.PLAY_TYPE, 2);
        // 系统选项
        putDefault(HawkConfig.HOME_LOCALE, 0);
        putDefault(HawkConfig.THEME_SELECT, 0);
        putDefault(HawkConfig.SEARCH_VIEW, 1);
        putDefault(HawkConfig.PARSE_WEBVIEW, true);
        putDefault(HawkConfig.DOH_URL, 0);
    }

    private void initLocale() {
        if (Hawk.get(HawkConfig.HOME_LOCALE, 0) == 0) {
            LocaleHelper.setLocale(App.this, "zh");
        } else {
            LocaleHelper.setLocale(App.this, "");
        }
    }

    public static App getInstance() {
        return instance;
    }

    public static Resources getRes() {
        String lang = Hawk.get(HawkConfig.HOME_LOCALE, 0) == 0 ? "zh" : "";
        Context localized = LocaleHelper.setLocale(instance, lang);
        return (localized != null ? localized : instance).getResources();
    }

    private void putDefault(String key, Object value) {
        if (!Hawk.contains(key)) {
            Hawk.put(key, value);
        }
    }

    @Override
    public void onTerminate() {
        super.onTerminate();
        JsLoader.load();
    }

    public void setDashData(String data) {
        dashData = data;
    }

    public String getDashData() {
        return dashData;
    }

    public static void startWebserver() {
        if (server != null) return;
        try {
            server = new WebController(12345);
            server.start(60000);
        } catch (Exception e) {
            LOG.e(e.toString());
            server = null;
        }
    }

    public static void post(Runnable runnable) {
        getInstance().handler.post(runnable);
    }

    public static void post(Runnable runnable, long delayMillis) {
        getInstance().handler.removeCallbacks(runnable);
        if (delayMillis >= 0) getInstance().handler.postDelayed(runnable, delayMillis);
    }
}
