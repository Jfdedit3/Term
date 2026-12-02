package com.jfdedit3.term;

import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

final class GuestGroups {
    private GuestGroups(){}
    static void sync(File root,int[] gids)throws Exception{
        File group=new File(root,"etc/group").getCanonicalFile();
        String rootPath=root.getCanonicalPath()+File.separator;
        if(!group.getPath().startsWith(rootPath)||!group.isFile())throw new IOException("Invalid Ubuntu group database");
        String original=new String(Files.readAllBytes(group.toPath()),StandardCharsets.UTF_8);
        Set<Integer> ids=new HashSet<>();
        Set<String> names=new HashSet<>();
        for(String line:original.split("\n")){
            String[] fields=line.split(":",-1);
            if(fields.length<4)continue;
            names.add(fields[0]);
            try{ids.add(Integer.parseInt(fields[2]));}catch(NumberFormatException ignored){}
        }
        StringBuilder addition=new StringBuilder();
        for(int gid:gids){
            if(gid<=0||!ids.add(gid))continue;
            String name="term_android_"+gid;
            while(!names.add(name))name+="_";
            addition.append(name).append(":x:").append(gid).append(":\n");
        }
        if(addition.length()==0)return;
        // Only add missing numeric identities. Do not change existing groups or memberships.
        String result=original+(original.isEmpty()||original.endsWith("\n")?"":"\n")+addition;
        File tmp=File.createTempFile(".term-group-", ".tmp",group.getParentFile());
        try{
            int mode=Os.stat(group.getPath()).st_mode&0777;
            Files.write(tmp.toPath(),result.getBytes(StandardCharsets.UTF_8));
            Os.chmod(tmp.getPath(),mode);
            Files.move(tmp.toPath(),group.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{tmp.delete();}
    }
}
