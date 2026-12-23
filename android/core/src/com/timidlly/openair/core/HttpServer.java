package com.timidlly.openair.core;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A very small HTTP/1.1 server: one request per connection, with limits on size, time and number. */
public final class HttpServer {
    public static final int MAX_BODY = 1024 * 1024;
    private static final int MAX_HEAD = 32 * 1024;

    public static final class Call {
        public final String method, path, query, peer;
        public final Map<String, String> headers;
        public final byte[] body;

        public Call(String method, String target, Map<String, String> headers, byte[] body, String peer) {
            this.method = method;
            int q = target.indexOf('?');
            this.path = q < 0 ? target : target.substring(0, q);
            this.query = q < 0 ? "" : target.substring(q + 1);
            this.headers = headers;
            this.body = body;
            this.peer = peer;
        }

        public String header(String name) {
            String v = headers.get(name);
            return v == null ? "" : v;
        }
    }

    public static final class Answer {
        public final int status;
        public final byte[] body;
        public final Map<String, String> headers = new LinkedHashMap<String, String>();

        Answer(int status, String type, byte[] body) {
            this.status = status;
            this.body = body;
            if (type != null) headers.put("Content-Type", type);
        }

        public static Answer json(int status, Object value) { return new Answer(status, "application/json", Json.write(value).getBytes(Text.UTF8)); }
        public static Answer text(int status, String s) { return new Answer(status, "text/plain; charset=utf-8", s.getBytes(Text.UTF8)); }
        public static Answer html(int status, String s) { return new Answer(status, "text/html; charset=utf-8", s.getBytes(Text.UTF8)); }
        public static Answer empty(int status) { return new Answer(status, null, new byte[0]); }
        public Answer header(String name, String value) { headers.put(name, value); return this; }
    }

    public interface Handler { Answer handle(Call call); }

    private final Handler handler;
    private ServerSocket socket;
    private ThreadPoolExecutor pool;

    public HttpServer(Handler handler) { this.handler = handler; }

    /** address null means this device only. Returns the port in use. */
    public synchronized int start(InetAddress address, int port) throws IOException {
        if (socket != null) throw new IOException("already running");
        InetAddress at = address == null ? InetAddress.getByAddress("localhost", new byte[] {127, 0, 0, 1}) : address;
        final ServerSocket s = new ServerSocket(port, 16, at);
        final ThreadPoolExecutor p = new ThreadPoolExecutor(2, 12, 20, TimeUnit.SECONDS, new java.util.concurrent.SynchronousQueue<Runnable>());
        socket = s;
        pool = p;
        Thread t = new Thread("openair-http") {
            @Override public void run() {
                while (!s.isClosed()) {
                    final Socket c;
                    try {
                        c = s.accept();
                    } catch (IOException e) {
                        if (s.isClosed()) return;
                        continue;
                    }
                    try {
                        p.execute(new Runnable() { @Override public void run() { serve(c); } });
                    } catch (RejectedExecutionException e) {
                        close(c);
                    }
                }
            }
        };
        t.setDaemon(true);
        t.start();
        return s.getLocalPort();
    }

    public synchronized void stop() {
        if (socket != null) try { socket.close(); } catch (IOException e) { /* closing */ }
        if (pool != null) pool.shutdownNow();
        socket = null;
        pool = null;
    }

    private static void close(Socket c) { try { c.close(); } catch (IOException e) { /* closing */ } }

    private void serve(Socket c) {
        try {
            c.setSoTimeout(15000);
            c.setTcpNoDelay(true);
            Answer a;
            Call call = null;
            try {
                call = read(new BufferedInputStream(c.getInputStream()), c.getInetAddress().getHostAddress(), c.getOutputStream());
                if (call == null) return;
                a = handler.handle(call);
            } catch (BadRequest e) {
                a = Answer.text(e.status, e.getMessage());
            } catch (RuntimeException e) {
                a = Answer.text(500, "Something went wrong inside OpenAir.");
            }
            write(c.getOutputStream(), a);
        } catch (IOException e) {
            // The other side left.
        } finally {
            close(c);
        }
    }

    static final class BadRequest extends IOException {
        final int status;
        BadRequest(int status, String m) { super(m); this.status = status; }
    }

    static Call read(InputStream in, String peer, OutputStream out) throws IOException {
        long deadline = System.currentTimeMillis() + 30000;
        String first = line(in, deadline);
        if (first == null) return null;
        String[] parts = first.split(" ");
        if (parts.length != 3 || !parts[2].startsWith("HTTP/1.") || !parts[1].startsWith("/")) throw new BadRequest(400, "Bad request");
        Map<String, String> headers = new LinkedHashMap<String, String>();
        int size = first.length();
        while (true) {
            String l = line(in, deadline);
            if (l == null) throw new BadRequest(400, "Bad request");
            if (l.isEmpty()) break;
            size += l.length();
            if (size > MAX_HEAD) throw new BadRequest(431, "Headers too large");
            int colon = l.indexOf(':');
            if (colon <= 0 || l.charAt(0) == ' ' || l.charAt(0) == '\t') throw new BadRequest(400, "Bad header");
            String name = l.substring(0, colon).toLowerCase(Locale.ROOT);
            // Two different values for a header that decides access must not be possible.
            if (headers.put(name, l.substring(colon + 1).trim()) != null
                    && (name.equals("host") || name.equals("authorization") || name.equals("content-length") || name.equals("origin"))) {
                throw new BadRequest(400, "Header given twice");
            }
        }
        if (headers.containsKey("transfer-encoding")) throw new BadRequest(411, "Send a Content-Length");
        int length = 0;
        String given = headers.get("content-length");
        if (given != null) {
            if (!given.matches("[0-9]{1,9}")) throw new BadRequest(400, "Bad length");
            length = Integer.parseInt(given);
        }
        if (length > MAX_BODY) throw new BadRequest(413, "Too large");
        if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(Text.UTF8));
            out.flush();
        }
        byte[] body = new byte[length];
        int at = 0;
        while (at < length) {
            int n = in.read(body, at, length - at);
            if (n < 0) throw new BadRequest(400, "Body ended early");
            if (System.currentTimeMillis() > deadline) throw new BadRequest(408, "Too slow");
            at += n;
        }
        return new Call(parts[0], parts[1], headers, body, peer);
    }

    private static String line(InputStream in, long deadline) throws IOException {
        StringBuilder sb = new StringBuilder();
        while (true) {
            int b = in.read();
            if (b < 0) return sb.length() == 0 ? null : sb.toString();
            if (b == '\n') {
                int n = sb.length();
                if (n > 0 && sb.charAt(n - 1) == '\r') sb.setLength(n - 1);
                return sb.toString();
            }
            sb.append((char) b);
            if (sb.length() > MAX_HEAD) throw new BadRequest(431, "Line too long");
            if (System.currentTimeMillis() > deadline) throw new BadRequest(408, "Too slow");
        }
    }

    private static void write(OutputStream out, Answer a) throws IOException {
        StringBuilder h = new StringBuilder("HTTP/1.1 ").append(a.status).append(' ').append(a.status < 400 ? "OK" : "Error").append("\r\n");
        for (Map.Entry<String, String> e : a.headers.entrySet()) h.append(e.getKey()).append(": ").append(e.getValue().replaceAll("[\\r\\n]", " ")).append("\r\n");
        h.append("Content-Length: ").append(a.body.length).append("\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n");
        out.write(h.toString().getBytes(Text.UTF8));
        out.write(a.body);
        out.flush();
    }
}
