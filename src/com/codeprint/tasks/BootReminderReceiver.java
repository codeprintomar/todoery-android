package com.codeprint.tasks;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-arms the reminder alarm after a reboot (the system drops alarms on boot). */
public class BootReminderReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        Context app = context.getApplicationContext();
        TodoNotify.ensureChannel(app);
        TodoNotify.schedule(app, 2L * 60L * 1000L);
    }
}
