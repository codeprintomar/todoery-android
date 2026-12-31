package com.codeprint.tasks;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * Native reminders for the WebView build.
 *
 * A WebView cannot receive Web Push, so the app keeps the same trick the
 * home-screen widget already uses: a cheap background poll of the worker API
 * that posts a system notification when a task is due. Polls are 15 minutes
 * apart while something is due today, and back off to at most once every 6
 * hours when the list is empty or everything due is far away.
 */
final class TodoNotify {

    private static final String API =
            "https://todoery.jarvis-c6dff1.workers.dev/api/todo/state?k=d2775a0d4cf672e3a99fe3e9de5feb9b";
    private static final String APP_URL =
            "https://todoery.jarvis-c6dff1.workers.dev/a/d2775a0d4cf672e3a99fe3e9de5feb9b/";
    private static final String CHANNEL = "todo";
    private static final int ALARM_ID = 21;
    private static final long MIN_GAP = 15L * 60L * 1000L;
    private static final long MAX_GAP = 6L * 60L * 60L * 1000L;
    private static final long LATE_WINDOW = 12L * 60L * 60L * 1000L;
    private static final int MAX_NOTIFICATIONS = 4;
    private static final int MORNING_HOUR = 8;

    private TodoNotify() {
    }

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("notif", 0);
    }

    static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null || manager.getNotificationChannel(CHANNEL) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL, "تودوري", NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("تنبيهات المهام والتذكيرات");
        manager.createNotificationChannel(channel);
    }

    static void schedule(Context context, long delayMs) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarms == null) {
            return;
        }
        long at = System.currentTimeMillis() + Math.max(60L * 1000L, delayMs);
        try {
            alarms.set(AlarmManager.RTC_WAKEUP, at, pending(context));
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent pending(Context context) {
        Intent intent = new Intent(context, ReminderReceiver.class)
                .setAction("com.codeprint.tasks.NOTIFY_CHECK");
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, ALARM_ID, intent, flags);
    }

    /** Fetch the task list, post what is due, then arm the next check. Background thread. */
    static void check(Context context) {
        ensureChannel(context);
        JSONArray tasks = null;
        try {
            tasks = fetchTasks();
        } catch (Throwable ignored) {
        }
        long next = MAX_GAP;
        if (tasks != null) {
            try {
                next = notifyDue(context, tasks);
            } catch (Throwable ignored) {
            }
        }
        schedule(context, next);
    }

    private static JSONArray fetchTasks() throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(API).openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            connection.setRequestProperty("User-Agent",
                    "Dalvik/2.1.0 (Linux; U; Android; ToDoTask/2.0)");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            StringBuilder body = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), "UTF-8"));
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line);
                }
            } finally {
                reader.close();
            }
            JSONObject root = new JSONObject(body.toString());
            return root.optJSONArray("tasks");
        } finally {
            connection.disconnect();
        }
    }

    private static long notifyDue(Context context, JSONArray tasks) {
        long now = System.currentTimeMillis();
        SimpleDateFormat dayFormat = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        String today = dayFormat.format(new Date(now));
        SharedPreferences prefs = prefs(context);
        Set<String> seen = new HashSet<String>(
                prefs.getStringSet("seen", new HashSet<String>()));
        Set<String> alive = new HashSet<String>();

        long nextFuture = Long.MAX_VALUE;
        boolean somethingToday = false;
        int posted = 0;

        for (int i = 0; i < tasks.length(); i++) {
            JSONObject task = tasks.optJSONObject(i);
            if (task == null || task.optBoolean("done", false)) {
                continue;
            }
            String due = task.optString("due", "");
            if (due.length() < 10) {
                continue;
            }
            String time = task.optString("time", "");
            long dueAt = dueTime(due, time);
            if (dueAt <= 0L) {
                continue;
            }
            String key = task.optString("id", "") + "@" + due + "@" + time;
            alive.add(key);
            if (due.equals(today)) {
                somethingToday = true;
            }
            if (dueAt > now) {
                if (dueAt < nextFuture) {
                    nextFuture = dueAt;
                }
                continue;
            }
            if (now - dueAt > LATE_WINDOW || seen.contains(key)) {
                continue;
            }
            if (posted >= MAX_NOTIFICATIONS) {
                continue;
            }
            if (post(context, task, due, time, dueAt, now)) {
                seen.add(key);
                posted++;
            }
        }

        // Forget keys that no longer exist so the set cannot grow forever.
        seen.retainAll(alive);
        prefs.edit().putStringSet("seen", seen).apply();

        if (somethingToday) {
            return MIN_GAP;
        }
        if (nextFuture != Long.MAX_VALUE) {
            long gap = nextFuture - now;
            if (gap < MIN_GAP) {
                return MIN_GAP;
            }
            return Math.min(gap, MAX_GAP);
        }
        return MAX_GAP;
    }

    /** Due date (+ optional HH:mm) as epoch millis; date-only tasks count from 08:00 local. */
    private static long dueTime(String due, String time) {
        try {
            String[] parts = due.split("-");
            Calendar calendar = Calendar.getInstance(TimeZone.getDefault());
            calendar.clear();
            calendar.set(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]) - 1,
                    Integer.parseInt(parts[2]));
            if (time != null && time.matches("\\d{1,2}:\\d{2}")) {
                String[] hm = time.split(":");
                calendar.set(Calendar.HOUR_OF_DAY, Integer.parseInt(hm[0]));
                calendar.set(Calendar.MINUTE, Integer.parseInt(hm[1]));
            } else {
                calendar.set(Calendar.HOUR_OF_DAY, MORNING_HOUR);
            }
            return calendar.getTimeInMillis();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static boolean post(Context context, JSONObject task, String due, String time,
                                long dueAt, long now) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return false;
        }
        String id = task.optString("id", "");
        String title = task.optString("title", "مهمة");
        String text;
        if (time != null && time.matches("\\d{1,2}:\\d{2}")) {
            text = now > dueAt ? "فات ميعادها النهارده " + time : "النهارده " + time;
        } else {
            text = now > dueAt + 6L * 60L * 60L * 1000L ? "لسه محتاجة تتعمل" : "مستحقة النهارده";
        }

        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(APP_URL + "?task=" + Uri.encode(id)));
        open.setPackage(context.getPackageName());
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(context, id.hashCode(), open, flags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(context, CHANNEL);
        } else {
            builder = new Notification.Builder(context);
            builder.setPriority(Notification.PRIORITY_DEFAULT);
        }
        builder.setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(icon(context))
                .setAutoCancel(true)
                .setContentIntent(content);
        try {
            manager.notify(id.hashCode(), builder.build());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int icon(Context context) {
        int id = context.getResources().getIdentifier(
                "ic_notification_icon", "drawable", context.getPackageName());
        if (id != 0) {
            return id;
        }
        id = context.getResources().getIdentifier(
                "ic_launcher", "mipmap", context.getPackageName());
        return id != 0 ? id : android.R.drawable.ic_popup_reminder;
    }
}
