package com.quick.tvbox.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.quick.tvbox.MainActivity;

public class DetailReceiver extends BroadcastReceiver {
    public static String action = "android.content.movie.detail.Action";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (action.equals(intent.getAction()) && intent.getExtras() != null) {
            Intent newIntent = new Intent(context, MainActivity.class);
            newIntent.putExtra(MainActivity.EXTRA_NAV_TARGET, MainActivity.TARGET_DETAIL);
            newIntent.putExtra("id", intent.getExtras().getString("id"));
            newIntent.putExtra("sourceKey", intent.getExtras().getString("sourceKey"));
            newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            context.startActivity(newIntent);
        }
    }
}
