package com.quick.tvbox.server;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;

import com.quick.tvbox.event.RefreshEvent;
import com.quick.tvbox.receiver.DetailReceiver;
import com.quick.tvbox.receiver.SearchReceiver;
import com.quick.tvbox.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import com.quick.tvbox.event.AppEventBus;

import java.io.IOException;

/**
 * @author pj567
 * @date :2021/1/4
 * @description:
 */
public class ControlManager {
    private static ControlManager instance;
    private RemoteServer mServer = null;
    public static Context mContext;

    private ControlManager() {

    }

    public static ControlManager get() {
        if (instance == null) {
            synchronized (ControlManager.class) {
                if (instance == null) {
                    instance = new ControlManager();
                }
            }
        }
        return instance;
    }

    public static void init(Context context) {
        mContext = context;
    }

    public String getAddress(boolean local) {
        return local ? mServer.getLoadAddress() : mServer.getServerAddress();
    }

    public void startServer() {
        if (mServer != null && mServer.isStarting()) {
            return;
        }
        do {
            mServer = new RemoteServer(RemoteServer.serverPort, mContext);
            mServer.setDataReceiver(new DataReceiver() {
                @Override
                public void onTextReceived(String text) {
                    if (!TextUtils.isEmpty(text)) {
                        Intent intent = new Intent();
                        Bundle bundle = new Bundle();
                        bundle.putString("title", text);
                        intent.setAction(SearchReceiver.action);
                        intent.setPackage(mContext.getPackageName());
                        intent.setComponent(new ComponentName(mContext, SearchReceiver.class));
                        intent.putExtras(bundle);
                        mContext.sendBroadcast(intent);
                    }
                }

                @Override
                public void onApiReceived(String url) {
                    AppEventBus.postRefresh(RefreshEvent.TYPE_API_URL_CHANGE, url);
                }

                @Override
                public void onLiveReceived(String url) {
                    AppEventBus.postRefresh(RefreshEvent.TYPE_LIVE_URL_CHANGE, url);
                }

                @Override
                public void onEpgReceived(String url) {
                    AppEventBus.postRefresh(RefreshEvent.TYPE_EPG_URL_CHANGE, url);
                }

                @Override
                public void onProxysReceived(String url) {
                    AppEventBus.postRefresh(RefreshEvent.TYPE_PROXYS_CHANGE, url);
                }

                @Override
                public void onPushReceived(String url) {
                    AppEventBus.postRefresh(RefreshEvent.TYPE_PUSH_URL, url);
                }

                @Override
                public void onMirrorReceived(String id, String sourceKey) {
                    if (!TextUtils.isEmpty(id) && !TextUtils.isEmpty(sourceKey)) {
                        Intent intent = new Intent();
                        Bundle bundle = new Bundle();
                        bundle.putString("id", id);
                        bundle.putString("sourceKey", sourceKey);
                        intent.setAction(DetailReceiver.action);
                        intent.setPackage(mContext.getPackageName());
                        intent.setComponent(new ComponentName(mContext, DetailReceiver.class));
                        intent.putExtras(bundle);
                        mContext.sendBroadcast(intent);
                    }
                }
            });
            try {
                mServer.start();
                break;
            } catch (IOException ex) {
                RemoteServer.serverPort++;
                mServer.stop();
            }
        } while (RemoteServer.serverPort < 9999);
    }

    public void stopServer() {
        if (mServer != null && mServer.isStarting()) {
            mServer.stop();
        }
    }
}
