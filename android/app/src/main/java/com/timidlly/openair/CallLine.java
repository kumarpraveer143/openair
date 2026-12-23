package com.timidlly.openair;

import android.annotation.SuppressLint;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Binder;
import android.os.Build;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The helper that Shizuku starts, in a process of its own with the rights of Android's developer tools. It does one
 * thing: it passes the sound of a call to OpenAir and OpenAir's voice into the call, the way the phone's own call
 * assistants do since Android 13. It keeps nothing, writes nothing down, and listens to nobody but OpenAir.
 */
@SuppressLint({"PrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi", "MissingPermission", "NewApi"})
public final class CallLine extends Binder {
    static final String NAME = "com.timidlly.openair.CallLine";
    static final int CHECK = 1, OPEN = 2, HEAR = 3, SPEAK = 4, HUSH = 5, CLOSE = 6;
    /** What phone lines carry everywhere. */
    static final int RATE = 8000;
    /** Shizuku's number for "end yourself". */
    private static final int END = 16777115;
    private static final int FRAME = RATE / 50 * 2, USAGE_CALL_ASSISTANT = 17, VOICE_DOWNLINK = MediaRecorder.AudioSource.VOICE_DOWNLINK;

    private final Context shell;
    private final int owner;
    private final Object hearing = new Object();
    private final ArrayBlockingQueue<byte[]> waiting = new ArrayBlockingQueue<>(4);
    private volatile AudioRecord in;
    private volatile AudioTrack out;

    /** Shizuku calls this. */
    public CallLine(Context c) {
        owner = c.getApplicationInfo().uid;
        shell = new Shell(c);
    }

    /** Android checks that the name an app gives belongs to it, and this process belongs to the shell. */
    private static final class Shell extends ContextWrapper {
        private static final String NAME = "com.android.shell";
        Shell(Context c) { super(c); }
        @Override public String getPackageName() { return NAME; }
        @Override public String getOpPackageName() { return NAME; }
        @Override public String getAttributionTag() { return null; }
        @Override public Context getApplicationContext() { return this; }
        @Override public AttributionSource getAttributionSource() {
            AttributionSource.Builder b = new AttributionSource.Builder(Process.myUid()).setPackageName(NAME);
            if (Build.VERSION.SDK_INT >= 34) b.setPid(Process.myPid());
            return b.build();
        }
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        int from = Binder.getCallingUid();
        if (code == END) {
            if (from != 0 && from != 2000 && from != owner) return false;
            close();
            System.exit(0);
        }
        if (code < CHECK || code > CLOSE) return super.onTransact(code, data, reply, flags);
        data.enforceInterface(NAME);
        if (from != owner) throw new SecurityException("not for you");
        long id = Binder.clearCallingIdentity();
        try {
            switch (code) {
                case CHECK: reply.writeNoException(); reply.writeString(check()); break;
                case OPEN: {
                    String bad = open(data.readInt());
                    reply.writeNoException();
                    reply.writeString(bad);
                    break;
                }
                case HEAR: { byte[] b = hear(); reply.writeNoException(); reply.writeByteArray(b); break; }
                case SPEAK: { boolean ok = speak(data.createByteArray()); reply.writeNoException(); reply.writeInt(ok ? 1 : 0); break; }
                case HUSH: hush(); reply.writeNoException(); break;
                default: close(); reply.writeNoException();
            }
        } finally {
            Binder.restoreCallingIdentity(id);
        }
        return true;
    }

    private static Method method(Class<?> c, String name, Class<?>... types) throws NoSuchMethodException {
        Method m = c.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m;
    }

    private static String why(Throwable e) {
        Throwable t = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    /** yes, no, or what went wrong. */
    private String check() {
        try {
            AudioManager a = shell.getSystemService(AudioManager.class);
            return (Boolean) method(AudioManager.class, "isPstnCallAudioInterceptable").invoke(a) ? "yes" : "no";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return why(e);
        }
    }

    /**
     * Opens both ways. how is 1 for a call over the phone network and 2 for one over the internet. The two attributes
     * matter: without them Android quietly gives the microphone and the loudspeaker instead of the call.
     */
    private synchronized String open(int how) {
        close();
        AudioRecord r = null;
        AudioTrack t = null;
        try {
            AudioAttributes.Builder ear = new AudioAttributes.Builder(), mouth = new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH);
            method(AudioAttributes.Builder.class, "setInternalCapturePreset", int.class).invoke(ear, VOICE_DOWNLINK);
            method(AudioAttributes.Builder.class, "setSystemUsage", int.class).invoke(mouth, USAGE_CALL_ASSISTANT);

            AudioRecord.Builder rb = new AudioRecord.Builder().setContext(shell)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(Math.max(RATE, 2 * AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)));
            method(AudioRecord.Builder.class, "setAudioAttributes", AudioAttributes.class).invoke(rb, ear.build());
            method(AudioRecord.Builder.class, "setCallRedirectionMode", int.class).invoke(rb, how);
            r = rb.build();

            AudioTrack.Builder tb = new AudioTrack.Builder().setAudioAttributes(mouth.build()).setTransferMode(AudioTrack.MODE_STREAM)
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(FRAME * 4, AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)));
            if (Build.VERSION.SDK_INT >= 34) tb.setContext(shell);
            method(AudioTrack.Builder.class, "setCallRedirectionMode", int.class).invoke(tb, how);
            t = tb.build();

            if (r.getState() != AudioRecord.STATE_INITIALIZED || t.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("not ready");
            r.startRecording();
            if (r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("no sound from the call");
            t.play();
            in = r;
            out = t;
            AudioTrack mine = t;
            new Thread(() -> feed(mine), "voice into the call").start();
            return "";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (r != null) r.release();
            if (t != null) t.release();
            return why(e);
        }
    }

    /** Sends silence while there is nothing to say, or the phone would close the way into the call each time. */
    private void feed(AudioTrack t) {
        byte[] nothing = new byte[FRAME];
        try {
            while (out == t) {
                byte[] b = waiting.poll();
                if (b == null) b = nothing;
                for (int at = 0; at < b.length && out == t; ) {
                    int n = t.write(b, at, b.length - at);
                    if (n <= 0) return;
                    at += n;
                }
            }
        } catch (IllegalStateException e) {
            // Closed.
        } finally {
            if (out == t) out = null;
            t.release();
        }
    }

    /** The next bit of the other person's voice, or null when the line is closed. */
    private byte[] hear() {
        synchronized (hearing) {
            AudioRecord r = in;
            if (r == null) return null;
            byte[] b = new byte[FRAME * 2];
            int n = r.read(b, 0, b.length);
            return n <= 0 ? null : n == b.length ? b : java.util.Arrays.copyOf(b, n);
        }
    }

    private boolean speak(byte[] b) {
        if (b == null || out == null) return false;
        try { return waiting.offer(b, 2, TimeUnit.SECONDS); } catch (InterruptedException e) { return false; }
    }

    private void hush() { waiting.clear(); }

    private synchronized void close() {
        AudioRecord r = in;
        in = null;
        out = null; // the thread that feeds it lets go of it
        waiting.clear();
        if (r == null) return;
        try { r.stop(); } catch (IllegalStateException e) { /* it never ran */ }
        synchronized (hearing) { r.release(); }
    }
}
