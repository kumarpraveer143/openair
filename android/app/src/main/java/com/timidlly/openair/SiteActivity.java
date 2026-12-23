package com.timidlly.openair;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.timidlly.openair.core.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Runs a page where the person can see it, and notes which addresses it asks for and the shape of the answers.
 * The page's own script works out the shapes, so values never leave the page. Cookies are cleared after.
 */
public final class SiteActivity extends Activity {
    private static final class Job {
        String url;
        final Map<String, SiteApi.Seen> seen = new LinkedHashMap<>();
        final CountDownLatch done = new CountDownLatch(1);
        volatile SiteActivity shown;
    }

    private static volatile Job job;

    static final class Watch implements SiteTools.Browser {
        @Override public synchronized List<SiteApi.Seen> visit(String url, int seconds, SiteApi into, Tool.Cancel cancel) throws Exception {
            Job j = new Job();
            j.url = url;
            job = j;
            android.content.Context c = Hands.on != null ? Hands.on : App.the;
            c.startActivity(new Intent(c, SiteActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            long end = System.currentTimeMillis() + seconds * 1000L;
            try {
                while (System.currentTimeMillis() < end) {
                    cancel.check();
                    if (j.done.await(200, TimeUnit.MILLISECONDS)) break;
                }
            } finally {
                job = null;
                App.MAIN.post(() -> { if (j.shown != null) j.shown.finish(); });
            }
            if (j.shown == null) throw new Exception("The page did not open.");
            synchronized (j.seen) { return new ArrayList<>(j.seen.values()); }
        }
    }

    private WebView web;
    private Job mine;

    @SuppressLint({"SetJavaScriptEnabled", "SetTextI18n"})
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mine = job;
        if (mine == null) { finish(); return; }
        mine.shown = this;
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setBackgroundColor(getColor(R.color.surface));
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        float dp = getResources().getDisplayMetrics().density;
        int p = Math.round(12 * dp);
        bar.setPadding(p, p / 2, p, p / 2);
        TextView t = new TextView(this);
        t.setText("OpenAir is learning how this site works. You can use the page to show it more.");
        t.setTextColor(getColor(R.color.ink));
        t.setTextSize(14);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        Button done = new Button(this, null, 0, android.R.style.Widget_DeviceDefault_Button_Borderless);
        done.setText("Done");
        done.setAllCaps(false);
        done.setTextColor(getColor(R.color.action));
        done.setOnClickListener(v -> mine.done.countDown());
        bar.addView(done);
        all.addView(bar);
        web = new WebView(this);
        all.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        FrameLayout root = new FrameLayout(this);
        root.addView(all);
        setContentView(root);
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
            all.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsets.CONSUMED;
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setGeolocationEnabled(false);
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.addJavascriptInterface(new Ear(), "OpenAirEar");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String scheme = String.valueOf(r.getUrl().getScheme());
                return !scheme.equals("https") && !scheme.equals("http");
            }

            /** Sees every request, also ones the script below misses. Returning null lets it load as usual. */
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String url = r.getUrl().toString();
                if (!url.startsWith("http")) return null;
                try {
                    App.the.guard.check(url);
                } catch (java.io.IOException e) {
                    return new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
                }
                String accept = String.valueOf(r.getRequestHeaders().get("Accept"));
                if (r.isForMainFrame() || accept.contains("image/") || accept.contains("text/css")) return null;
                note(r.getMethod(), url, seen -> { for (String h : r.getRequestHeaders().keySet()) if (seen.headerNames.size() < 40) seen.headerNames.add(h); });
                return null;
            }

