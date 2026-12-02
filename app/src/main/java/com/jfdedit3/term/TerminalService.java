package com.jfdedit3.term;

import android.app.*;
import android.content.*;
import android.os.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;

public final class TerminalService extends Service {
    static { System.loadLibrary("termpty"); }
    private static native long spawn(String[] args,String[] env,int cols,int rows)throws IOException;
    private static native void resizePty(int fd,int cols,int rows);
    private static native void stopPty(int pid);
    private static native void forceStopPty(int pid);
    private static native int tryWaitPty(int pid);
    private static native int[] inheritedGroupIds() throws IOException;
    static final String STOP="com.jfdedit3.term.STOP";
    static final String RESTART="com.jfdedit3.term.RESTART";
    static final String NEW="com.jfdedit3.term.NEW";
    private static final String CHANNEL="ubuntu_session";
    private static final int NOTICE=101,HISTORY_LIMIT=512*1024,MAX_TABS=8;
    private static final String BOOTSTRAP =
        "cd /root || cd / || true\n"+
        "printf '\\n[Term] Verification du moteur Linux...\\n'\n"+
        "if pwd -P >/dev/null && stat /root /etc >/dev/null && /usr/bin/gpgv --version >/dev/null 2>&1; then\n"+
        "  printf '[Term] Acces fichiers et GPG : OK\\n'\n"+
        "  printf 'APT::Sandbox::User \"root\";\\n' > /etc/apt/apt.conf.d/99term-sandbox\n"+
        "  export DEBIAN_FRONTEND=noninteractive\n"+
        "  term_apt() { apt-get -o APT::Sandbox::User=root -o Acquire::Retries=2 -o Acquire::http::Timeout=30 -o Acquire::https::Timeout=30 -o DPkg::Lock::Timeout=60 \"$@\"; }\n"+
        "  if [ ! -f /root/.term-default-packages-v1 ] || ! command -v curl >/dev/null || [ -n \"$(dpkg --audit 2>&1)\" ]; then\n"+
        "    printf '\\n[Term] Verification et reparation des paquets...\\n'\n"+
        "    if term_apt update && { dpkg --configure -a || { term_apt -f install -y && dpkg --configure -a; }; } && term_apt -f install -y && term_apt install -y --no-install-recommends curl wget git unzip zip ca-certificates nano python3 nodejs npm && dpkg --configure -a; then\n"+
        "      touch /root/.term-default-packages-v1\n"+
        "      printf '\\n[Term] Outils essentiels installes et paquets repares.\\n'\n"+
        "    else\n"+
        "      rm -f /root/.term-default-packages-v1\n"+
        "      printf '\\n[Term] Reparation incomplete. Reessai au prochain demarrage de Term.\\n'\n"+
        "    fi\n"+
        "  fi\n"+
        "  unset DEBIAN_FRONTEND\n"+
        "  unset -f term_apt\n"+
        "else\n"+
        "  printf '[Term] Echec du diagnostic PRoot. APT non lance. Envoyez les erreurs ci-dessus.\\n'\n"+
        "  pwd -P; stat /root /etc; /usr/bin/gpgv --version\n"+
        "fi\n"+
        "exec /bin/bash --login -i\n";

    interface Listener {
        void state(String value);
        void output(byte[] bytes);
        void updateReady(File apk);
        void tabsChanged();
        void resetTerminal();
    }
    static final class TabInfo {
        final int id; final String name,status; final boolean running;
        TabInfo(Tab t){id=t.id;name=t.name;status=t.status;running=t.running;}
    }
    private static final class Tab {
        final int id; String name,status="Préparation Ubuntu…";
        final ArrayDeque<byte[]> history=new ArrayDeque<>();
        int historyBytes;
        final ExecutorService writer=Executors.newSingleThreadExecutor();
        volatile Session session;
        volatile boolean stop;
        volatile long deadline;
        volatile int cols=80,rows=24;
        boolean running,close,restart;
        Tab(int id){this.id=id;name="Terminal "+id;}
    }
    final class LocalBinder extends Binder { TerminalService service(){return TerminalService.this;} }
    private final LocalBinder binder=new LocalBinder();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService workers=Executors.newCachedThreadPool(),updates=Executors.newSingleThreadExecutor();
    private final LinkedHashMap<Integer,Tab> tabs=new LinkedHashMap<>();
    private final LinkedHashMap<String,byte[]> closedOutput=new LinkedHashMap<>();
    private final Object rootLock=new Object();
    private File preparedRoot;
    private boolean bootstrapClaimed;
    private Listener listener;
    private volatile Tab active;
    private int nextId=1,cols=80,rows=24;
    private volatile boolean destroyed;
    private boolean foreground,updating;
    private File pendingApk,updateRequest;
    private PowerManager.WakeLock wake;
    private final Runnable checkUpdateRequest=new Runnable(){public void run(){
        if(destroyed)return;
        File request=updateRequest;
        if(request!=null&&request.exists()&&request.delete())requestUpdate();
        main.postDelayed(this,750);
    }};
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


