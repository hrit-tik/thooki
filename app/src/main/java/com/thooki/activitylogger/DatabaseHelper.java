package com.thooki.activitylogger;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

public class DatabaseHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "activity_log.db";
    private static final int DB_VERSION = 1;

    // Sessions table
    private static final String TABLE_SESSIONS = "sessions";
    private static final String COL_ID = "id";
    private static final String COL_START = "start_time";
    private static final String COL_END = "end_time";

    // App usage table
    private static final String TABLE_APPS = "app_usage";
    private static final String COL_SESSION_ID = "session_id";
    private static final String COL_PACKAGE = "package_name";
    private static final String COL_LAST_USED = "last_used";
    private static final String COL_FOREGROUND_TIME = "foreground_time";

    public DatabaseHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_SESSIONS + " (" +
                COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                COL_START + " INTEGER, " +
                COL_END + " INTEGER)");

        db.execSQL("CREATE TABLE " + TABLE_APPS + " (" +
                COL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                COL_SESSION_ID + " INTEGER, " +
                COL_PACKAGE + " TEXT, " +
                COL_LAST_USED + " INTEGER, " +
                COL_FOREGROUND_TIME + " INTEGER, " +
                "FOREIGN KEY(" + COL_SESSION_ID + ") REFERENCES " + TABLE_SESSIONS + "(" + COL_ID + "))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_APPS);
        db.execSQL("DROP TABLE IF EXISTS " + TABLE_SESSIONS);
        onCreate(db);
    }

    // Insert a new session, returns session ID
    public long insertSession(long startTime) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_START, startTime);
        values.put(COL_END, 0);
        return db.insert(TABLE_SESSIONS, null, values);
    }

    // Update session end time
    public void updateSessionEnd(long sessionId, long endTime) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_END, endTime);
        db.update(TABLE_SESSIONS, values, COL_ID + "=?", new String[]{String.valueOf(sessionId)});
    }

    // Insert app usage for a session
    public void insertAppUsage(long sessionId, String packageName, long lastUsed, long foregroundTime) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SESSION_ID, sessionId);
        values.put(COL_PACKAGE, packageName);
        values.put(COL_LAST_USED, lastUsed);
        values.put(COL_FOREGROUND_TIME, foregroundTime);
        db.insert(TABLE_APPS, null, values);
    }

    // Get all sessions with app usage
    public List<SessionData> getAllSessions() {
        List<SessionData> sessions = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();

        Cursor cursor = db.rawQuery(
                "SELECT * FROM " + TABLE_SESSIONS + " ORDER BY " + COL_START + " DESC", null);

        while (cursor.moveToNext()) {
            long id = cursor.getLong(cursor.getColumnIndexOrThrow(COL_ID));
            long start = cursor.getLong(cursor.getColumnIndexOrThrow(COL_START));
            long end = cursor.getLong(cursor.getColumnIndexOrThrow(COL_END));

            List<AppUsageData> apps = getAppsForSession(id);
            sessions.add(new SessionData(id, start, end, apps));
        }
        cursor.close();
        return sessions;
    }

    private List<AppUsageData> getAppsForSession(long sessionId) {
        List<AppUsageData> apps = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();

        Cursor cursor = db.rawQuery(
                "SELECT * FROM " + TABLE_APPS + " WHERE " + COL_SESSION_ID + "=?",
                new String[]{String.valueOf(sessionId)});

        while (cursor.moveToNext()) {
            String pkg = cursor.getString(cursor.getColumnIndexOrThrow(COL_PACKAGE));
            long lastUsed = cursor.getLong(cursor.getColumnIndexOrThrow(COL_LAST_USED));
            long fgTime = cursor.getLong(cursor.getColumnIndexOrThrow(COL_FOREGROUND_TIME));
            apps.add(new AppUsageData(pkg, lastUsed, fgTime));
        }
        cursor.close();
        return apps;
    }

    // Data classes
    public static class SessionData {
        public long id;
        public long startTime;
        public long endTime;
        public List<AppUsageData> apps;

        public SessionData(long id, long startTime, long endTime, List<AppUsageData> apps) {
            this.id = id;
            this.startTime = startTime;
            this.endTime = endTime;
            this.apps = apps;
        }
    }

    public static class AppUsageData {
        public String packageName;
        public long lastUsed;
        public long foregroundTime;

        public AppUsageData(String packageName, long lastUsed, long foregroundTime) {
            this.packageName = packageName;
            this.lastUsed = lastUsed;
            this.foregroundTime = foregroundTime;
        }
    }
}
