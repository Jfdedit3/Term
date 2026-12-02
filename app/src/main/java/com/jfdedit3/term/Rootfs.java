package com.jfdedit3.term;

import android.content.Context;
import android.system.Os;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.*;

final class Rootfs {
    interface Status { void show(String text); }
    private final Context ctx;
    Rootfs(Context ctx){this.ctx=ctx;}
    File root(){return new File(ctx.getFilesDir(),"ubuntu");}
    private static File checked(File root,String path)throws IOException {
        if(path.startsWith("/"))throw new IOException("Absolute archive path: "+path);
        File f=new File(root,path);
        String p=f.getCanonicalPath(),r=root.getCanonicalPath();
        if(!p.equals(r)&&!p.startsWith(r+File.separator))throw new IOException("Unsafe archive path: "+path);
        return f;
    }
    private static void mkdir(File f)throws IOException{
        if(!f.isDirectory()&&!f.mkdirs())throw new IOException("Cannot create "+f);
    }
    private static void delete(File f)throws Exception{
        if(java.nio.file.Files.isSymbolicLink(f.toPath())){java.nio.file.Files.delete(f.toPath());return;}
        if(f.isDirectory()){File[] children=f.listFiles();if(children!=null)for(File c:children)delete(c);}
        if(f.exists()&&!f.delete())throw new IOException("Cannot delete "+f);
    }
    File install(Status status)throws Exception {
        File dst=root(), marker=new File(ctx.getFilesDir(),"ubuntu-installed-v1");
        if(marker.isFile()&&new File(dst,"usr/bin/bash").isFile())return dst;
        File stage=new File(ctx.getFilesDir(),"ubuntu-staging");
        if(stage.exists())delete(stage);
        mkdir(stage);
        List<TarArchiveEntry> links=new ArrayList<>();
        int count=0;
        status.show("Installation Ubuntu 24.04 ARM64…");
        try(TarArchiveInputStream in=new TarArchiveInputStream(new GZIPInputStream(ctx.getAssets().open("generated/ubuntu-rootfs.bin", android.content.res.AssetManager.ACCESS_STREAMING)))){
            TarArchiveEntry e;
            byte[] buf=new byte[65536];
            while((e=in.getNextTarEntry())!=null){
                if(e.isSymbolicLink()||e.isLink()){links.add(e);continue;}
                File f=checked(stage,e.getName());
                if(e.isDirectory()){mkdir(f);continue;}
                if(!e.isFile())continue;
                mkdir(f.getParentFile());
                try(OutputStream out=new FileOutputStream(f)){int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);}
                Os.chmod(f.getPath(),(e.getMode()&0777)|0600);
                if(++count%500==0)status.show("Extraction Ubuntu : "+count+" fichiers");
            }
        }
        // Hard links first, then symlinks. No extraction through symlinked parents.
        for(TarArchiveEntry e:links)if(e.isLink()){
            File f=checked(stage,e.getName()),target=checked(stage,e.getLinkName());
            mkdir(f.getParentFile());Os.link(target.getPath(),f.getPath());
        }
        for(TarArchiveEntry e:links)if(e.isSymbolicLink()){
            File f=checked(stage,e.getName());mkdir(f.getParentFile());
            Os.symlink(e.getLinkName(),f.getPath());
        }
        File resolv=new File(stage,"etc/resolv.conf");
        java.nio.file.Files.deleteIfExists(resolv.toPath());
        try(Writer w=new FileWriter(resolv)){w.write("nameserver 1.1.1.1\nnameserver 8.8.8.8\n");}
        mkdir(new File(stage,"root"));mkdir(new File(stage,"tmp"));
        mkdir(new File(stage,"dev"));mkdir(new File(stage,"proc"));mkdir(new File(stage,"sys"));
        Os.chmod(new File(stage,"tmp").getPath(),0777);
        if(!new File(stage,"usr/bin/bash").isFile())throw new IOException("Ubuntu bash absent");
        if(dst.exists())delete(dst);
        if(!stage.renameTo(dst))throw new IOException("Cannot activate Ubuntu");
        try(OutputStream out=new FileOutputStream(marker)){out.write(1);}
        return dst;
    }
}
