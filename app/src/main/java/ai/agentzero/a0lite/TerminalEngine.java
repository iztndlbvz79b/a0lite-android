package ai.agentzero.a0lite;

import android.content.Context;
import android.os.Build;
import org.json.JSONObject;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Milestone 1 terminal engine: owns rootfs setup and non-interactive proot commands. */
public final class TerminalEngine {
    public enum State { NOT_INSTALLED, EXTRACTING, INSTALLING_PACKAGES, READY, ERROR }
    public interface Listener { void onState(State state, String message); void onOutput(String text, boolean stderr); void onExit(int code, boolean truncated); }
    private static final String[] REQUIRED_PACKAGES = {"bash", "git", "curl", "ca-certificates", "openssl", "nodejs", "npm", "yarn", "openssh-client"};
    private static final String PACKAGE_VERSION = "terminal_packages_version";
    private static volatile TerminalEngine active;
    private final Context context; private final ExecutorService worker=Executors.newSingleThreadExecutor(); private volatile Process process; private volatile Process syncProcess; private volatile State state=State.NOT_INSTALLED;
    private final Object stateLock = new Object(); private volatile String stateReason = "rootfs missing";
    private final Object agentLock = new Object();
    private final StringBuilder agentOutput = new StringBuilder();
    private int agentReadOffset; private volatile boolean agentRunning; private volatile int agentExit = -1;
    private volatile boolean agentTimedOut; private volatile String agentCwd = "/root/workspace";
    private final Object terminalLock = new Object();
    private final StringBuilder terminalOutput = new StringBuilder();
    private int terminalReadOffset; private volatile boolean terminalRunning; private volatile int terminalExit = -1;
    private volatile boolean terminalTimedOut; private volatile String terminalCwd = "/root/workspace";
    private volatile Process terminalProcess;
    public TerminalEngine(Context context){this.context=context.getApplicationContext(); active=this; worker.submit(this::refreshState);}
    public static TerminalEngine active(){return active;}
    public State state(){return state;}
    public File root(){return new File(context.getFilesDir(),"terminal/rootfs");}
    public String abi(){for(String a:Build.SUPPORTED_ABIS){if(a.equals("arm64-v8a"))return "aarch64";if(a.equals("x86_64"))return "x86_64";}return null;}
    public boolean supportsAbi(){return abi()!=null;}
    public boolean rootReady(){return new File(root(),".complete").isFile();}
    public boolean isReady(){return state==State.READY && new File(root(),".complete").isFile();}
    public String readinessReason(){return stateReason;}
    public State refreshState(){synchronized(stateLock){if(!supportsAbi()){state=State.ERROR;stateReason="unsupported device (needs 64-bit ARM or x86_64)";return state;}File r=root();if(!new File(r,".complete").isFile()){state=State.NOT_INSTALLED;stateReason="rootfs missing";return state;}File busybox=new File(r,"bin/busybox");if(!busybox.isFile()||!busybox.canExecute()){state=State.ERROR;stateReason="rootfs missing busybox";return state;}File sh=new File(r,"bin/sh");if(!sh.isFile()){state=State.ERROR;stateReason="rootfs missing /bin/sh";return state;}List<String> missing=missingPackages();if(!missing.isEmpty()){state=State.ERROR;stateReason="packages missing: "+String.join(", ",missing);return state;}state=State.READY;stateReason="ready";return state;}}
    public boolean packageCheckRequired(){return !packageVersion().equals(context.getSharedPreferences("terminal",Context.MODE_PRIVATE).getString(PACKAGE_VERSION,""));}
    public boolean backendSelected(){return context.getSharedPreferences("terminal",Context.MODE_PRIVATE).getBoolean("agent_backend_terminal",false);}
    public void setBackendSelected(boolean selected){context.getSharedPreferences("terminal",Context.MODE_PRIVATE).edit().putBoolean("agent_backend_terminal",selected).apply();}
    public File workspace(){File f=new File(context.getFilesDir(),"workspace");f.mkdirs();return f;}
    public String workspacePath(){return "/root/workspace";}
    public Future<?> setup(Listener listener){TerminalService.keepAlive(context);return worker.submit(()->{try{File r=root();if(!new File(r,".complete").isFile()){state=State.EXTRACTING;listener.onState(state,"Extracting Alpine rootfs…");File tmp=new File(context.getFilesDir(),"terminal/rootfs.tmp");delete(tmp);if(!tmp.mkdirs())throw new IOException("cannot create rootfs temp");String a=abi();if(a==null)throw new IOException("This device isn't supported (needs 64-bit ARM or x86_64)");String path="rootfs/"+a+".tar.gz";String[] names=context.getAssets().list("rootfs");if(!contains(names,a+".tar.gz"))path="rootfs/"+a+".tar";TarGz.extract(context.getAssets().open(path),tmp);new File(tmp,"etc").mkdirs();try(FileOutputStream o=new FileOutputStream(new File(tmp,"etc/resolv.conf"))){o.write("nameserver 1.1.1.1\nnameserver 8.8.8.8\n".getBytes("UTF-8"));}new File(tmp,"root").mkdirs();new File(tmp,"root/workspace").mkdirs();File t=new File(tmp,"tmp");t.mkdirs();try{android.system.Os.chmod(t.getAbsolutePath(),01777);}catch(Throwable ignored){}new File(tmp,".complete").createNewFile();if(r.exists())throw new IOException("Rootfs exists without completion marker; use Reset Terminal");if(!tmp.renameTo(r))throw new IOException("rootfs rename failed");}
        new File(r,"root/workspace").mkdirs();repairShell(r);restoreCache(r);state=State.INSTALLING_PACKAGES;if(verifyRequiredPackages(listener)){state=State.READY;listener.onState(state,"Terminal ready");}else state=State.ERROR;}catch(Throwable e){state=State.ERROR;listener.onState(state,"Terminal setup failed: "+e.getMessage());}finally{TerminalService.stopWhenIdle(context);}});}
    private void repairShell(File r)throws IOException{File sh=new File(r,"bin/sh");if(sh.isFile())return;delete(sh);File bin=sh.getParentFile();if(bin!=null&&!bin.isDirectory()&&!bin.mkdirs())throw new IOException("cannot create rootfs bin directory");try{android.system.Os.symlink("busybox",sh.getAbsolutePath());}catch(Throwable e){throw new IOException("cannot repair /bin/sh: "+e.getMessage(),e);}}
    public Future<?> run(List<String> command,String cwd,Map<String,String> additions,long timeoutMs,Listener listener){TerminalService.keepAlive(context);return worker.submit(()->{try{runSync(command,cwd,additions,timeoutMs,listener);}finally{TerminalService.stopWhenIdle(context);}});}
    private boolean verifyRequiredPackages(Listener listener){listener.onState(State.INSTALLING_PACKAGES,"Checking required packages…");List<String> missing=missingPackages();if(!missing.isEmpty()){listener.onState(State.INSTALLING_PACKAGES,"Installing missing packages: "+String.join(", ",missing));runStatus(Arrays.asList("/bin/sh","-c","apk add --no-cache "+String.join(" ",missing)),"/root",300000);missing=missingPackages();}if(!missing.isEmpty()){listener.onState(State.ERROR,"Required packages still missing: "+String.join(", ",missing));return false;}context.getSharedPreferences("terminal",Context.MODE_PRIVATE).edit().putString(PACKAGE_VERSION,packageVersion()).apply();listener.onState(State.INSTALLING_PACKAGES,"All required packages installed");return true;}
    private List<String> missingPackages(){List<String> missing=new ArrayList<>();for(String packageName:REQUIRED_PACKAGES)if(runStatus(Arrays.asList("/bin/sh","-c","apk info -e "+packageName),"/root",30000)!=0)missing.add(packageName);return missing;}
    private int runStatus(List<String> command,String cwd,long timeoutMs){final int[] code={-1};runSync(command,cwd,Collections.emptyMap(),timeoutMs,new Listener(){public void onState(State s,String m){}public void onOutput(String t,boolean e){}public void onExit(int c,boolean tr){code[0]=c;}});return code[0];}
    private String packageVersion(){return BuildConfig.VERSION_CODE+":"+BuildConfig.VERSION_NAME;}
    private void runSync(List<String> command,String cwd,Map<String,String> additions,long timeoutMs,Listener listener){
        Process started=null;
        try{
            ProcessBuilder b=new ProcessBuilder(prootCommand(command,cwd));
            Map<String,String> e=cleanEnvironment();
            for(Map.Entry<String,String>x:additions.entrySet())if(!x.getKey().toLowerCase(Locale.US).contains("key")&&!x.getKey().toLowerCase(Locale.US).contains("token"))e.put(x.getKey(),x.getValue());
            b.environment().clear();
            b.environment().putAll(e);
            final Process p=b.start();
            started=p;
            syncProcess=p;
            try{
                // Drain both pipes while the process runs. Reading stdout to EOF first can
                // deadlock on a full stderr pipe, and would also postpone the timeout forever.
                Thread out=new Thread(()->streamQuietly(p,p.getInputStream(),false,listener),"terminal-sync-out");
                Thread err=new Thread(()->streamQuietly(p,p.getErrorStream(),true,listener),"terminal-sync-err");
                out.setDaemon(true);err.setDaemon(true);out.start();err.start();
                boolean ended=p.waitFor(timeoutMs,TimeUnit.MILLISECONDS);
                if(!ended){
                    ProcessTree.destroy(p);
                    closeQuietly(p.getInputStream());closeQuietly(p.getErrorStream());closeQuietly(p.getOutputStream());
                    p.waitFor(2,TimeUnit.SECONDS);
                }
                out.join(2000);err.join(2000);
                if(out.isAlive()||err.isAlive()){
                    closeQuietly(p.getInputStream());closeQuietly(p.getErrorStream());
                    out.join(500);err.join(500);
                }
                if(!ended)listener.onExit(-1,false);else listener.onExit(p.exitValue(),false);
            }finally{
                if(syncProcess==p)syncProcess=null;
            }
        }catch(Throwable x){
            if(started!=null){
                ProcessTree.destroy(started);
                closeQuietly(started.getInputStream());closeQuietly(started.getErrorStream());closeQuietly(started.getOutputStream());
            }
            listener.onState(State.ERROR,"Terminal command failed: "+x.getMessage());
        }
    }

