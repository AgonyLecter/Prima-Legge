package com.agonyapp.primalegge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class NotifReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        MainActivity.post(c, i.getStringExtra("t"), i.getStringExtra("x"), i.getIntExtra("id", 1));
    }
}
