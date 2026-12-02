package com.jfdedit3.term;

import android.content.Context;
import android.content.pm.*;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;
import javax.net.ssl.HttpsURLConnection;

final class ReleaseUpdater {
    private static final String BASE="https://github.com/Jfdedit3/Term/releases/latest/download/";
    private static HttpsURLConnection connect(String address)throws Exception{
        URL url=new URL(address);
        for(int i=0;i<8;i++){
            if(!"https".equals(url.getProtocol()))throw new IOException("HTTPS required");
            HttpsURLConnection c=(HttpsURLConnection)url.openConnection();
            c.setInstanceFollowRedirects(false);c.setConnectTimeout(20000);c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent","Term-Android-Updater");
            int code=c.getResponseCode();
            if(code>=300&&code<400){String loc=c.getHeaderField("Location");c.disconnect();if(loc==null)throw new IOException("Invalid redirect");url=new URL(url,loc);continue;}
            if(code!=200){c.disconnect();throw new IOException("GitHub HTTP "+code);}
            return c;
        }
        throw new IOException("Too many redirects");
    }
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(String.format(Locale.US,"%02x",v&255));return s.toString();}
    @SuppressWarnings("deprecation")
    static File download(Context ctx,Consumer<String> log)throws Exception{
        HttpsURLConnection meta=connect(BASE+"update.json");
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        try(InputStream in=meta.getInputStream()){byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(data.size()+n>65536)throw new IOException("Metadata too large");data.write(b,0,n);}}finally{meta.disconnect();}
        JSONObject info=new JSONObject(data.toString("UTF-8"));
        int version=info.getInt("versionCode");
        String label=info.getString("versionName"), hash=info.getString("sha256");
        String asset=info.getString("asset"),tag=info.getString("tag");
        if(!"Term-arm64.apk".equals(asset)||!tag.matches("v[0-9]+\\.[0-9]+\\.[0-9]+")||!hash.matches("[a-fA-F0-9]{64}"))throw new IOException("Invalid release metadata");
        PackageManager pm=ctx.getPackageManager();
        PackageInfo installed=pm.getPackageInfo(ctx.getPackageName(),PackageManager.GET_SIGNATURES);
        if(version<=installed.versionCode){log.accept("\r\n[upd] Term est déjà à jour ("+installed.versionName+").\r\n");return null;}
        File dir=new File(ctx.getCacheDir(),"updates");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create update cache");
        File part=new File(dir,"Term-arm64.part.apk"),apk=new File(dir,"Term-arm64.apk");
        HttpsURLConnection c=connect("https://github.com/Jfdedit3/Term/releases/download/"+tag+"/"+asset);
        long total=c.getContentLengthLong(),received=0,last=0;
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try{
            try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(part)){
                byte[] b=new byte[65536];int n;
                while((n=in.read(b))!=-1){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Download stopped");
                    received+=n;if(received>1024L*1024*1024)throw new IOException("APK too large");
                    sha.update(b,0,n);out.write(b,0,n);
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(now-last>1500){log.accept("\r\n[upd] "+label+" : "+(total>0?(received*100/total)+" %":(received/1048576)+" MiB")+"\r\n");last=now;}
                }
            }
            if(!hash.equalsIgnoreCase(hex(sha.digest())))throw new IOException("SHA256 mismatch");
            PackageInfo incoming=pm.getPackageArchiveInfo(part.getAbsolutePath(),PackageManager.GET_SIGNATURES);
            if(incoming==null||!ctx.getPackageName().equals(incoming.packageName)||incoming.versionCode!=version||installed.signatures==null||incoming.signatures==null||installed.signatures.length==0||!new HashSet<>(Arrays.asList(installed.signatures)).equals(new HashSet<>(Arrays.asList(incoming.signatures))))throw new IOException("APK package/version/signing certificate mismatch");
            java.nio.file.Files.move(part.toPath(),apk.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return apk;
        }finally{c.disconnect();part.delete();}
    }
}
