package com.thooki.activitylogger;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.Manifest;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private static final String TAG = "MainActivity";

    private RecyclerView recyclerView;
    private SessionAdapter adapter;
    private DatabaseHelper dbHelper;

    // Status card
    private TextView tvStatusIcon;
    private TextView tvStatusTitle;
    private TextView tvStatus;
    private Button btnGrant;

    // Action buttons (LinearLayouts in new design)
    private View btnRefresh;
    private View btnShowLog;
    private TextView tvLogBtnText;

    // Debug log
    private ScrollView debugScrollView;
    private TextView tvDebugLog;
    private boolean debugVisible = false;

    private final ActivityResultLauncher<String> notificationPermLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                updateStatus();
                if (granted) {
                    startPersistentServiceIfNeeded();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        dbHelper = new DatabaseHelper(this);

        // Status card
        tvStatusIcon = findViewById(R.id.tvStatusIcon);
        tvStatusTitle = findViewById(R.id.tvStatusTitle);
        tvStatus = findViewById(R.id.tvStatus);
        btnGrant = findViewById(R.id.btnGrantPermission);

        // Actions
        btnRefresh = findViewById(R.id.btnRefresh);
        btnShowLog = findViewById(R.id.btnShowLog);
        tvLogBtnText = findViewById(R.id.tvLogBtnText);

        // Debug
        debugScrollView = findViewById(R.id.debugScrollView);
        tvDebugLog = findViewById(R.id.tvDebugLog);

        // Sessions list
        recyclerView = findViewById(R.id.recyclerView);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        adapter = new SessionAdapter();
        recyclerView.setAdapter(adapter);

        btnGrant.setOnClickListener(v -> {
            if (!hasUsageStatsPermission()) {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            }
        });

        btnRefresh.setOnClickListener(v -> {
            loadSessions();
            refreshDebugLog();
        });

        btnShowLog.setOnClickListener(v -> {
            debugVisible = !debugVisible;
            debugScrollView.setVisibility(debugVisible ? View.VISIBLE : View.GONE);
            tvLogBtnText.setText(debugVisible ? "Hide log" : "Show log");
            if (debugVisible) {
                refreshDebugLog();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
        loadSessions();
        startPersistentServiceIfNeeded();
        if (debugVisible) {
            refreshDebugLog();
        }
    }

    private void refreshDebugLog() {
        SharedPreferences prefs = getSharedPreferences("service_debug_log", MODE_PRIVATE);
        String log = prefs.getString("event_log", "");
        if (log.isEmpty()) {
            tvDebugLog.setText("No log entries yet.\nService may not have started.");
        } else {
            tvDebugLog.setText(log);
        }
        debugScrollView.post(() -> debugScrollView.fullScroll(View.FOCUS_DOWN));
    }

    private void startPersistentServiceIfNeeded() {
        if (!hasUsageStatsPermission()) {
            Log.d(TAG, "Cannot start service: missing usage stats permission");
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            Log.d(TAG, "Cannot start service: missing notification permission");
            return;
        }

        Log.d(TAG, "Starting PersistentService...");
        Intent serviceIntent = new Intent(this, PersistentService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
    }

    private void updateStatus() {
        boolean hasUsage = hasUsageStatsPermission();
        if (!hasUsage) {
            tvStatusIcon.setText("⚠️");
            tvStatusTitle.setText("Permission required");
            tvStatus.setText("Usage Access permission is needed.");
            btnGrant.setText("Grant Usage Access");
            btnGrant.setVisibility(View.VISIBLE);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            tvStatusIcon.setText("⚠️");
            tvStatusTitle.setText("Permission required");
            tvStatus.setText("Notification permission needed for foreground service.");
            btnGrant.setText("Grant Notification Permission");
            btnGrant.setVisibility(View.VISIBLE);
        } else {
            tvStatusIcon.setText("🔒");
            tvStatusTitle.setText("Logger is active.");
            tvStatus.setText("Lock/unlock your phone to create sessions.");
            btnGrant.setVisibility(View.GONE);
        }
    }

    private boolean hasUsageStatsPermission() {
        AppOpsManager appOps = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    private void loadSessions() {
        List<DatabaseHelper.SessionData> sessions = dbHelper.getAllSessions();
        adapter.setSessions(sessions);
    }

    // --- RecyclerView Adapter ---
    private class SessionAdapter extends RecyclerView.Adapter<SessionAdapter.ViewHolder> {

        private List<DatabaseHelper.SessionData> sessions = new ArrayList<>();
        private final SimpleDateFormat sdf = new SimpleDateFormat("MMM dd, HH:mm:ss", Locale.getDefault());

        void setSessions(List<DatabaseHelper.SessionData> sessions) {
            this.sessions = sessions;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_session, parent, false);
            return new ViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            DatabaseHelper.SessionData session = sessions.get(position);

            String start = sdf.format(new Date(session.startTime));
            String end = session.endTime > 0 ? sdf.format(new Date(session.endTime)) : "In progress...";

            holder.tvTime.setText(start + "  →  " + end);

            if (session.apps.isEmpty()) {
                holder.tvApps.setText("No apps recorded");
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < session.apps.size(); i++) {
                    DatabaseHelper.AppUsageData app = session.apps.get(i);
                    String appName = getAppLabel(app.packageName);
                    long seconds = app.foregroundTime / 1000;
                    sb.append(appName).append(" (").append(formatDuration(seconds)).append(")");
                    if (i < session.apps.size() - 1) sb.append("\n");
                }
                holder.tvApps.setText(sb.toString());
            }
        }

        @Override
        public int getItemCount() {
            return sessions.size();
        }

        class ViewHolder extends RecyclerView.ViewHolder {
            TextView tvTime, tvApps;

            ViewHolder(View itemView) {
                super(itemView);
                tvTime = itemView.findViewById(R.id.tvSessionTime);
                tvApps = itemView.findViewById(R.id.tvAppsUsed);
            }
        }
    }

    private String getAppLabel(String packageName) {
        PackageManager pm = getPackageManager();
        try {
            ApplicationInfo info = pm.getApplicationInfo(packageName, 0);
            return pm.getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException e) {
            String[] parts = packageName.split("\\.");
            return parts[parts.length - 1];
        }
    }

    private String formatDuration(long totalSeconds) {
        if (totalSeconds < 60) return totalSeconds + "s";
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        return minutes + "m " + seconds + "s";
    }
}
