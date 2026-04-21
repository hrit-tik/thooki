package com.thooki.activitylogger;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/**
 * Persistent foreground service that polls device lock state every 2 seconds.
 * This avoids relying on broadcast receivers which many OEMs block or delay.
 *
 * Flow:
 * 1. Polls KeyguardManager.isDeviceLocked() every 2 seconds.
 * 2. On transition locked→unlocked: creates a new session.
 * 3. On transition unlocked→locked: collects usage stats and ends the session.
 */
public class PersistentService extends Service {

    private static final String TAG = "PersistentService";
    private static final String CHANNEL_ID = "persistent_channel";
    private static final int NOTIFICATION_ID = 1;
    private static final long POLL_INTERVAL_MS = 2000; // Check every 2 seconds
    private static final String PREFS_NAME = "service_debug_log";
    private static final String KEY_LOG = "event_log";

    private DatabaseHelper dbHelper;
    private Handler handler;
    private KeyguardManager keyguardManager;
    private PowerManager powerManager;

    private long currentSessionId = -1;
    private long sessionStartTime = 0;
    private boolean wasLocked = true; // Assume locked initially

    // Snapshot of foreground times at unlock — used to compute per-session deltas
    private Map<String, Long> unlockSnapshot = new HashMap<>();

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            checkLockState();
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        dbHelper = new DatabaseHelper(this);
        handler = new Handler(Looper.getMainLooper());
        keyguardManager = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        createNotificationChannel();

        // Initialize lock state
        wasLocked = isDeviceCurrentlyLocked();

        appendLog("Service created. Device " + (wasLocked ? "LOCKED" : "UNLOCKED"));
        Log.d(TAG, "PersistentService created. Locked=" + wasLocked);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildNotification());
        appendLog("Service started in foreground");
        Log.d(TAG, "PersistentService started in foreground");

        // Start polling
        handler.removeCallbacks(pollRunnable);
        handler.post(pollRunnable);

        return START_STICKY;
    }

    private boolean isDeviceCurrentlyLocked() {
        boolean screenOn = powerManager.isInteractive();
        boolean keyguardLocked = keyguardManager.isDeviceLocked();

        // Device is "locked" if screen is off OR keyguard is showing
        return !screenOn || keyguardLocked;
    }

    private void checkLockState() {
        boolean isLocked = isDeviceCurrentlyLocked();

        if (wasLocked && !isLocked) {
            // Transition: LOCKED → UNLOCKED
            onPhoneUnlocked();
        } else if (!wasLocked && isLocked) {
            // Transition: UNLOCKED → LOCKED
            onPhoneLocked();
        }

        wasLocked = isLocked;
    }

    private void onPhoneUnlocked() {
        sessionStartTime = System.currentTimeMillis();
        currentSessionId = dbHelper.insertSession(sessionStartTime);

        // Snapshot current foreground times so we can diff later
        unlockSnapshot = snapshotForegroundTimes();

        String msg = "UNLOCK — session #" + currentSessionId + " started (snapshot: " + unlockSnapshot.size() + " apps)";
        appendLog(msg);
        Log.d(TAG, msg);
    }

    /**
     * Takes a snapshot of all apps' cumulative foreground time right now.
     */
    private Map<String, Long> snapshotForegroundTimes() {
        Map<String, Long> snapshot = new HashMap<>();
        UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return snapshot;

        long now = System.currentTimeMillis();
        // Query the whole day to get cumulative totals
        List<UsageStats> stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY, now - 24 * 60 * 60 * 1000, now);
        if (stats == null) return snapshot;

        for (UsageStats s : stats) {
            if (s.getTotalTimeInForeground() > 0) {
                snapshot.put(s.getPackageName(), s.getTotalTimeInForeground());
            }
        }
        return snapshot;
    }

    private void onPhoneLocked() {
        if (currentSessionId == -1) {
            appendLog("LOCK — but no active session");
            Log.d(TAG, "Phone locked but no active session");
            return;
        }

        // Collect usage stats for this session
        int appsLogged = collectUsageStats();

        // Update session end time
        long endTime = System.currentTimeMillis();
        dbHelper.updateSessionEnd(currentSessionId, endTime);

        long durationSec = (endTime - sessionStartTime) / 1000;
        String msg = "LOCK — session #" + currentSessionId +
                " ended (" + durationSec + "s, " + appsLogged + " apps)";
        appendLog(msg);
        Log.d(TAG, msg);

        // Reset
        currentSessionId = -1;
        sessionStartTime = 0;
    }

    private int collectUsageStats() {
        // Get current snapshot at lock time
        Map<String, Long> lockSnapshot = snapshotForegroundTimes();

        if (lockSnapshot.isEmpty()) {
            appendLog("WARNING: No usage stats at lock time");
            return 0;
        }

        int loggedCount = 0;
        for (Map.Entry<String, Long> entry : lockSnapshot.entrySet()) {
            String pkg = entry.getKey();
            if (pkg.equals(getPackageName())) continue;

            long currentTotal = entry.getValue();
            long previousTotal = unlockSnapshot.containsKey(pkg) ? unlockSnapshot.get(pkg) : 0;
            long sessionTime = currentTotal - previousTotal;

            // Only log apps that actually gained foreground time during this session
            if (sessionTime > 0) {
                dbHelper.insertAppUsage(
                        currentSessionId,
                        pkg,
                        System.currentTimeMillis(),
                        sessionTime
                );
                loggedCount++;
            }
        }
        return loggedCount;
    }

    /**
     * Append an event to SharedPreferences so the UI can display it for debugging.
     */
    private void appendLog(String message) {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String existing = prefs.getString(KEY_LOG, "");

        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        String timestamp = sdf.format(new Date());
        String entry = "[" + timestamp + "] " + message + "\n";

        // Keep last 50 lines max
        String[] lines = existing.split("\n");
        StringBuilder sb = new StringBuilder();
        int start = Math.max(0, lines.length - 49);
        for (int i = start; i < lines.length; i++) {
            if (!lines[i].isEmpty()) {
                sb.append(lines[i]).append("\n");
            }
        }
        sb.append(entry);

        prefs.edit().putString(KEY_LOG, sb.toString()).apply();
    }

    private void createNotificationChannel() {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "thooki",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Keeps thooki running in the background");
        channel.setShowBadge(false);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        Intent notificationIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0,
                notificationIntent, PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("thooki")
                .setContentText("monitoring unlock sessions")
                .setSmallIcon(android.R.drawable.ic_menu_recent_history)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(pollRunnable);
        appendLog("Service DESTROYED");
        Log.d(TAG, "PersistentService destroyed");
        super.onDestroy();
    }
}
