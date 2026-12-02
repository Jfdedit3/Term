package com.jfdedit3.term;

import android.app.Application;

public final class TermApplication extends Application {
    @Override public void onCreate(){
        super.onCreate();
        DiagnosticLog.event(this,"Application started");
        Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread,error)->{
            try{
                java.io.StringWriter trace=new java.io.StringWriter();
                error.printStackTrace(new java.io.PrintWriter(trace));
                DiagnosticLog.append(this,"Uncaught exception in "+thread.getName()+"\n"+trace);
            }finally{
                if(previous!=null)previous.uncaughtException(thread,error);
                else {android.os.Process.killProcess(android.os.Process.myPid());System.exit(10);}
            }
        });
    }
}
