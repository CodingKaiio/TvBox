package com.quick.tvbox.catvod.crawler;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.lzy.okgo.OkGo;
import com.quick.tvbox.base.App;
import com.quick.tvbox.util.MD5;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dalvik.system.DexClassLoader;
import okhttp3.Response;

public class JarLoader {
    private final ConcurrentHashMap<String, DexClassLoader> classLoaders = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Method> proxyMethods = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Spider> spiders = new ConcurrentHashMap<>();
    private volatile String recentJarKey = "";

    public boolean load(String cache) {
        spiders.clear();
        recentJarKey = "main";
        proxyMethods.clear();
        classLoaders.clear();
        return loadClassLoader(cache, "main");
    }

    public boolean isMainLoaded() {
        return classLoaders.containsKey("main");
    }

    private boolean loadClassLoader(String jar, String key) {
        boolean success = false;
        try {
            File cacheDir = new File(App.getInstance().getCacheDir().getAbsolutePath() + "/catvod_csp");
            if (!cacheDir.exists()) {
                cacheDir.mkdirs();
            }
            // Android 14+ (targetSdk >= 34) 动态代码加载安全要求只读权限；
            // 不改写 csp.jar 字节码，保证含 DexNative C++ JNI 加固壳的第三方 csp.jar 原生注册与内存解密正常执行
            File jarFile = new File(jar);
            if (jarFile.exists()) {
                jarFile.setReadOnly();
            }
            DexClassLoader classLoader = new DexClassLoader(jar, cacheDir.getAbsolutePath(), null, App.getInstance().getClassLoader());
            int count = 0;
            do {
                try {
                    Class<?> classInit = loadSpiderClass(classLoader, "Init");
                    if (classInit != null) {
                        Method method = classInit.getMethod("init", Context.class);
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            method.invoke(null, App.getInstance());
                        } else {
                            final Throwable[] errHolder = new Throwable[1];
                            CountDownLatch latch = new CountDownLatch(1);
                            new Handler(Looper.getMainLooper()).post(() -> {
                                try {
                                    method.invoke(null, App.getInstance());
                                } catch (Throwable t) {
                                    errHolder[0] = t;
                                } finally {
                                    latch.countDown();
                                }
                            });
                            latch.await(8, TimeUnit.SECONDS);
                            if (errHolder[0] != null) {
                                throw errHolder[0];
                            }
                        }
                        System.out.println("自定义爬虫代码加载成功!");
                        success = true;
                        try {
                            Class<?> proxy = loadSpiderClass(classLoader, "Proxy");
                            if (proxy != null) {
                                Method mth = proxy.getMethod("proxy", Map.class);
                                proxyMethods.put(key, mth);
                            }
                        } catch (Throwable ignored) {
                        }
                        break;
                    }
                    Thread.sleep(200);
                } catch (Throwable th) {
                    th.printStackTrace();
                }
                count++;
            } while (count < 5);

            if (success) {
                classLoaders.put(key, classLoader);
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return success;
    }

    private Class<?> loadSpiderClass(DexClassLoader classLoader, String simpleOrSubName) {
        try {
            return classLoader.loadClass("com.github.catvod.spider." + simpleOrSubName);
        } catch (ClassNotFoundException e) {
            try {
                return classLoader.loadClass("com.quick.tvbox.catvod.spider." + simpleOrSubName);
            } catch (ClassNotFoundException ignored) {
                return null;
            }
        }
    }

    private Class<?> loadParserClass(DexClassLoader classLoader, String clsKey) {
        try {
            return classLoader.loadClass("com.github.catvod.parser." + clsKey);
        } catch (ClassNotFoundException e) {
            try {
                return classLoader.loadClass("com.quick.tvbox.catvod.parser." + clsKey);
            } catch (ClassNotFoundException ignored) {
                return null;
            }
        }
    }

    private DexClassLoader loadJarInternal(String jar, String md5, String key) {
        if (classLoaders.containsKey(key)) {
            return classLoaders.get(key);
        }
        File cache = new File(App.getInstance().getFilesDir().getAbsolutePath() + "/" + key + ".jar");
        if (!md5.isEmpty()) {
            if (cache.exists() && MD5.getFileMd5(cache).equalsIgnoreCase(md5)) {
                loadClassLoader(cache.getAbsolutePath(), key);
                return classLoaders.get(key);
            }
        }
        try {
            Response response = OkGo.<File>get(jar).execute();
            if (response.body() == null) {
                return null;
            }
            InputStream is = response.body().byteStream();
            if (cache.exists()) {
                cache.setWritable(true);
                cache.delete();
            }
            OutputStream os = new FileOutputStream(cache);
            try {
                byte[] buffer = new byte[4096];
                int length;
                while ((length = is.read(buffer)) > 0) {
                    os.write(buffer, 0, length);
                }
            } finally {
                try {
                    is.close();
                    os.close();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
            loadClassLoader(cache.getAbsolutePath(), key);
            return classLoaders.get(key);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    public Spider getSpider(String key, String cls, String ext, String jar) {
        String clsKey = cls.replace("csp_", "");
        String jarUrl = "";
        String jarMd5 = "";
        String jarKey;
        if (jar.isEmpty()) {
            jarKey = "main";
        } else {
            String[] urls = jar.split(";md5;");
            jarUrl = urls[0];
            jarKey = MD5.string2MD5(jarUrl);
            jarMd5 = urls.length > 1 ? urls[1].trim() : "";
        }
        recentJarKey = jarKey;
        if (spiders.containsKey(key)) {
            return spiders.get(key);
        }
        DexClassLoader classLoader;
        if (jarKey.equals("main")) {
            classLoader = classLoaders.get("main");
        } else {
            classLoader = loadJarInternal(jarUrl, jarMd5, jarKey);
        }
        if (classLoader == null) {
            return new SpiderNull();
        }
        try {
            Class<?> spiderCls = loadSpiderClass(classLoader, clsKey);
            if (spiderCls == null) {
                return new SpiderNull();
            }
            Object rawInstance = spiderCls.getDeclaredConstructor().newInstance();
            final Spider sp;
            if (rawInstance instanceof Spider) {
                sp = (Spider) rawInstance;
            } else if (rawInstance instanceof com.github.catvod.crawler.Spider) {
                sp = new ExternalSpiderBridge((com.github.catvod.crawler.Spider) rawInstance);
            } else {
                return new SpiderNull();
            }
            sp.init(App.getInstance(), ext);
            if (!jar.isEmpty()) {
                sp.homeContent(false);
            }
            spiders.put(key, sp);
            return sp;
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return new SpiderNull();
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) {
        try {
            DexClassLoader classLoader = classLoaders.get("main");
            if (classLoader == null) return null;
            Class<?> jsonParserCls = loadParserClass(classLoader, "Json" + key);
            if (jsonParserCls == null) return null;
            Method mth = jsonParserCls.getMethod("parse", LinkedHashMap.class, String.class);
            return (JSONObject) mth.invoke(null, jxs, url);
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return null;
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) {
        try {
            DexClassLoader classLoader = classLoaders.get("main");
            if (classLoader == null) return null;
            Class<?> jsonParserCls = loadParserClass(classLoader, "Mix" + key);
            if (jsonParserCls == null) return null;
            Method mth = jsonParserCls.getMethod("parse", LinkedHashMap.class, String.class, String.class, String.class);
            return (JSONObject) mth.invoke(null, jxs, name, flag, url);
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return null;
    }

    public Object[] proxyInvoke(Map params) {
        try {
            Method proxyFun = proxyMethods.get(recentJarKey);
            if (proxyFun != null) {
                return (Object[]) proxyFun.invoke(null, params);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 将继承自外部契约 com.github.catvod.crawler.Spider 的实例零开销桥接为内部 Spider。
     */
    private static final class ExternalSpiderBridge extends Spider {
        private final com.github.catvod.crawler.Spider delegate;

        ExternalSpiderBridge(com.github.catvod.crawler.Spider delegate) {
            this.delegate = delegate;
        }

        @Override
        public void init(Context context) throws Exception {
            delegate.init(context);
        }

        @Override
        public void init(Context context, String extend) throws Exception {
            delegate.init(context, extend);
        }

        @Override
        public String homeContent(boolean filter) throws Exception {
            return delegate.homeContent(filter);
        }

        @Override
        public String homeVideoContent() throws Exception {
            return delegate.homeVideoContent();
        }

        @Override
        public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
            return delegate.categoryContent(tid, pg, filter, extend);
        }

        @Override
        public String detailContent(List<String> ids) throws Exception {
            return delegate.detailContent(ids);
        }

        @Override
        public String searchContent(String key, boolean quick) throws Exception {
            return delegate.searchContent(key, quick);
        }

        @Override
        public String searchContent(String key, boolean quick, String pg) throws Exception {
            return delegate.searchContent(key, quick, pg);
        }

        @Override
        public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
            return delegate.playerContent(flag, id, vipFlags);
        }

        @Override
        public boolean manualVideoCheck() throws Exception {
            return delegate.manualVideoCheck();
        }

        @Override
        public boolean isVideoFormat(String url) throws Exception {
            return delegate.isVideoFormat(url);
        }

        @Override
        public Object[] proxyLocal(Map<String, String> params) throws Exception {
            return delegate.proxyLocal(params);
        }

        @Override
        public void cancelByTag() {
            delegate.cancelByTag();
        }

        @Override
        public void destroy() {
            delegate.destroy();
        }
    }
}
