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
    static final String STOP="com.jfdedit3.term.STOP";
    static final String RESTART="com.jfdedit3.term.RESTART";
    private static final String CHANNEL="ubuntu_session";
    private static final int NOTICE=101, HISTORY_LIMIT=512*1024;
    private static final String BOOTSTRAP =
        "cd /root || cd / || true\n"+
        "printf '\\n[Term] Verification du moteur Linux...\\n'\n"+
        "if pwd -P >/dev/null && stat /root /etc >/dev/null && /usr/bin/gpgv --version >/dev/null 2>&1; then\n"+
        "  printf '[Term] Acces fichiers et GPG : OK\\n'\n"+
        "  printf 'APT::Sandbox::User \"root\";\\n' > /etc/apt/apt.conf.d/99term-sandbox\n"+
        "  if [ ! -f /root/.term-default-packages-v1 ] || ! command -v curl >/dev/null; then\n"+
        "  printf '\\n[Term] Installation des outils Ubuntu (connexion Internet requise)...\\n'\n"+
        "  export DEBIAN_FRONTEND=noninteractive\n"+
        "  if apt-get -o APT::Sandbox::User=root -o Acquire::Retries=2 -o Acquire::http::Timeout=30 -o Acquire::https::Timeout=30 update &&\n"+
        "     apt-get -o APT::Sandbox::User=root -o Acquire::Retries=2 -o Acquire::http::Timeout=30 -o Acquire::https::Timeout=30 install -y --no-install-recommends curl wget git unzip zip ca-certificates nano python3 nodejs npm; then\n"+
        "    touch /root/.term-default-packages-v1\n"+
        "    printf '\\n[Term] Outils essentiels installes.\\n'\n"+
        "  else\n"+
        "    printf '\\n[Term] Installation incomplete. Reessai au prochain demarrage de la session.\\n'\n"+
        "  fi\n"+
        "  unset DEBIAN_FRONTEND\n"+
        "  fi\n"+
        "else\n"+
        "  printf '[Term] Echec du diagnostic PRoot. APT non lance. Envoyez les erreurs ci-dessus.\\n'\n"+
        "  pwd -P; stat /root /etc; /usr/bin/gpgv --version\n"+
        "fi\n"+
        "exec /bin/bash --login -i\n";
    interface Listener { void state(String value); void output(byte[] bytes); void updateReady(File apk); }
    final class LocalBinder extends Binder { TerminalService service(){return TerminalService.this;} }
    private final LocalBinder binder=new LocalBinder();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService writer=Executors.newSingleThreadExecutor();
    private final ArrayDeque<byte[]> history=new ArrayDeque<>();
    private int historyBytes;
    private Listener listener;
    private String status="Initialisation…";
    private volatile Session session;
    private volatile int cols=80,rows=24;
    private volatile boolean destroyed,stopRequested;
    private volatile long stopDeadline;
    private final ExecutorService updates=Executors.newSingleThreadExecutor();
    private boolean updating;
    private File pendingApk;
    private File updateRequest;
    private final Runnable checkUpdateRequest=new Runnable(){public void run(){
        if(destroyed)return;
        File request=updateRequest;
        if(request!=null&&request.exists()&&request.delete())requestUpdate();
        main.postDelayed(this,750);
    }};
    private boolean running,restartRequested,foreground;
    private PowerManager.WakeLock wake;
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
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,"Session Ubuntu",NotificationManager.IMPORTANCE_LOW));
        wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Term:Ubuntu");
        wake.setReferenceCounted(false);
        main.post(checkUpdateRequest);
    }
    private Notification notice(){
        int flags=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        Intent open=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent show=PendingIntent.getActivity(this,1,open,flags);
        PendingIntent stop=PendingIntent.getService(this,2,new Intent(this,TerminalService.class).setAction(STOP),flags);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Term · Ubuntu ARM64").setContentText(status).setContentIntent(show)
            .setOnlyAlertOnce(true).setOngoing(true).addAction(android.R.drawable.ic_menu_close_clear_cancel,"Arrêter",stop).build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        String action=intent==null?null:intent.getAction();
        if(STOP.equals(action)){requestStop(false);return START_NOT_STICKY;}
        if(!foreground){startForeground(NOTICE,notice());foreground=true;}
        if(RESTART.equals(action))requestStop(true);
        else if(!running)startSession();
        else if(stopRequested)restartRequested=true;
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent){return binder;}
    void attach(Listener next){
        listener=next;next.state(status);
        for(byte[] b:history)next.output(b);
        if(pendingApk!=null)next.updateReady(pendingApk);
    }
    void requestUpdate(){
        if(destroyed||updating)return;
        updating=true;
        print("\r\n[upd] Recherche de la dernière release GitHub…\r\n");
        updates.execute(()->{
            try{
                File apk=ReleaseUpdater.download(this,this::print);
                main.post(()->{if(destroyed)return;updating=false;if(apk!=null){pendingApk=apk;
                    print("\r\n[upd] APK vérifié. Confirmez l'installation Android.\r\n");
                    if(listener!=null)listener.updateReady(apk);
                }});
            }catch(Exception e){main.post(()->{updating=false;print("\r\n[upd] Erreur : "+e.getMessage()+"\r\n");});}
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
    void detach(Listener previous){if(listener==previous)listener=null;}
    private void state(String value){
        main.post(()->{if(destroyed)return;status=value;
            if(listener!=null)listener.state(value);
            if(foreground)getSystemService(NotificationManager.class).notify(NOTICE,notice());
        });
    }
    private void print(byte[] b,int n){
        byte[] copy=Arrays.copyOf(b,n);
        main.post(()->{if(destroyed)return;
            history.addLast(copy);historyBytes+=copy.length;
            while(historyBytes>HISTORY_LIMIT&&!history.isEmpty())historyBytes-=history.removeFirst().length;
            if(listener!=null)listener.output(copy);
        });
    }
    private void print(String s){byte[] b=s.getBytes(StandardCharsets.UTF_8);print(b,b.length);}
    void input(String value){
        Session s=session;if(s==null||destroyed||stopRequested)return;
        try{writer.execute(()->{if(session!=s||stopRequested)return;
            try{s.out.write(value.getBytes(StandardCharsets.UTF_8));s.out.flush();}catch(IOException ignored){}
        });}catch(RejectedExecutionException ignored){}
    }
    void resize(int c,int r){
        cols=Math.max(2,Math.min(c,500));rows=Math.max(2,Math.min(r,500));
        Session s=session;if(s!=null)try{resizePty(s.master.getFd(),cols,rows);}catch(IllegalStateException ignored){}
    }
    private void requestStop(boolean restart){
        restartRequested=restart;
        if(!running){if(restart)startSession();else finishService();return;}
        stopDeadline=SystemClock.elapsedRealtime()+1500;
        stopRequested=true;state("Arrêt de la session…");
        Session s=session;if(s!=null)stopPty(s.pid);
    }
    private void finishService(){
        if(wake.isHeld())wake.release();
        if(foreground){stopForeground(STOP_FOREGROUND_REMOVE);foreground=false;}
        stopSelf();
    }
    private void startSession(){
        if(destroyed||running)return;
        running=true;stopRequested=false;restartRequested=false;
        if(!wake.isHeld())wake.acquire();
        state("Préparation Ubuntu…");
        worker.execute(()->{
            Session current=null;
            try{
                File root=new Rootfs(this).install(this::state,()->destroyed||stopRequested);
                if(destroyed||stopRequested)return;
                installUpdateCommand(root);
                String lib=getApplicationInfo().nativeLibraryDir;
                File tmp=new File(getFilesDir(),"proot-tmp");if(!tmp.isDirectory()&&!tmp.mkdirs())throw new IOException("PRoot tmp unavailable");
                String[] args={lib+"/libproot.so","--kill-on-exit","--link2symlink","-0","-r",root.getAbsolutePath(),"-b","/dev","-b","/proc","-b","/sys","-w","/root","/usr/bin/env","-i","HOME=/root","USER=root","LOGNAME=root","SHELL=/bin/bash","TERM=xterm-256color","LANG=C.UTF-8","GLIBC_TUNABLES=glibc.pthread.rseq=0","PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin","/bin/bash","-c",BOOTSTRAP};
                String[] env={"PATH=/system/bin","HOME="+getFilesDir(),"TMPDIR="+tmp,"PROOT_TMP_DIR="+tmp,"PROOT_LOADER="+lib+"/libproot_loader.so","PROOT_LOADER_32="+lib+"/libproot_loader32.so","TERM=xterm-256color","LANG=C.UTF-8"};
                current=new Session(spawn(args,env,cols,rows));session=current;
                if(destroyed||stopRequested)stopPty(current.pid);
                state("Ubuntu 24.04 LTS · ARM64 · PRoot");
                byte[] buf=new byte[16384];int n;
                try{
                    android.system.StructPollfd poll=new android.system.StructPollfd();
                    poll.fd=current.master.getFileDescriptor();
                    poll.events=(short)android.system.OsConstants.POLLIN;
                    while(!destroyed){
                        if(stopRequested&&SystemClock.elapsedRealtime()>=stopDeadline)break;
                        poll.revents=0;
                        try{if(android.system.Os.poll(new android.system.StructPollfd[]{poll},200)==0)continue;}
                        catch(android.system.ErrnoException e){if(e.errno==android.system.OsConstants.EINTR)continue;throw e;}
                        if((poll.revents&android.system.OsConstants.POLLIN)!=0){
                            n=current.in.read(buf);if(n<0)break;if(n>0)print(buf,n);
                        }else if(poll.revents!=0)break;
                    }
                }catch(Exception ignored){}
                if(stopRequested||destroyed){forceStopPty(current.pid);current.close();}
                int code;
                while((code=tryWaitPty(current.pid))==-2){
                    if(destroyed||(stopRequested&&SystemClock.elapsedRealtime()>=stopDeadline)){
                        forceStopPty(current.pid);current.close();
                    }
                    SystemClock.sleep(100);
                }
                print("\r\n[Session terminée : "+code+". Appuyez sur Redémarrer.]\r\n");
                state("Session terminée ("+code+")");
            }catch(Exception e){
                if(stopRequested||destroyed)return;
                state("Erreur : "+e.getMessage());
                StringWriter trace=new StringWriter();e.printStackTrace(new PrintWriter(trace));
                print("\r\n[Erreur]\r\n"+trace.toString().replace("\n","\r\n")+"\r\n");
                android.util.Log.e("Term","Ubuntu startup failed",e);
            }finally{
                session=null;if(current!=null)current.close();
                main.post(()->{running=false;if(destroyed)return;
                    if(restartRequested){startSession();return;}
                    finishService();
                });
            }
        });
    }
    @Override public void onTaskRemoved(Intent rootIntent){super.onTaskRemoved(rootIntent);}
    @Override public void onDestroy(){
        destroyed=true;listener=null;stopRequested=true;stopDeadline=0;
        main.removeCallbacks(checkUpdateRequest);updates.shutdownNow();
        Session s=session;if(s!=null)forceStopPty(s.pid);
        if(wake.isHeld())wake.release();
        worker.shutdown();writer.shutdown();
        super.onDestroy();
    }
}
