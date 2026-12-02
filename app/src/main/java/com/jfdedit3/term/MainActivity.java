package com.jfdedit3.term;

import android.app.Activity;
import android.os.*;
import android.graphics.Color;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.webkit.*;
import android.widget.*;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private WebView web;
    private TextView status;
    private volatile TerminalService service;
    private boolean bound,ready,destroyed,attached;
    private volatile int cols=80,rows=24;
    private final TerminalService.Listener listener=new TerminalService.Listener(){
        public void state(String s){MainActivity.this.state(s);}
        public void output(byte[] b){print(b,b.length);}
    };
    private final android.content.ServiceConnection connection=new android.content.ServiceConnection(){
        @Override public void onServiceConnected(android.content.ComponentName name,IBinder binder){
            service=((TerminalService.LocalBinder)binder).service();
            connectTerminal();
        }
        @Override public void onServiceDisconnected(android.content.ComponentName name){service=null;attached=false;state("Service déconnecté");}
    };
    private void connectTerminal(){
        TerminalService s=service;
        if(!ready||s==null||attached||destroyed)return;
        attached=true;s.resize(cols,rows);s.attach(listener);
    }
    private void command(String action){
        android.content.Intent i=new android.content.Intent(this,TerminalService.class);
        if(action!=null)i.setAction(action);
        if(TerminalService.STOP.equals(action))startService(i);else startForegroundService(i);
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private void state(String s){runOnUiThread(()->{if(!destroyed)status.setText(s);});}
    private void js(String s){runOnUiThread(()->{if(!destroyed)web.evaluateJavascript(s,null);});}
    private void print(byte[] b,int n){String encoded=Base64.encodeToString(b,0,n,Base64.NO_WRAP);js("writeBytes("+JSONObject.quote(encoded)+")");}
    private void print(String s){byte[] b=s.getBytes(java.nio.charset.StandardCharsets.UTF_8);print(b,b.length);}
    private Button btn(String label,Runnable action){Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setTextSize(12);b.setMinWidth(dp(46));b.setMinimumWidth(dp(46));b.setPadding(dp(6),0,dp(6),0);b.setOnClickListener(v->action.run());return b;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.rgb(16,20,25));
        getWindow().setNavigationBarColor(Color.rgb(16,20,25));
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setBackgroundColor(Color.rgb(16,20,25));
        TextView title=new TextView(this);title.setText("Term  /  Ubuntu ARM64");title.setTextSize(20);title.setTextColor(0xffe4edf3);title.setPadding(dp(12),dp(10),dp(12),dp(4));root.addView(title);
        status=new TextView(this);status.setText("Initialisation…");status.setTextColor(0xff74d7b0);status.setPadding(dp(12),0,dp(12),dp(6));root.addView(status);
        HorizontalScrollView scroll=new HorizontalScrollView(this);LinearLayout keys=new LinearLayout(this);scroll.addView(keys);
        keys.addView(btn("Clavier",()->{js("focusTerm()");web.requestFocus();((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(web,InputMethodManager.SHOW_IMPLICIT);}));
        keys.addView(btn("CTRL",()->key("CTRL")));keys.addView(btn("ESC",()->key("\u001b")));keys.addView(btn("TAB",()->key("\t")));
        keys.addView(btn("↑",()->key("\u001b[A")));keys.addView(btn("↓",()->key("\u001b[B")));keys.addView(btn("←",()->key("\u001b[D]")));keys.addView(btn("→",()->key("\u001b[C")));
        keys.addView(btn("Effacer",()->js("clearTerm()")));keys.addView(btn("Redémarrer",()->command(TerminalService.RESTART)));keys.addView(btn("Arrêter",()->command(TerminalService.STOP)));
        root.addView(scroll);
        web=new WebView(this);web.setBackgroundColor(0xff101419);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccessFromFileURLs(false);web.getSettings().setAllowUniversalAccessFromFileURLs(false);
        web.getSettings().setBlockNetworkLoads(true);web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}});
        web.addJavascriptInterface(new Bridge(),"Android");
        root.addView(web,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        command(null);
        bound=bindService(new android.content.Intent(this,TerminalService.class),connection,Context.BIND_AUTO_CREATE);
        web.loadUrl("file:///android_asset/index.html");
    }
    private void key(String k){js("key("+JSONObject.quote(k)+")");}
    private final class Bridge {
        @JavascriptInterface public void ready(){runOnUiThread(()->{ready=true;connectTerminal();});}
        @JavascriptInterface public void input(String value){TerminalService s=service;if(s!=null)s.input(value);}
        @JavascriptInterface public void resize(int c,int r){cols=c;rows=r;TerminalService s=service;if(s!=null)s.resize(c,r);}
    }
    @Override public void onDestroy(){
        destroyed=true;TerminalService s=service;if(s!=null)s.detach(listener);
        if(bound)unbindService(connection);
        web.removeJavascriptInterface("Android");web.destroy();super.onDestroy();
    }
}
