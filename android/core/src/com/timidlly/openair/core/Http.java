package com.timidlly.openair.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Outgoing HTTP. The interface lets the tests answer without a network. */
public interface Http {
    final class Request {
        public final String method;
        public final String url;
        public final Map<String, String> headers = new LinkedHashMap<String, String>();
        public byte[] body;
        public int timeoutMs = 120000;
        public int maxBytes = 16 * 1024 * 1024;

        public Request(String method, String url) { this.method = method; this.url = url; }

        public Request header(String name, String value) { headers.put(name, value); return this; }

        public Request json(Object value) {
            headers.put("Content-Type", "application/json");
            body = Json.write(value).getBytes(Text.UTF8);
            return this;
        }

        public Request form(Map<String, String> fields) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(Text.urlEncode(e.getKey())).append('=').append(Text.urlEncode(e.getValue()));
            }
            headers.put("Content-Type", "application/x-www-form-urlencoded");
            body = sb.toString().getBytes(Text.UTF8);
            return this;
        }
    }

    final class Response {
        public final int status;
        public final Map<String, String> headers;
        public final byte[] body;

        public Response(int status, Map<String, String> headers, byte[] body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }

        public String header(String name) {
            String v = headers.get(name.toLowerCase(Locale.ROOT));
            return v == null ? "" : v;
        }

        public String text() { return new String(body, Text.UTF8); }
        public boolean ok() { return status >= 200 && status < 300; }
    }

    Response send(Request request) throws IOException;

    /** Never follows a redirect: the caller decides, so a key is not carried to another host. */
    final class Live implements Http {
        @Override
        public Response send(Request r) throws IOException {
            HttpURLConnection c = (HttpURLConnection) new URL(r.url).openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(20000);
                c.setReadTimeout(r.timeoutMs);
                c.setUseCaches(false);
                c.setRequestMethod(r.method);
                for (Map.Entry<String, String> h : r.headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
                if (r.body != null) {
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(r.body.length);
                    OutputStream out = c.getOutputStream();
                    out.write(r.body);
                    out.close();
                }
                int status = c.getResponseCode();
                Map<String, String> headers = new LinkedHashMap<String, String>();
                for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
                    if (h.getKey() == null || h.getValue().isEmpty()) continue;
                    headers.put(h.getKey().toLowerCase(Locale.ROOT), h.getValue().get(h.getValue().size() - 1));
                }
                InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                byte[] body = in == null ? new byte[0] : Text.readAll(in, r.maxBytes);
                if (in != null) in.close();
                return new Response(status, headers, body);
            } finally {
                c.disconnect();
            }
        }
    }
}