    @Override public void onCreate(){
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,"Sessions Ubuntu",NotificationManager.IMPORTANCE_LOW));
        wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Term:Ubuntu");
        wake.setReferenceCounted(false);
        main.post(checkUpdateRequest);
    }
    private Notification notice(){
        int flags=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        PendingIntent show=PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),flags);
        PendingIntent stop=PendingIntent.getService(this,2,new Intent(this,TerminalService.class).setAction(STOP),flags);
        int live=0;for(Tab t:tabs.values())if(t.running)live++;
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Term · Ubuntu ARM64").setContentText(live+" session(s) active(s)")
            .setContentIntent(show).setOnlyAlertOnce(true).setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel,"Tout arrêter",stop).build();
    }
    private void ensureForeground(){if(!foreground){startForeground(NOTICE,notice());foreground=true;}if(!wake.isHeld())wake.acquire();}
    private void changed(){
        if(listener!=null)listener.tabsChanged();
        if(foreground)getSystemService(NotificationManager.class).notify(NOTICE,notice());
    }
    private void idleCheck(){
        for(Tab t:tabs.values())if(t.running)return;
        if(updating)return;
        if(wake.isHeld())wake.release();
        if(foreground){stopForeground(STOP_FOREGROUND_REMOVE);foreground=false;}
        stopSelf();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        String action=intent==null?null:intent.getAction();
        if(STOP.equals(action)){for(Tab t:new ArrayList<>(tabs.values()))stop(t,false,false);idleCheck();return START_NOT_STICKY;}
        ensureForeground();
        if(NEW.equals(action))newTab();
        else if(RESTART.equals(action)){if(active==null)newTab();else stop(active,true,false);}
        else if(tabs.isEmpty())newTab();
        else idleCheck();
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent){return binder;}
    List<TabInfo> tabList(){List<TabInfo> result=new ArrayList<>();for(Tab t:tabs.values())result.add(new TabInfo(t));return result;}
    int activeId(){Tab t=active;return t==null?-1:t.id;}
    void attach(Listener next){listener=next;replay();changed();if(pendingApk!=null)next.updateReady(pendingApk);}
    void detach(Listener previous){if(listener==previous)listener=null;}
    private void replay(){
        if(listener==null)return;
        listener.resetTerminal();
        Tab t=active;
        if(t==null){listener.state("Aucune session · + pour ouvrir");return;}
        listener.state(t.status);
        for(byte[] b:t.history)listener.output(b);
    }
    void select(int id){Tab t=tabs.get(id);if(t==null||active==t)return;active=t;resize(cols,rows);replay();changed();}
    void rename(int id,String name){Tab t=tabs.get(id);if(t==null)return;name=name.trim();if(name.isEmpty())return;t.name=name.substring(0,Math.min(name.length(),40));changed();}
    void closeTab(int id){Tab t=tabs.get(id);if(t!=null)stop(t,false,true);}
    void stopActive(){Tab t=active;if(t!=null)stop(t,false,false);}
    void newTab(){
        if(tabs.size()>=MAX_TABS){print(active,"\r\n[Term] Maximum de 8 sessions.\r\n");idleCheck();return;}
        ensureForeground();
        Tab t=new Tab(nextId++);tabs.put(t.id,t);active=t;t.cols=cols;t.rows=rows;
        replay();start(t);changed();
    }
    private void remove(Tab t){
        closedOutput.put("terminal/closed-"+t.id+".log",snapshot(t));
        while(closedOutput.size()>4)closedOutput.remove(closedOutput.keySet().iterator().next());
        DiagnosticLog.event(this,"Session "+t.id+" closed");
        tabs.remove(t.id);t.writer.shutdownNow();
        if(active==t){active=null;for(Tab other:tabs.values())active=other;replay();}
        changed();idleCheck();
    }
    private void state(Tab t,String value){
        DiagnosticLog.event(this,"Session "+t.id+": "+value);
        main.post(()->{if(destroyed||tabs.get(t.id)!=t)return;t.status=value;if(active==t&&listener!=null)listener.state(value);changed();});
    }
    private void print(Tab t,byte[] b,int n){
        if(t==null)return;
        byte[] copy=Arrays.copyOf(b,n);
        main.post(()->{if(destroyed||tabs.get(t.id)!=t)return;
            t.history.addLast(copy);t.historyBytes+=copy.length;
            while(t.historyBytes>HISTORY_LIMIT&&!t.history.isEmpty())t.historyBytes-=t.history.removeFirst().length;
            if(active==t&&listener!=null)listener.output(copy);
        });
    }
    private void print(Tab t,String s){byte[] b=s.getBytes(StandardCharsets.UTF_8);print(t,b,b.length);}
    void input(String value){
        Tab t=active;if(t==null)return;
        Session s=t.session;if(s==null||destroyed||t.stop)return;
        try{t.writer.execute(()->{if(t.session!=s||t.stop)return;try{s.out.write(value.getBytes(StandardCharsets.UTF_8));s.out.flush();}catch(IOException ignored){}});}
        catch(RejectedExecutionException ignored){}
    }
    void resize(int c,int r){
        cols=Math.max(2,Math.min(c,500));rows=Math.max(2,Math.min(r,500));
        Tab t=active;if(t==null)return;t.cols=cols;t.rows=rows;
        Session s=t.session;if(s!=null)try{resizePty(s.master.getFd(),cols,rows);}catch(IllegalStateException ignored){}
    }
    private void stop(Tab t,boolean restart,boolean close){
        t.restart=restart;t.close=close;
        if(!t.running){if(close)remove(t);else if(restart){ensureForeground();start(t);}else idleCheck();return;}
        t.deadline=SystemClock.elapsedRealtime()+1500;t.stop=true;
        state(t,"Arrêt de la session…");
    }
    private File prepare(Tab t)throws Exception{
        synchronized(rootLock){
            if(t.stop||destroyed)throw new InterruptedIOException("Session arrêtée");
            if(preparedRoot==null){
                File root=new Rootfs(this).install(v->state(t,v),()->destroyed||t.stop);
                try{GuestGroups.sync(root,inheritedGroupIds());}
                catch(Exception e){android.util.Log.w("Term","Unable to register Android group names in Ubuntu",e);DiagnosticLog.error(this,"Group sync failed",e);}
                installUpdateCommand(root);
                preparedRoot=root;
            }
            return preparedRoot;
        }
    }
    private void start(Tab tab){
        if(destroyed||tab.running)return;
        tab.running=true;tab.stop=false;tab.restart=false;tab.close=false;
        state(tab,"Préparation Ubuntu…");changed();
        workers.execute(()->{
            Session current=null;boolean reaped=false,bootstrap=false;
            try{
                File root=prepare(tab);if(destroyed||tab.stop)return;
                synchronized(rootLock){if(!bootstrapClaimed){bootstrapClaimed=true;bootstrap=true;}}
                String lib=getApplicationInfo().nativeLibraryDir;
                File tmp=new File(getFilesDir(),"proot-tmp-"+tab.id);if(!tmp.isDirectory()&&!tmp.mkdirs())throw new IOException("PRoot tmp unavailable");
                String[] args={lib+"/libproot.so","--kill-on-exit","--link2symlink","-0","-r",root.getAbsolutePath(),"-b","/dev","-b","/proc","-b","/sys","-w","/root","/usr/bin/env","-i","HOME=/root","USER=root","LOGNAME=root","SHELL=/bin/bash","TERM=xterm-256color","LANG=C.UTF-8","GLIBC_TUNABLES=glibc.pthread.rseq=0","PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin","/bin/bash","-c",bootstrap?BOOTSTRAP:"exec /bin/bash --login -i"};
                String[] env={"PATH=/system/bin","HOME="+getFilesDir(),"TMPDIR="+tmp,"PROOT_TMP_DIR="+tmp,"PROOT_LOADER="+lib+"/libproot_loader.so","PROOT_LOADER_32="+lib+"/libproot_loader32.so","TERM=xterm-256color","LANG=C.UTF-8"};
                current=new Session(spawn(args,env,tab.cols,tab.rows));tab.session=current;
                state(tab,"Ubuntu 24.04 LTS · ARM64 · PRoot");
                byte[] buf=new byte[16384];
                android.system.StructPollfd poll=new android.system.StructPollfd();
                poll.fd=current.master.getFileDescriptor();poll.events=(short)android.system.OsConstants.POLLIN;
                boolean hup=false,killed=false,eof=false;
                int code;
                while(true){
                    if(destroyed||tab.stop){
                        if(!hup){stopPty(current.pid);hup=true;}
                        if(!killed&&(destroyed||SystemClock.elapsedRealtime()>=tab.deadline)){DiagnosticLog.event(this,"Session "+tab.id+": forced PRoot stop");forceStopPty(current.pid);killed=true;}
                    }
                    if(!eof){
                        poll.revents=0;
                        try{
                            if(android.system.Os.poll(new android.system.StructPollfd[]{poll},150)>0){
                                if((poll.revents&android.system.OsConstants.POLLIN)!=0){
                                    int n=current.in.read(buf);if(n<0)eof=true;else if(n>0)print(tab,buf,n);
                                }else if(poll.revents!=0)eof=true;
                            }
                        }catch(android.system.ErrnoException e){if(e.errno!=android.system.OsConstants.EINTR)eof=true;}
                        catch(IOException e){eof=true;}
                    }else SystemClock.sleep(100);
                    code=tryWaitPty(current.pid);
                    if(code!=-2){reaped=true;break;}
                }
                print(tab,"\r\n[Session terminée : "+code+"]\r\n");state(tab,"Session terminée ("+code+")");
            }catch(Exception e){
                if(!tab.stop&&!destroyed){state(tab,"Erreur : "+e.getMessage());print(tab,"\r\n[Erreur] "+e+"\r\n");android.util.Log.e("Term","Session failed",e);DiagnosticLog.error(this,"Session "+tab.id+" failed",e);}
            }finally{
                if(current!=null){
                    if(!reaped){forceStopPty(current.pid);while(tryWaitPty(current.pid)==-2)SystemClock.sleep(50);}
                    tab.session=null;current.close();
                }
                if(bootstrap){synchronized(rootLock){bootstrapClaimed=false;}}
                main.post(()->{
                    tab.running=false;if(destroyed)return;
                    if(tab.close){remove(tab);return;}
                    if(tab.restart){start(tab);return;}
                    if(tab.stop){tab.status="Session arrêtée";if(active==tab&&listener!=null)listener.state(tab.status);}
                    changed();idleCheck();
                });
            }
        });
    }
    private static byte[] snapshot(Tab t){
        ByteArrayOutputStream out=new ByteArrayOutputStream(t.historyBytes);
        for(byte[] b:t.history)out.write(b,0,b.length);
        return out.toByteArray();
    }
    Map<String,byte[]> diagnosticOutput(){
        Map<String,byte[]> result=new LinkedHashMap<>(closedOutput);
        for(Tab t:tabs.values())result.put("terminal/session-"+t.id+".log",snapshot(t));
        return result;
    }
    String diagnosticSummary(){
        StringBuilder text=new StringBuilder("Active tab: "+activeId()+"\n");
        for(Tab t:tabs.values()){
            Session session=t.session;
            text.append("Session ").append(t.id).append(" | ").append(t.status)
                .append(" | running=").append(t.running).append(" | stopRequested=").append(t.stop)
                .append(" | pid=").append(session==null?"none":String.valueOf(session.pid))
                .append(" | size=").append(t.cols).append('x').append(t.rows).append('\n');
        }
        return text.toString();
    }
    void requestUpdate(){
        if(destroyed||updating)return;
        updating=true;ensureForeground();Tab target=active;DiagnosticLog.event(this,"Update check started");
        print(target,"\r\n[upd] Recherche de la dernière release GitHub…\r\n");
        updates.execute(()->{
            try{
                File apk=ReleaseUpdater.download(this,v->print(target,v));
                main.post(()->{if(destroyed)return;updating=false;if(apk!=null){pendingApk=apk;print(target,"\r\n[upd] APK vérifié. Confirmez l'installation Android.\r\n");if(listener!=null)listener.updateReady(apk);}idleCheck();});
            }catch(Exception e){DiagnosticLog.error(this,"Update failed",e);main.post(()->{updating=false;print(target,"\r\n[upd] Erreur : "+e.getMessage()+"\r\n");idleCheck();});}
        });
    }
    void consumedUpdate(File apk){if(apk.equals(pendingApk))pendingApk=null;}
    private void installUpdateCommand(File root)throws IOException{
        File bin=new File(root,"usr/local/bin");
        if(!bin.isDirectory()&&!bin.mkdirs())throw new IOException("Cannot create /usr/local/bin");
        File script=new File(bin,"upd");
        // Replace rather than follow an existing symbolic link.
        java.nio.file.Files.deleteIfExists(script.toPath());
        try(FileOutputStream out=new FileOutputStream(script)){
            out.write(("#!/bin/sh\n: > /root/.term-upd-request || exit 1\nprintf 'Term: recherche de mise a jour...\\n'\n").getBytes(StandardCharsets.UTF_8));
        }
        try{android.system.Os.chmod(script.getPath(),0755);}catch(android.system.ErrnoException e){throw new IOException(e);}
        File request=new File(root,"root/.term-upd-request");
        java.nio.file.Files.deleteIfExists(request.toPath());
        main.post(()->updateRequest=request);
    }

    @Override public void onTaskRemoved(Intent rootIntent){super.onTaskRemoved(rootIntent);}
    @Override public void onDestroy(){
        destroyed=true;listener=null;main.removeCallbacks(checkUpdateRequest);updates.shutdownNow();
        for(Tab t:tabs.values()){t.stop=true;t.deadline=0;t.writer.shutdownNow();}
        if(wake.isHeld())wake.release();workers.shutdown();super.onDestroy();
    }
}
