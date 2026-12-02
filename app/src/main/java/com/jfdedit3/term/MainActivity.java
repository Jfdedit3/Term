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
    static { System.loadLibrary("termpty"); }
    private static native long spawn(String[] args,String[] env,int cols,int rows)throws IOException;
    private static native void resizePty(int fd,int cols,int rows);
    private static native void stopPty(int pid);
    private static native int waitPty(int pid);
    private WebView web;
    private TextView status;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private final AtomicBoolean starting=new AtomicBoolean();
    private volatile Session session;
    private volatile int cols=80,rows=24;
    private volatile boolean destroyed=false;
    private static final class Session {
        final int pid;final ParcelFileDescriptor master;
        final InputStream in;final OutputStream out;
        Session(long handle)throws IOException{
            pid=(int)(handle>>>32);master=ParcelFileDescriptor.adoptFd((int)handle);
            in=new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(master.getFileDescriptor()));
            out=new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(master.getFileDescriptor()));
        }
        void close(){try{out.close();}catch(IOException ignored){}try{in.close();}catch(IOException ignored){}try{master.close();}catch(IOException ignored){}}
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
        keys.addView(btn("Effacer",()->js("clearTerm()")));keys.addView(btn("Redémarrer",()->{Session s=session;if(s!=null){state("Arrêt de la session…");stopPty(s.pid);}else start();}));
        root.addView(scroll);
        web=new WebView(this);web.setBackgroundColor(0xff101419);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccessFromFileURLs(false);web.getSettings().setAllowUniversalAccessFromFileURLs(false);
        web.getSettings().setBlockNetworkLoads(true);web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient(){@Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}});
        web.addJavascriptInterface(new Bridge(),"Android");
        root.addView(web,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        web.loadUrl("file:///android_asset/index.html");
    }
    private void key(String k){js("key("+JSONObject.quote(k)+")");}
    private final class Bridge {
        @JavascriptInterface public void ready(){start();}
        @JavascriptInterface public void input(String value){Session s=session;if(s==null||destroyed)return;writer.execute(()->{if(session!=s)return;try{s.out.write(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));s.out.flush();}catch(IOException ignored){}});}
        @JavascriptInterface public void resize(int c,int r){cols=Math.max(2,Math.min(c,500));rows=Math.max(2,Math.min(r,500));Session s=session;if(s!=null)try{resizePty(s.master.getFd(),cols,rows);}catch(IllegalStateException ignored){}}
    }
    private void start(){
        if(destroyed||!starting.compareAndSet(false,true))return;
        worker.execute(()->{
            Session current=null;
            try{
                File root=new Rootfs(this).install(this::state);
                if(destroyed)return;
                String lib=getApplicationInfo().nativeLibraryDir;
                File tmp=new File(getFilesDir(),"proot-tmp");if(!tmp.isDirectory()&&!tmp.mkdirs())throw new IOException("PRoot tmp unavailable");
                String[] args={lib+"/libproot.so","--kill-on-exit","--link2symlink","-0","-r",root.getAbsolutePath(),"-b","/dev","-b","/proc","-b","/sys","-w","/root","/usr/bin/env","-i","HOME=/root","USER=root","LOGNAME=root","SHELL=/bin/bash","TERM=xterm-256color","LANG=C.UTF-8","PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin","/bin/bash","--login","-i"};
                String[] env={"PATH=/system/bin","HOME="+getFilesDir(),"TMPDIR="+tmp,"PROOT_TMP_DIR="+tmp,"PROOT_LOADER="+lib+"/libproot_loader.so","PROOT_LOADER_32="+lib+"/libproot_loader32.so","PROOT_NO_SECCOMP=1","TERM=xterm-256color","LANG=C.UTF-8"};
                current=new Session(spawn(args,env,cols,rows));session=current;
                if(destroyed)stopPty(current.pid);
                state("Ubuntu 24.04 LTS · ARM64 · PRoot");
                byte[] buf=new byte[16384];int n;
                try{while((n=current.in.read(buf))!=-1){if(n>0)print(buf,n);}}catch(IOException ignored){}
                int code=waitPty(current.pid);
                print("\r\n[Session terminée : "+code+". Appuyez sur Redémarrer.]\r\n");
                state("Session terminée ("+code+")");
            }catch(Exception e){state("Erreur : "+e.getMessage());StringWriter trace=new StringWriter();e.printStackTrace(new PrintWriter(trace));print("\r\n[Erreur]\r\n"+trace.toString().replace("\n","\r\n")+"\r\n");android.util.Log.e("Term","Ubuntu startup failed",e);}
            finally{session=null;if(current!=null)current.close();starting.set(false);}
        });
    }
    @Override protected void onDestroy(){destroyed=true;Session s=session;if(s!=null)stopPty(s.pid);worker.shutdown();writer.shutdown();web.removeJavascriptInterface("Android");web.destroy();super.onDestroy();}
}