    private void streamQuietly(Process p,InputStream in,boolean err,Listener listener){
        try{stream(in,err,listener);}catch(Throwable x){if(p.isAlive())listener.onState(State.ERROR,"Terminal output failed: "+x.getMessage());}
    }

    private static void closeQuietly(Closeable closeable){
        if(closeable!=null)try{closeable.close();}catch(Throwable ignored){}
    }

    private static void destroyAndClose(Process p){
        ProcessTree.destroy(p);
        if(p!=null){
            closeQuietly(p.getInputStream());closeQuietly(p.getErrorStream());closeQuietly(p.getOutputStream());
        }
    }
    private List<String> prootCommand(List<String> command,String cwd){String target=cwd==null||cwd.length()==0?"/root":cwd;List<String> c=new ArrayList<>(Arrays.asList(new File(context.getApplicationInfo().nativeLibraryDir,"libproot.so").getAbsolutePath(),"-0","-r",root().getAbsolutePath(),"--link2symlink","-b","/dev","-b","/proc","-b","/sys","-b",workspace().getAbsolutePath()+":/root/workspace","-w",target));c.addAll(command);return c;}
    private Map<String,String> cleanEnvironment(){String loader=new File(context.getApplicationInfo().nativeLibraryDir,"libproot-loader.so").getAbsolutePath();Map<String,String> e=new ProcessBuilder().environment();e.clear();e.put("PATH","/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");e.put("HOME","/root");e.put("TERM","xterm-256color");e.put("LANG","C.UTF-8");e.put("TMPDIR","/tmp");e.put("PROOT_LOADER",loader);File l32=new File(context.getApplicationInfo().nativeLibraryDir,"libproot-loader32.so");if(l32.isFile())e.put("PROOT_LOADER32",l32.getAbsolutePath());e.put("LD_LIBRARY_PATH",context.getApplicationInfo().nativeLibraryDir);File tmp=new File(context.getCacheDir(),"proot-tmp");tmp.mkdirs();e.put("PROOT_TMP_DIR",tmp.getAbsolutePath());e.put("YARN_CACHE_FOLDER","/root/.cache/yarn");e.put("npm_config_cache","/root/.cache/npm");return e;}
    public boolean beginAgent(String command,String cwd,long timeoutMs){synchronized(agentLock){if(agentRunning)return false;if(refreshState()!=State.READY)return false;TerminalService.keepAlive(context);agentOutput.setLength(0);agentReadOffset=0;agentExit=-1;agentTimedOut=false;agentCwd=cwd==null||cwd.length()==0?"/root/workspace":cwd;String script="set +e\n"+command+"\nrc=$?\nprintf '__A0_CWD__%s\\n' \"$PWD\"\nexit $rc\n";try{ProcessBuilder b=new ProcessBuilder(prootCommand(Arrays.asList("/bin/sh","-c",script),agentCwd));b.environment().clear();b.environment().putAll(cleanEnvironment());Process p=b.start();process=p;agentRunning=true;new Thread(()->readAgent(p.getInputStream(),false),"terminal-agent-out").start();new Thread(()->readAgent(p.getErrorStream(),true),"terminal-agent-err").start();new Thread(()->finishAgent(p,timeoutMs),"terminal-agent-wait").start();return true;}catch(Throwable e){appendAgent("[Terminal failed: "+e.getMessage()+"]\n",true);agentExit=127;agentRunning=false;state=State.ERROR;stateReason="bridge error: "+e.getClass().getSimpleName()+": "+e.getMessage();return false;}}}
    private void readAgent(InputStream in,boolean err){try{byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){String text=new String(b,0,n,"UTF-8");synchronized(agentLock){if(agentOutput.length()<1024*1024){int room=1024*1024-agentOutput.length();agentOutput.append(err?"[stderr] ":"").append(text,0,Math.min(text.length(),room));if(text.length()>room)agentOutput.append("\n[output truncated]\n");}}}}catch(Throwable ignored){}}
    private void finishAgent(Process p,long timeoutMs){try{if(!p.waitFor(timeoutMs,TimeUnit.MILLISECONDS)){agentTimedOut=true;destroyAndClose(p);p.waitFor(2,TimeUnit.SECONDS);agentExit=-1;}else agentExit=p.exitValue();try{Thread.sleep(50);}catch(InterruptedException ignored){} }catch(Throwable ignored){agentExit=-1;}synchronized(agentLock){agentCwd=extractCwd(agentOutput.toString(),agentCwd);agentRunning=false;TerminalService.stopWhenIdle(context);}}
    private String extractCwd(String output,String old){int at=output.lastIndexOf("__A0_CWD__");if(at<0)return old;String found=output.substring(at+10).trim().split("\\n",2)[0];return found.length()==0?old:found;}
    private void appendAgent(String text,boolean err){synchronized(agentLock){agentOutput.append(err?"[stderr] ":"").append(text);}}
    public boolean agentRunning(){return agentRunning;}
    public String pollAgent(){synchronized(agentLock){try{String all=agentOutput.toString();String delta=all.substring(Math.min(agentReadOffset,all.length()));agentReadOffset=all.length();int marker=delta.lastIndexOf("__A0_CWD__");if(marker>=0)delta=delta.substring(0,marker);JSONObject out=new JSONObject();out.put("running",agentRunning);out.put("output",delta);out.put("exit",agentRunning?JSONObject.NULL:agentExit);out.put("timed_out",agentTimedOut);out.put("cwd",agentCwd);return out.toString();}catch(Exception e){return "{\"running\":false,\"output\":\"\",\"exit\":127}";}}}
    public boolean inputAgent(String text){synchronized(agentLock){try{if(process==null||!agentRunning)return false;process.getOutputStream().write((text==null?"":text).getBytes("UTF-8"));process.getOutputStream().flush();return true;}catch(Exception e){return false;}}}
    public boolean cancelAgent(){synchronized(agentLock){if(process==null||!agentRunning)return false;destroyAndClose(process);agentTimedOut=false;return true;}}
    public void closeAgent(){cancelAgent();}
    public boolean beginTerminal(String command,String cwd,long timeoutMs){synchronized(terminalLock){if(terminalRunning)return false;if(refreshState()!=State.READY)return false;TerminalService.keepAlive(context);terminalOutput.setLength(0);terminalReadOffset=0;terminalExit=-1;terminalTimedOut=false;terminalCwd=cwd==null||cwd.length()==0?workspacePath():cwd;String script="set +e\n"+command+"\nrc=$?\nprintf '__A0_CWD__%s\\n' \"$PWD\"\nexit $rc\n";try{ProcessBuilder b=new ProcessBuilder(prootCommand(Arrays.asList("/bin/sh","-c",script),terminalCwd));b.environment().clear();b.environment().putAll(cleanEnvironment());Process p=b.start();terminalProcess=p;terminalRunning=true;new Thread(()->readTerminal(p.getInputStream(),false),"terminal-page-out").start();new Thread(()->readTerminal(p.getErrorStream(),true),"terminal-page-err").start();new Thread(()->finishTerminal(p,timeoutMs),"terminal-page-wait").start();return true;}catch(Throwable e){appendTerminal("[Terminal failed: "+e.getMessage()+"]\n",true);terminalExit=127;terminalRunning=false;state=State.ERROR;stateReason="bridge error: "+e.getClass().getSimpleName()+": "+e.getMessage();return false;}}}
    private void readTerminal(InputStream in,boolean err){try{byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){String text=new String(b,0,n,"UTF-8");synchronized(terminalLock){if(terminalOutput.length()<1024*1024){int room=1024*1024-terminalOutput.length();terminalOutput.append(err?"[stderr] ":"").append(text,0,Math.min(text.length(),room));if(text.length()>room)terminalOutput.append("\n[output truncated]\n");}}}}catch(Throwable ignored){}}
    private void finishTerminal(Process p,long timeoutMs){try{if(!p.waitFor(timeoutMs,TimeUnit.MILLISECONDS)){terminalTimedOut=true;destroyAndClose(p);p.waitFor(2,TimeUnit.SECONDS);terminalExit=-1;}else terminalExit=p.exitValue();try{Thread.sleep(50);}catch(InterruptedException ignored){}}catch(Throwable ignored){terminalExit=-1;}synchronized(terminalLock){terminalCwd=extractCwd(terminalOutput.toString(),terminalCwd);terminalRunning=false;terminalProcess=null;TerminalService.stopWhenIdle(context);}}
    private void appendTerminal(String text,boolean err){synchronized(terminalLock){terminalOutput.append(err?"[stderr] ":"").append(text);}}
    public boolean terminalRunning(){return terminalRunning;}
    public String pollTerminal(){synchronized(terminalLock){try{String all=terminalOutput.toString();String delta=all.substring(Math.min(terminalReadOffset,all.length()));terminalReadOffset=all.length();int marker=delta.lastIndexOf("__A0_CWD__");if(marker>=0)delta=delta.substring(0,marker);JSONObject out=new JSONObject();out.put("running",terminalRunning);out.put("output",delta);out.put("exit",terminalRunning?JSONObject.NULL:terminalExit);out.put("timed_out",terminalTimedOut);out.put("cwd",terminalCwd);return out.toString();}catch(Exception e){return "{\"running\":false,\"output\":\"\",\"exit\":127}";}}}
    public boolean inputTerminal(String text){synchronized(terminalLock){try{if(terminalProcess==null||!terminalRunning)return false;terminalProcess.getOutputStream().write((text==null?"":text).getBytes("UTF-8"));terminalProcess.getOutputStream().flush();return true;}catch(Exception e){return false;}}}
    public boolean cancelTerminal(){synchronized(terminalLock){if(terminalProcess==null||!terminalRunning)return false;destroyAndClose(terminalProcess);terminalTimedOut=false;return true;}}
    public void closeTerminal(){cancelTerminal();}
    public void cancel(){destroyAndClose(process);destroyAndClose(syncProcess);}
    public Future<?> reset(boolean keepCaches){
        return worker.submit(()->{
            // A reset must not unlink the rootfs underneath a live proot command.
            cancelAgent();cancelTerminal();
            destroyAndClose(process);destroyAndClose(terminalProcess);destroyAndClose(syncProcess);
            for(Process p:new Process[]{process,terminalProcess,syncProcess})if(p!=null)try{p.waitFor(2,TimeUnit.SECONDS);}catch(Throwable ignored){}
            File r=root();File backup=new File(context.getFilesDir(),"terminal/cache-backup");
            try{
                delete(backup);
                if(keepCaches)copyTree(new File(r,"root/.cache"),backup);
                delete(r);
                context.getSharedPreferences("terminal",Context.MODE_PRIVATE).edit().remove(PACKAGE_VERSION).apply();
                state=State.NOT_INSTALLED;
            }catch(Throwable ignored){state=State.ERROR;}
        });
    }
    private void restoreCache(File r){File backup=new File(context.getFilesDir(),"terminal/cache-backup");if(!backup.isDirectory())return;try{copyTree(backup,new File(r,"root/.cache"));delete(backup);}catch(Throwable ignored){}}
    private static void copyTree(File from,File to)throws IOException{if(from==null||!from.exists())return;if(from.isDirectory()){if(!to.exists()&&!to.mkdirs())throw new IOException("cannot create cache directory");File[] children=from.listFiles();if(children!=null)for(File child:children)copyTree(child,new File(to,child.getName()));return;}File parent=to.getParentFile();if(parent!=null)parent.mkdirs();try(InputStream in=new FileInputStream(from);OutputStream out=new FileOutputStream(to)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}}
    private void stream(InputStream in,boolean err,Listener l)throws IOException{
        byte[]b=new byte[8192];int n,total=0;boolean truncated=false;
        while((n=in.read(b))!=-1){
            if(truncated)continue; // keep draining: an abandoned pipe can block the guest forever
            int take=Math.min(n,1024*1024-total);
            if(take>0){l.onOutput(new String(b,0,take,"UTF-8"),err);total+=take;}
            if(total>=1024*1024){l.onOutput("\n[output truncated]\n",err);truncated=true;}
        }
    }
    private static boolean contains(String[]a,String x){if(a!=null)for(String s:a)if(s.equals(x))return true;return false;}private static void delete(File f){if(f==null)return;java.nio.file.Path p=f.toPath();try{if(java.nio.file.Files.isSymbolicLink(p)){java.nio.file.Files.deleteIfExists(p);return;}if(f.isDirectory()){File[]c=f.listFiles();if(c!=null)for(File x:c)delete(x);}java.nio.file.Files.deleteIfExists(p);}catch(IOException ignored){}}
}
