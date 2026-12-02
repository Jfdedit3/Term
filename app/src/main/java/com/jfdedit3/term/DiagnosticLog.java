package com.jfdedit3.term;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.StatFs;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

final class DiagnosticLog {
    static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private static final long LIMIT=512*1024;
    private static final int TAIL=256*1024;
    private DiagnosticLog(){}
    private static String now(){return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z",Locale.US).format(new Date());}
    static void event(Context ctx,String message){
        Context app=ctx.getApplicationContext();
        IO.execute(()->append(app,message));
    }
    static void error(Context ctx,String message,Throwable e){
        StringWriter trace=new StringWriter();
        e.printStackTrace(new PrintWriter(trace));
        event(ctx,message+"\n"+trace);
    }
    static synchronized void append(Context ctx,String message){
        try{
            File dir=new File(ctx.getFilesDir(),"diagnostics");
            if(!dir.isDirectory()&&!dir.mkdirs())return;
            File log=new File(dir,"events.log"),old=new File(dir,"events.previous.log");
            if(log.length()>=LIMIT){
                java.nio.file.Files.move(log.toPath(),old.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            String text=now()+" "+message+"\n";
            if(text.length()>32768)text=text.substring(0,32768)+" [truncated]\n";
            try(FileOutputStream out=new FileOutputStream(log,true)){out.write(text.getBytes(StandardCharsets.UTF_8));}
        }catch(Exception e){android.util.Log.w("Term","Diagnostic event write failed",e);}
    }
    private static void put(ZipOutputStream zip,String name,byte[] content)throws IOException{
        zip.putNextEntry(new ZipEntry(name));zip.write(content);zip.closeEntry();
    }
    private static void put(ZipOutputStream zip,String name,String value)throws IOException{put(zip,name,value.getBytes(StandardCharsets.UTF_8));}
    private static void tail(ZipOutputStream zip,File base,String relative,String name)throws IOException{
        File file=new File(base,relative).getCanonicalFile();
        if(!file.getPath().startsWith(base.getCanonicalPath()+File.separator)||!file.isFile())return;
        try(RandomAccessFile in=new RandomAccessFile(file,"r")){
            long len=in.length();int n=(int)Math.min(len,TAIL);
            byte[] data=new byte[n];in.seek(len-n);in.readFully(data);put(zip,name,data);
        }
    }
    private static String metadata(Context ctx)throws Exception{
        PackageInfo info=ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0);
        ActivityManager.MemoryInfo mem=new ActivityManager.MemoryInfo();
        ctx.getSystemService(ActivityManager.class).getMemoryInfo(mem);
        StatFs disk=new StatFs(ctx.getFilesDir().getAbsolutePath());
        File root=new File(ctx.getFilesDir(),"ubuntu");
        StringBuilder text=new StringBuilder();
        text.append("Time: ").append(now()).append('\n');
        text.append("Term: ").append(info.versionName).append(" (").append(info.versionCode).append(")\n");
        text.append("Android: ").append(Build.VERSION.RELEASE).append(" API ").append(Build.VERSION.SDK_INT).append('\n');
        text.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        text.append("ABIs: ").append(Arrays.toString(Build.SUPPORTED_ABIS)).append('\n');
        text.append("RAM available/total MiB: ").append(mem.availMem/1048576).append('/').append(mem.totalMem/1048576).append('\n');
        text.append("Low memory: ").append(mem.lowMemory).append('\n');
        text.append("Storage available MiB: ").append(disk.getAvailableBytes()/1048576).append('\n');
        text.append("Battery optimization ignored: ").append(ctx.getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(ctx.getPackageName())).append('\n');
        text.append("Ubuntu installed marker: ").append(new File(ctx.getFilesDir(),"ubuntu-installed-v1").isFile()).append('\n');
        text.append("Default packages marker: ").append(new File(root,"root/.term-default-packages-v1").isFile()).append('\n');
        for(String file:new String[]{"usr/bin/bash","usr/bin/apt-get","usr/bin/dpkg","usr/bin/curl","usr/bin/git","usr/bin/python3","usr/bin/node","usr/bin/npm"}){
            text.append(file).append(": ").append(new File(root,file).isFile()).append('\n');
        }
        for(String name:new String[]{"libproot.so","libproot_loader.so","libproot_loader32.so","libtermpty.so"}){
            File lib=new File(ctx.getApplicationInfo().nativeLibraryDir,name);
            text.append(name).append(": ").append(lib.isFile()?"present ("+lib.length()+" bytes)":"missing").append('\n');
        }
        return text.toString();
    }
    static File export(Context ctx,Map<String,byte[]> sessions,String summary,boolean includeOutput)throws Exception{
        File dir=new File(ctx.getCacheDir(),"diagnostics");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create diagnostics directory");
        File[] old=dir.listFiles((d,n)->n.startsWith("Term-Logs-")&&n.endsWith(".zip"));
        if(old!=null){
            Arrays.sort(old,Comparator.comparingLong(File::lastModified).reversed());
            for(int i=4;i<old.length;i++)old[i].delete();
        }
        String stamp=new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(new Date());
        File file=new File(dir,"Term-Logs-"+stamp+"-"+System.currentTimeMillis()%1000+".zip");
        File partial=new File(dir,file.getName()+".part");
        try{
            try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(partial)))){
                put(zip,"device.txt",metadata(ctx));
                put(zip,"sessions.txt",summary);
                File logs=new File(ctx.getFilesDir(),"diagnostics");
                synchronized(DiagnosticLog.class){
                    for(String name:new String[]{"events.log","events.previous.log"}){
                        try{tail(zip,logs,name,"android/"+name);}
                        catch(IOException e){put(zip,"android/"+name+".error.txt",e.toString());}
                    }
                }
                if(includeOutput){
                    for(Map.Entry<String,byte[]> entry:sessions.entrySet())put(zip,entry.getKey(),entry.getValue());
                    File root=new File(ctx.getFilesDir(),"ubuntu");
                    for(String name:new String[]{"var/log/dpkg.log","var/log/apt/history.log","var/log/apt/term.log"}){
                        try{tail(zip,root,name,"ubuntu/"+name.substring(8));}
                        catch(IOException e){put(zip,"ubuntu/"+name.replace('/','_')+".error.txt",e.toString());}
                    }
                }
                put(zip,"README.txt","Term diagnostics\nSession output included: "+includeOutput+"\nEvent logs are bounded and persist across app launches. Optional terminal output covers active and recently closed sessions in memory; APT logs contain recent tails only. No full home directory, credentials database or signing key is collected. Review before sharing: log messages and terminal output may contain private information.\n");
            }
            if(!partial.renameTo(file))throw new IOException("Cannot finish ZIP");
            return file;
        }finally{partial.delete();}
    }
}
