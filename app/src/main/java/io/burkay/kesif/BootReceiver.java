package io.burkay.kesif;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Cihaz acilinca / guncellenince servisleri geri getirir. */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        ServiceWatchdog.restart(context);
    }
}
