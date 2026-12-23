package com.timidlly.openair;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import com.timidlly.openair.core.Db;
import com.timidlly.openair.core.Store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** OpenAir's memory in Android's own SQLite, in the app's private folder. */
final class AndroidDb extends SQLiteOpenHelper implements Db {
    AndroidDb(Context context) {
        super(context, Store.FILE, null, Store.VERSION);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }

    @Override public void onCreate(SQLiteDatabase db) {
        for (String sql : Store.CREATE) db.execSQL(sql);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        for (int v = from; v < to; v++) for (String sql : Store.UPGRADES[v - 1]) db.execSQL(sql);
    }

    @Override public void run(String sql, Object... args) { getWritableDatabase().execSQL(sql, args); }

    @Override public long insert(String sql, Object... args) {
        try (SQLiteStatement s = getWritableDatabase().compileStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                Object a = args[i];
                if (a == null) s.bindNull(i + 1);
                else if (a instanceof Number) s.bindLong(i + 1, ((Number) a).longValue());
                else s.bindString(i + 1, a.toString());
            }
            return s.executeInsert();
        }
    }

    @Override public List<Map<String, Object>> query(String sql, String... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Cursor c = getWritableDatabase().rawQuery(sql, args)) {
            while (c.moveToNext()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 0; i < c.getColumnCount(); i++) {
                    int type = c.getType(i);
                    row.put(c.getColumnName(i), type == Cursor.FIELD_TYPE_NULL ? null : type == Cursor.FIELD_TYPE_INTEGER ? (Object) c.getLong(i)
                            : type == Cursor.FIELD_TYPE_FLOAT ? (Object) c.getDouble(i) : c.getString(i));
                }
                out.add(row);
            }
        }
        return out;
    }

    @Override public void together(Runnable work) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            work.run();
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
