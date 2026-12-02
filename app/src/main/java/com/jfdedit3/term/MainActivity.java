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
    private LinearLayout tabBar;
    private volatile TerminalService service;
    private boolean bound,ready,destroyed,attached,resumed,permissionRequested;
    private File pendingUpdate, pendingLogSave;
    private boolean exportingLogs;
    private static final int SAVE_LOG_ZIP=301;
    private volatile int cols=80,rows=24;
    private final TerminalService.Listener listener=new TerminalService.Listener(){
        public void state(String s){MainActivity.this.state(s);}
        public void output(byte[] b){print(b,b.length);}
        public void updateReady(File apk){pendingUpdate=apk;offerUpdate();}
        public void tabsChanged(){refreshTabs();}
        public void resetTerminal(){js("resetTerm()");}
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
    private void refreshTabs(){
        if(tabBar==null)return;tabBar.removeAllViews();
        TerminalService s=service;if(s==null)return;
        for(TerminalService.TabInfo t:s.tabList()){
            Button tab=btn((t.id==s.activeId()?"● ":"")+t.name,()->s.select(t.id));
            tab.setTextColor(t.id==s.activeId()?0xff74d7b0:0xffe4edf3);
            tab.setOnLongClickListener(v->{tabOptions(t);return true;});
            tabBar.addView(tab);
        }
    }
    private void tabOptions(TerminalService.TabInfo t){
        TerminalService s=service;if(s==null)return;
        new android.app.AlertDialog.Builder(this).setTitle(t.name)
            .setItems(new String[]{"Renommer","Fermer la session"},(d,i)->{
                if(i==0){EditText name=new EditText(this);name.setSingleLine(true);name.setText(t.name);
                    new android.app.AlertDialog.Builder(this).setTitle("Renommer").setView(name).setNegativeButton("Annuler",null)
                        .setPositiveButton("OK",(dialog,w)->s.rename(t.id,name.getText().toString())).show();
                }else new android.app.AlertDialog.Builder(this).setTitle("Fermer "+t.name+" ?").setMessage("Les commandes en cours dans cette session seront arrêtées.")
                    .setNegativeButton("Annuler",null).setPositiveButton("Fermer",(dialog,w)->s.closeTab(t.id)).show();
            }).show();
    }
    private void sessionMenu(){
        TerminalService s=service;if(s==null)return;
        java.util.List<TerminalService.TabInfo> tabs=s.tabList();
        String[] names=new String[tabs.size()+1];names[0]="+ Nouvelle session";
        for(int i=0;i<tabs.size();i++){TerminalService.TabInfo t=tabs.get(i);names[i+1]=(t.id==s.activeId()?"● ":"")+t.name+" — "+(t.running?"active":"arrêtée");}
        new android.app.AlertDialog.Builder(this).setTitle("Sessions Ubuntu").setItems(names,(d,i)->{if(i==0)command(TerminalService.NEW);else s.select(tabs.get(i-1).id);}).show();
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private void state(String s){runOnUiThread(()->{if(!destroyed)status.setText(s);});}
    private void js(String s){runOnUiThread(()->{if(!destroyed)web.evaluateJavascript(s,null);});}
    private void print(byte[] b,int n){String encoded=Base64.encodeToString(b,0,n,Base64.NO_WRAP);js("writeBytes("+JSONObject.quote(encoded)+")");}
    private void print(String s){byte[] b=s.getBytes(java.nio.charset.StandardCharsets.UTF_8);print(b,b.length);}
    private Button btn(String label,Runnable action){Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setTextSize(12);b.setMinWidth(dp(46));b.setMinimumWidth(dp(46));b.setPadding(dp(6),0,dp(6),0);b.setOnClickListener(v->action.run());return b;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        if(b!=null){String path=b.getString("pendingLogSave");if(path!=null)pendingLogSave=new File(path);}
        getWindow().setStatusBarColor(Color.rgb(16,20,25));
        getWindow().setNavigationBarColor(Color.rgb(16,20,25));
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setBackgroundColor(Color.rgb(16,20,25));
        TextView title=new TextView(this);title.setText("Term  /  Ubuntu ARM64");title.setTextSize(20);title.setTextColor(0xffe4edf3);title.setPadding(dp(12),dp(10),dp(12),dp(4));LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));header.addView(btn("Logs ZIP",()->exportLogs()));root.addView(header);
        LinearLayout sessions=new LinearLayout(this);sessions.addView(btn("☰",()->sessionMenu()));sessions.addView(btn("+",()->command(TerminalService.NEW)));
        HorizontalScrollView tabScroll=new HorizontalScrollView(this);tabScroll.setHorizontalScrollBarEnabled(false);tabBar=new LinearLayout(this);tabScroll.addView(tabBar);sessions.addView(tabScroll,new LinearLayout.LayoutParams(0,-2,1));root.addView(sessions);
        status=new TextView(this);status.setText("Initialisation…");status.setTextColor(0xff74d7b0);status.setPadding(dp(12),0,dp(12),dp(6));root.addView(status);
        HorizontalScrollView scroll=new HorizontalScrollView(this);LinearLayout keys=new LinearLayout(this);scroll.addView(keys);
        keys.addView(btn("Clavier",()->{js("focusTerm()");web.requestFocus();((InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(web,InputMethodManager.SHOW_IMPLICIT);}));
        keys.addView(btn("CTRL",()->key("CTRL")));keys.addView(btn("ESC",()->key("\u001b")));keys.addView(btn("TAB",()->key("\t")));
        keys.addView(btn("↑",()->key("\u001b[A")));keys.addView(btn("↓",()->key("\u001b[B")));keys.addView(btn("←",()->key("\u001b[D]")));keys.addView(btn("→",()->key("\u001b[C")));
        keys.addView(btn("Effacer",()->js("clearTerm()")));keys.addView(btn("Redémarrer",()->command(TerminalService.RESTART)));keys.addView(btn("Arrêter",()->{TerminalService s=service;if(s!=null)s.stopActive();}));keys.addView(btn("Mise à jour",()->{TerminalService s=service;if(s!=null)s.requestUpdate();}));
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
        @JavascriptInterface public void resize(int c,int r){cols=c;rows=r;runOnUiThread(()->{TerminalService s=service;if(s!=null)s.resize(c,r);});}
    }
    private void exportLogs(){
        if(exportingLogs)return;
        CheckBox include=new CheckBox(this);
        include.setText("Inclure la sortie des terminaux et les logs APT (peut contenir des données privées)");
        include.setChecked(false);
        LinearLayout content=new LinearLayout(this);content.setOrientation(1);content.setPadding(dp(20),dp(8),dp(20),dp(8));
        TextView explanation=new TextView(this);explanation.setText("Créer un ZIP local des diagnostics Term, erreurs Java, états des sessions et informations Android. Aucun envoi automatique.");
        content.addView(explanation);content.addView(include);
        new android.app.AlertDialog.Builder(this).setTitle("Exporter les logs").setView(content)
            .setNegativeButton("Annuler",null).setPositiveButton("Créer ZIP",(d,w)->{
                boolean full=include.isChecked();
                TerminalService s=service;
                java.util.Map<String,byte[]> output=full&&s!=null?s.diagnosticOutput():java.util.Collections.emptyMap();
                String summary=s==null?"Terminal service unavailable\n":s.diagnosticSummary();
                exportingLogs=true;
                Toast.makeText(this,"Création du ZIP…",Toast.LENGTH_SHORT).show();
                Context app=getApplicationContext();
                DiagnosticLog.IO.execute(()->{
                    try{
                        File zip=DiagnosticLog.export(app,output,summary,full);
                        runOnUiThread(()->{exportingLogs=false;if(!destroyed)showLogOptions(zip);});
                    }catch(Exception e){
                        DiagnosticLog.error(app,"ZIP export failed",e);
                        runOnUiThread(()->{exportingLogs=false;if(!destroyed)Toast.makeText(this,"Erreur ZIP : "+e.getMessage(),Toast.LENGTH_LONG).show();});
                    }
                });
            }).show();
    }
    private void showLogOptions(File zip){
        new android.app.AlertDialog.Builder(this).setTitle("ZIP prêt")
            .setMessage(zip.getName()+"\nVérifie le contenu avant de le partager.")
            .setNegativeButton("Fermer",null)
            .setNeutralButton("Enregistrer",(d,w)->{
                pendingLogSave=zip;
                android.content.Intent intent=new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);
                intent.setType("application/zip");intent.putExtra(android.content.Intent.EXTRA_TITLE,zip.getName());
                try{startActivityForResult(intent,SAVE_LOG_ZIP);}catch(Exception e){pendingLogSave=null;Toast.makeText(this,e.toString(),Toast.LENGTH_LONG).show();}
            })
            .setPositiveButton("Partager",(d,w)->{
                try{
                    android.net.Uri uri=androidx.core.content.FileProvider.getUriForFile(this,getPackageName()+".updates",zip);
                    android.content.Intent share=new android.content.Intent(android.content.Intent.ACTION_SEND);
                    share.setType("application/zip");share.putExtra(android.content.Intent.EXTRA_STREAM,uri);
                    share.setClipData(android.content.ClipData.newRawUri("Term logs",uri));
                    share.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(android.content.Intent.createChooser(share,"Partager les logs Term"));
                }catch(Exception e){Toast.makeText(this,e.toString(),Toast.LENGTH_LONG).show();}
            }).show();
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,android.content.Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode!=SAVE_LOG_ZIP)return;
        File zip=pendingLogSave;pendingLogSave=null;
        if(resultCode!=RESULT_OK||zip==null||data==null||data.getData()==null)return;
        android.net.Uri destination=data.getData();Context app=getApplicationContext();
        DiagnosticLog.IO.execute(()->{
            try(InputStream in=new FileInputStream(zip);OutputStream out=app.getContentResolver().openOutputStream(destination,"w")){
                if(out==null)throw new IOException("Cannot open destination");
                byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
                runOnUiThread(()->{if(!destroyed)Toast.makeText(this,"ZIP enregistré",Toast.LENGTH_SHORT).show();});
            }catch(Exception e){runOnUiThread(()->{if(!destroyed)Toast.makeText(this,"Erreur : "+e.getMessage(),Toast.LENGTH_LONG).show();});}
        });
    }
    private void offerUpdate(){
        if(!resumed||pendingUpdate==null||destroyed)return;
        if(!getPackageManager().canRequestPackageInstalls()){
            if(permissionRequested)return;
            permissionRequested=true;
            new android.app.AlertDialog.Builder(this).setTitle("Autoriser les mises à jour")
              .setMessage("Autorise Term à installer ses APK signés depuis GitHub.")
              .setNegativeButton("Annuler",(d,w)->{permissionRequested=false;pendingUpdate=null;})
              .setPositiveButton("Paramètres",(d,w)->startActivity(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,android.net.Uri.parse("package:"+getPackageName())))).show();
            return;
        }
        File apk=pendingUpdate;pendingUpdate=null;permissionRequested=false;
        try{
            android.net.Uri uri=androidx.core.content.FileProvider.getUriForFile(this,getPackageName()+".updates",apk);
            android.content.Intent install=new android.content.Intent(android.content.Intent.ACTION_VIEW);
            install.setDataAndType(uri,"application/vnd.android.package-archive");
            install.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(install);
            TerminalService s=service;if(s!=null)s.consumedUpdate(apk);
        }catch(Exception e){print("\r\n[upd] Impossible d'ouvrir l'installateur : "+e+"\r\n");}
    }
    @Override protected void onResume(){super.onResume();resumed=true;offerUpdate();}
    @Override protected void onPause(){resumed=false;super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);if(pendingLogSave!=null)out.putString("pendingLogSave",pendingLogSave.getAbsolutePath());}
    @Override public void onDestroy(){
        destroyed=true;TerminalService s=service;if(s!=null)s.detach(listener);
        if(bound)unbindService(connection);
        web.removeJavascriptInterface("Android");web.destroy();super.onDestroy();
    }
}
