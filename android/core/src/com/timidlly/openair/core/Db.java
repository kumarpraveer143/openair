package com.timidlly.openair.core;

import java.util.List;
import java.util.Map;

/** The little of SQLite that OpenAir needs. On the phone this is Android's own SQLiteDatabase. */
public interface Db {
    void run(String sql, Object... args);

    /** Runs an INSERT and returns the new row's id. */
    long insert(String sql, Object... args);

    /** Android binds query arguments as text, so queries must not depend on their type. */
    List<Map<String, Object>> query(String sql, String... args);

    /** All or nothing. */
    void together(Runnable work);
}
