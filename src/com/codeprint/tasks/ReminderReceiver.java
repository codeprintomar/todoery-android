package com.codeprint.tasks;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Fires on the 15-minute-ish alarm: check the task list and notify what is due. */
public class ReminderReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        final Context app = context.getApplicationContext();
        final PendingResult pending = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    TodoNotify.check(app);
                } finally {
                    pending.finish();
                }
            }
        }).start();
    }
}
