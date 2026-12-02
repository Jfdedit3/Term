#define _GNU_SOURCE
#include <jni.h>
#include <stdlib.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <signal.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <string.h>

static void fail(JNIEnv *e, const char *msg) {
    (*e)->ThrowNew(e, (*e)->FindClass(e, "java/io/IOException"), msg);
}
static char **strings(JNIEnv *e, jobjectArray a) {
    int n = (*e)->GetArrayLength(e,a);
    char **v = calloc(n+1,sizeof(char*));
    if (!v) return NULL;
    for(int i=0;i<n;i++) {
        jstring s = (*e)->GetObjectArrayElement(e,a,i);
        const char *p = (*e)->GetStringUTFChars(e,s,NULL);
        v[i]=p?strdup(p):NULL;
        if(p) (*e)->ReleaseStringUTFChars(e,s,p);
        (*e)->DeleteLocalRef(e,s);
        if(!v[i]) { for(int j=0;j<i;j++) free(v[j]); free(v); return NULL; }
    }
    return v;
}
static void release(char **v) { if(v){ for(int i=0;v[i];i++)free(v[i]);free(v); } }
JNIEXPORT jlong JNICALL Java_com_jfdedit3_term_TerminalService_spawn(JNIEnv *e,jclass c,jobjectArray args,jobjectArray env,jint cols,jint rows) {
    char **a=strings(e,args), **v=strings(e,env);
    int m=-1,s=-1; char name[256];
    if(!a||!v||!a[0]) goto error;
    m=posix_openpt(O_RDWR|O_NOCTTY|O_CLOEXEC);
    if(m<0||grantpt(m)||unlockpt(m)||ptsname_r(m,name,sizeof(name)))goto error;
    s=open(name,O_RDWR|O_NOCTTY|O_CLOEXEC);
    if(s<0)goto error;
    struct winsize ws={.ws_row=(unsigned short)rows,.ws_col=(unsigned short)cols};
    ioctl(s,TIOCSWINSZ,&ws);
    pid_t pid=fork();
    if(pid<0)goto error;
    if(pid==0){
        close(m);
        if(setsid()<0||ioctl(s,TIOCSCTTY,0)<0)_exit(126);
        for(int i=0;i<3;i++)if(dup2(s,i)<0)_exit(126);
        if(s>2)close(s);
        execve(a[0],a,v);
        const char msg[]="Cannot execute PRoot\n";
        write(2,msg,sizeof(msg)-1);_exit(127);
    }
    close(s);release(a);release(v);
    return ((jlong)(unsigned int)pid<<32)|(unsigned int)m;
error:
    if(m>=0)close(m);if(s>=0)close(s);release(a);release(v);
    fail(e,"Unable to create Linux PTY");return -1;
}
JNIEXPORT void JNICALL Java_com_jfdedit3_term_TerminalService_resizePty(JNIEnv *e,jclass c,jint fd,jint cols,jint rows){
    struct winsize ws={.ws_row=(unsigned short)rows,.ws_col=(unsigned short)cols};
    ioctl(fd,TIOCSWINSZ,&ws);
}
JNIEXPORT void JNICALL Java_com_jfdedit3_term_TerminalService_stopPty(JNIEnv *e,jclass c,jint pid){
    if(pid>0){kill(-pid,SIGHUP);kill(pid,SIGHUP);}
}
JNIEXPORT jint JNICALL Java_com_jfdedit3_term_TerminalService_tryWaitPty(JNIEnv *e,jclass c,jint pid){
    int st=0; pid_t r;
    do {r=waitpid(pid,&st,WNOHANG);}while(r<0&&errno==EINTR);
    if(r==0)return -2;
    if(r<0)return -1;
    return WIFEXITED(st)?WEXITSTATUS(st):(WIFSIGNALED(st)?128+WTERMSIG(st):-1);
}

JNIEXPORT void JNICALL Java_com_jfdedit3_term_TerminalService_forceStopPty(JNIEnv *e,jclass c,jint pid){
    if(pid>0){kill(-pid,SIGKILL);kill(pid,SIGKILL);}
}

JNIEXPORT jintArray JNICALL Java_com_jfdedit3_term_TerminalService_inheritedGroupIds(JNIEnv *e,jclass c){
    int n=getgroups(0,NULL);
    if(n<0||n>65536){fail(e,"Unable to read Android supplementary groups");return NULL;}
    gid_t *groups=calloc((size_t)n+1,sizeof(gid_t));
    jint *ids=calloc((size_t)n+1,sizeof(jint));
    if(!groups||!ids){free(groups);free(ids);fail(e,"Unable to allocate group IDs");return NULL;}
    int got=n?getgroups(n,groups):0;
    if(got<0){free(groups);free(ids);fail(e,"Unable to read Android supplementary groups");return NULL;}
    ids[0]=(jint)getgid();
    for(int i=0;i<got;i++)ids[i+1]=(jint)groups[i];
    jintArray result=(*e)->NewIntArray(e,got+1);
    if(result)(*e)->SetIntArrayRegion(e,result,0,got+1,ids);
    free(groups);free(ids);
    return result;
}
