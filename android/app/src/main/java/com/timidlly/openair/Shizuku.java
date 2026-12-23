package com.timidlly.openair;

import android.content.ComponentName;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * The few things OpenAir says to the Shizuku app, which lets an app start a helper with the rights of Android's
 * developer tools, after the person has started Shizuku and said yes there. The numbers and names are those of
 * Shizuku-API, Copyright (c) 2021 RikkaW, MIT License. See THIRD_PARTY_NOTICES.txt.
 */
final class Shizuku {
    static final String APP = "moe.shizuku.privileged.api";
    private static final String SERVICE = "moe.shizuku.server.IShizukuService", US = "moe.shizuku.server.IShizukuApplication", LINK = "moe.shizuku.server.IShizukuServiceConnection";
    private static final int ADD = 12, REMOVE = 13, ASK = 15, ALLOWED = 16, ATTACH = 18;

    private static volatile IBinder server;
    /** The Shizuku on this phone is older than version 13 and speaks differently. */
    private static volatile boolean old;

    private Shizuku() {}

    /** Shizuku tells this one whether the person said yes. OpenAir asks for itself when it needs to know. */
    private static final Binder we = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code < 1 || code > 0xffffff) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(US);
            return true;
        }
    };

    private interface Fill { void in(Parcel p); }

    private static Parcel say(int code, Fill fill) throws RemoteException {
        IBinder s = server;
        if (s == null) throw new RemoteException("Shizuku is not running");
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SERVICE);
            if (fill != null) fill.in(data);
            if (!s.transact(code, data, reply, 0)) throw new RemoteException("Shizuku does not know " + code);
            reply.readException();
            return reply;
        } catch (RemoteException | RuntimeException e) {
            reply.recycle();
            throw e;
        } finally {
            data.recycle();
        }
    }

    private static void bundle(Parcel p, Bundle b) { p.writeInt(1); b.writeToParcel(p, 0); }

    static synchronized void arrived(IBinder b, String pkg) {
        if (running() && server == b) return;
        server = b;
        Bundle args = new Bundle();
        args.putInt("shizuku:attach-api-version", 13);
        args.putString("shizuku:attach-package-name", pkg);
        try {
            say(ATTACH, p -> { p.writeStrongBinder(we); bundle(p, args); }).recycle();
            old = false;
        } catch (RemoteException | RuntimeException e) {
            old = true;
        }
    }

    static boolean running() { IBinder s = server; return s != null && s.pingBinder(); }
    static boolean old() { return old; }

    static boolean allowed() {
        if (!running() || old) return false;
        try {
            Parcel r = say(ALLOWED, null);
            try { return r.readInt() != 0; } finally { r.recycle(); }
        } catch (RemoteException | RuntimeException e) {
            return false;
        }
    }

    /** Shizuku shows its own question. */
    static void ask() throws RemoteException { say(ASK, p -> p.writeInt(1)).recycle(); }

    interface Started { void with(IBinder helper); }

    /** Starts the class what as a process of its own, which ends with OpenAir. */
    static void start(ComponentName what, int version, Started then) throws RemoteException {
        Binder link = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code < 1 || code > 0xffffff) return super.onTransact(code, data, reply, flags);
                data.enforceInterface(LINK);
                if (code == 1) then.with(data.readStrongBinder());
                return true;
            }
        };
        Bundle b = new Bundle();
        b.putParcelable("shizuku:user-service-arg-component", what);
        b.putBoolean("shizuku:user-service-arg-debuggable", false);
        b.putInt("shizuku:user-service-arg-version-code", version);
        b.putBoolean("shizuku:user-service-arg-daemon", false);
        b.putBoolean("shizuku:user-service-arg-use-32-bit-app-process", false);
        b.putString("shizuku:user-service-arg-process-name", "call");
        say(ADD, p -> { p.writeStrongBinder(link); bundle(p, b); }).recycle();
    }

    static void end(ComponentName what) {
        Bundle b = new Bundle();
        b.putParcelable("shizuku:user-service-arg-component", what);
        b.putBoolean("shizuku:user-service-remove", true);
        try { say(REMOVE, p -> { p.writeStrongBinder(null); bundle(p, b); }).recycle(); } catch (RemoteException | RuntimeException e) { /* it is gone already */ }
    }
}
