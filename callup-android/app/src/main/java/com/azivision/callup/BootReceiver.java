package com.azivision.callup;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 폰을 껐다 켜거나 앱을 업데이트한 뒤에도 녹음 감시를 다시 건다. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        ScanJobService.schedule(context);
    }
}