            @Override public void onPageStarted(WebView v, String url, Bitmap icon) { v.evaluateJavascript(HOOK, null); }
        });
        web.loadUrl(mine.url);
    }

    private void note(String method, String url, java.util.function.Consumer<SiteApi.Seen> more) {
        synchronized (mine.seen) {
            String key = method + " " + url;
            SiteApi.Seen s = mine.seen.get(key);
            if (s == null) {
                if (mine.seen.size() >= 600) return;
                s = new SiteApi.Seen();
                s.method = method;
                s.url = url;
                mine.seen.put(key, s);
            }
            more.accept(s);
        }
    }

    /** The page can call this too, so what arrives is only ever used as names and shapes. */
    private final class Ear {
        @JavascriptInterface public void heard(String json) {
            if (json == null || json.length() > 200000) return;
            try {
                Map<String, Object> m = Json.parseObject(json);
                String url = Json.str(m, "url"), method = Json.str(m, "method", "GET").toUpperCase(java.util.Locale.ROOT);
                if (!url.startsWith("http") || url.length() > 4000 || !method.matches("[A-Z]{3,7}")) return;
                note(method, url, s -> {
                    s.status = (int) Json.num(m, "status", 0);
                    s.type = Text.clip(Json.str(m, "type"), 100);
                    if (m.get("sent") instanceof Map) s.sent = Json.map(m.get("sent"));
                    if (m.get("got") instanceof Map) s.got = Json.map(m.get("got"));
                    for (Object h : Json.list(m.get("headers"))) if (s.headerNames.size() < 40) s.headerNames.add(Text.clip(String.valueOf(h), 60));
                });
            } catch (RuntimeException e) { /* not ours */ }
        }
    }

    @Override protected void onDestroy() {
        if (mine != null) mine.done.countDown();
        if (web != null) {
            web.stopLoading();
            web.clearCache(true);
            web.destroy();
        }
        CookieManager.getInstance().removeAllCookies(null);
        WebStorage.getInstance().deleteAllData();
        super.onDestroy();
    }

    /** Wraps fetch and XMLHttpRequest. shape() keeps names and types and drops every value. */
    static final String HOOK = "(function(){if(window.__openair)return;window.__openair=1;var ear=OpenAirEar;"
            + "function id(k){return /^[0-9]+$/.test(k)||/^[0-9a-f-]{24,}$/i.test(k)||k.length>60||k.indexOf('@')>=0}"
            + "function kind(s){return /^\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d/.test(s)?{type:'string',format:'date-time'}:/^https?:\\/\\//.test(s)?{type:'string',format:'uri'}:{type:'string'}}"
            + "function shape(v,d){if(v===null||v===undefined)return{nullable:true};var t=typeof v;if(t==='boolean')return{type:'boolean'};"
            + "if(t==='number')return{type:Number.isInteger(v)?'integer':'number'};if(t==='string')return kind(v);if(d>6)return{};"
            + "if(Array.isArray(v))return{type:'array',items:v.length?shape(v[0],d+1):{}};"
            + "var ks=Object.keys(v),odd=ks.filter(id).length;if(odd&&odd*2>=ks.length)return{type:'object',additionalProperties:shape(v[ks[0]],d+1)};"
            + "var p={},r=[];ks.filter(function(k){return !id(k)}).slice(0,100).forEach(function(k){p[k]=shape(v[k],d+1);r.push(k)});return{type:'object',properties:p,required:r}}"
            + "function parse(s){try{return typeof s==='string'&&s.length<3e6?shape(JSON.parse(s),0):null}catch(e){return null}}"
            + "function full(u){try{return new URL(u,location.href).href}catch(e){return''}}"
            + "function tell(m){try{ear.heard(JSON.stringify(m))}catch(e){}}"
            + "var f=window.fetch;if(f)window.fetch=function(i,o){var u=full(i&&i.url||i),m=(o&&o.method||i&&i.method||'GET').toUpperCase(),h=[];"
            + "try{new Headers(o&&o.headers||i&&i.headers||{}).forEach(function(v,k){h.push(k)})}catch(e){}var sent=o&&parse(o.body);"
            + "return f.apply(this,arguments).then(function(r){try{var t=r.headers.get('content-type')||'',m1={url:u,method:m,status:r.status,type:t,headers:h,sent:sent};"
            + "if(/json/.test(t))r.clone().text().then(function(x){m1.got=parse(x);tell(m1)},function(){tell(m1)});else tell(m1)}catch(e){}return r})};"
            + "var X=XMLHttpRequest.prototype,open=X.open,send=X.send,head=X.setRequestHeader;"
            + "X.open=function(m,u){this.__o={method:String(m).toUpperCase(),url:full(u),headers:[]};return open.apply(this,arguments)};"
            + "X.setRequestHeader=function(k){if(this.__o)this.__o.headers.push(k);return head.apply(this,arguments)};"
            + "X.send=function(b){var x=this,o=x.__o;if(o){o.sent=parse(b);x.addEventListener('loadend',function(){try{o.status=x.status;o.type=x.getResponseHeader('content-type')||'';"
            + "if(/json/.test(o.type))o.got=x.responseType==='json'?shape(x.response,0):parse(x.responseType===''||x.responseType==='text'?x.responseText:'');tell(o)}catch(e){}})}return send.apply(this,arguments)}})();";
}
