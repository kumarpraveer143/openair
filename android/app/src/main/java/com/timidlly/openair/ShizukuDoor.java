package com.timidlly.openair;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import moe.shizuku.api.BinderContainer;

/** Where the Shizuku app hands over its connection. Android lets only the system and developer tools knock here. */
public final class ShizukuDoor extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override
    @SuppressWarnings("deprecation") // The typed one is only there from Android 13 on.
    public Bundle call(String method, String arg, Bundle extras) {
        int from = Binder.getCallingUid();
        if (from != 0 && from != 2000 && from != Process.myUid()) throw new SecurityException();
        if (extras == null || !"sendBinder".equals(method)) return null;
        extras.setClassLoader(BinderContainer.class.getClassLoader());
        Object o = extras.getParcelable("moe.shizuku.privileged.api.intent.extra.BINDER");
        if (o instanceof BinderContainer && ((BinderContainer) o).binder != null) Shizuku.arrived(((BinderContainer) o).binder, getContext().getPackageName());
        return new Bundle();
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
