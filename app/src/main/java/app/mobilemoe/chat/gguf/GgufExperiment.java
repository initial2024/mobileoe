package app.mobilemoe.chat.gguf;
import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;
/** Experimental one-turn runner. No logging of prompts, replies or paths. */
public final class GgufExperiment {
 public interface Listener {void state(String status);void progress(long bytes);void delta(String text);void done(boolean ok,String status);}
 private final Context context;
 private final Handler main=new Handler(Looper.getMainLooper());
 private final AtomicBoolean busy=new AtomicBoolean(false),cancel=new AtomicBoolean(false);
 private volatile Process process;private volatile InputStream importing;
 private static final long GIB=1024L*1024*1024, RESERVE=GIB+GIB/2, HARD=6*GIB;
 private static final String RUNNER_SHA="632a549d9d644616214aeb47d15b07608ebcbb4d55bc4768e69ea105ef4289ff";
 public GgufExperiment(Context c){context=c.getApplicationContext();}
 private File dir(){return new File(context.getFilesDir(),"gguf-v2");}
 private File model(){return new File(dir(),GgufCore.MODEL_NAME);}
 public boolean ready(){
  File f=model();long verified=context.getSharedPreferences("gguf-v2",0).getLong("verified_mtime",-1);
  return f.isFile()&&f.length()==GgufCore.MODEL_BYTES&&f.lastModified()==verified;
 }
 public boolean hasLocalFile(){return model().isFile();}
 public boolean busy(){return busy.get();}
 private void state(Listener l,String s){main.post(new Runnable(){public void run(){l.state(s);}});}
 private void finish(Listener l,boolean ok,String s){busy.set(false);main.post(new Runnable(){public void run(){l.done(ok,s);}});}
 public void cancel(){
  cancel.set(true);Process p=process;if(p!=null)p.destroyForcibly();
  InputStream in=importing;if(in!=null)new Thread(new Runnable(){public void run(){try{in.close();}catch(IOException ignored){}}},"gguf-import-cancel").start();
 }
 private boolean begin(){if(!busy.compareAndSet(false,true))return false;cancel.set(false);return true;}
 public boolean importModel(Uri uri,Listener l){
  if(uri==null||!"content".equals(uri.getScheme())||!begin())return false;
  new Thread(new Runnable(){public void run(){
   EngineLease lease=EngineLease.tryAcquire();File stage=null;
   if(lease==null){finish(l,false,"其他推理任务正在运行");return;}
   boolean ok=false;String result="导入失败；原文件未修改";
   try{
    File d=dir();if(!d.isDirectory()&&!d.mkdirs())throw new IOException("directory");
    if(ready()){ok=true;result="已验证，无需重复导入";return;}
    if(model().exists()){result="已有文件；请点重新校验，不覆盖原文件";return;}
    if(d.getUsableSpace()<GgufCore.MODEL_BYTES+GgufCore.DISK_RESERVE){result="空间不足：导入后须保留5GiB";return;}
    stage=File.createTempFile("import-",".part",d);
    state(l,"正在本地复制并校验 SHA-256");
    try(InputStream in=context.getContentResolver().openInputStream(uri)){
     if(in==null)throw new IOException("provider");
     importing=in;
     final long[] last={0};
     GgufCore.copyModel(in,stage,new java.util.function.BooleanSupplier(){public boolean getAsBoolean(){return cancel.get();}},new java.util.function.LongConsumer(){public void accept(long n){if(n-last[0]>=64L*1024*1024||n==GgufCore.MODEL_BYTES){if(dir().getUsableSpace()<GgufCore.DISK_RESERVE)throw new IllegalStateException("disk reserve");last[0]=n;main.post(new Runnable(){public void run(){l.progress(n);}});}}});
    }finally{importing=null;}
    if(cancel.get())throw new InterruptedIOException();
    if(!stage.setWritable(false,true))throw new IOException("readonly file");
    if(!stage.renameTo(model()))throw new IOException("rename");
    stage=null;
    if(!context.getSharedPreferences("gguf-v2",0).edit().putLong("verified_mtime",model().lastModified()).commit())throw new IOException("verification receipt");
    ok=true;result="Gemma4 GGUF 完整SHA-256校验通过";
   }catch(Exception e){if(cancel.get())result="已停止导入；原文件未修改";}
   finally{if(stage!=null)stage.delete();lease.close();finish(l,ok,result);}
  }},"gguf-import").start();return true;
 }
 public boolean verifyExisting(Listener l){
  if(!hasLocalFile()||!begin())return false;
  new Thread(new Runnable(){public void run(){
   EngineLease lease=EngineLease.tryAcquire();
   if(lease==null){finish(l,false,"其他推理任务正在运行");return;}
   boolean ok=false;String result="现有文件校验失败，未修改文件";
   try{
    state(l,"正在重新校验现有私有文件");
    final long[] last={0};
    GgufCore.verifyModel(model(),new java.util.function.BooleanSupplier(){public boolean getAsBoolean(){return cancel.get();}},new java.util.function.LongConsumer(){public void accept(long n){if(n-last[0]>=64L*1024*1024||n==GgufCore.MODEL_BYTES){last[0]=n;main.post(new Runnable(){public void run(){l.progress(n);}});}}});
    if(cancel.get())throw new InterruptedIOException();
    if(!context.getSharedPreferences("gguf-v2",0).edit().putLong("verified_mtime",model().lastModified()).commit())throw new IOException("receipt");
    ok=true;result="现有模型SHA-256校验通过";
   }catch(Exception e){if(cancel.get())result="已停止校验";}
   finally{lease.close();finish(l,ok,result);}
  }},"gguf-reverify").start();return true;
 }
 private static String readPid(InputStream stream)throws IOException{
  ByteArrayOutputStream out=new ByteArrayOutputStream();int c;
  while((c=stream.read())!=-1&&c!=10){if(out.size()>=64)throw new IOException("PID frame");out.write(c);}
  if(c!=10)throw new IOException("no PID");
  String line=out.toString("US-ASCII");
  if(!line.matches("MMOE_PID [1-9][0-9]{0,8}"))throw new IOException("PID malformed");
  return line.substring(9);
 }
 private static String procIdentity(String pid)throws IOException{
  try(BufferedReader r=new BufferedReader(new FileReader("/proc/"+pid+"/stat"))){
   String line=r.readLine();if(line==null)throw new IOException("stat");
   int end=line.lastIndexOf(") ");if(end<0)throw new IOException("stat");
   String[] fields=line.substring(end+2).split(" ");
   if(fields.length<20||!fields[1].equals(Integer.toString(android.os.Process.myPid()))||!fields[19].matches("[0-9]+"))throw new IOException("not own child");
   return fields[19];
  }
 }
 private static long field(File f,String key)throws IOException{
  try(BufferedReader r=new BufferedReader(new FileReader(f))){
   String line;while((line=r.readLine())!=null)if(line.startsWith(key+":")){
    Matcher m=Pattern.compile("^"+key+":\\s+(\\d+)\\s+kB\\s*$").matcher(line);
    if(!m.matches())throw new IOException("status field");
    return Math.multiplyExact(Long.parseLong(m.group(1)),1024L);
   }
  }throw new IOException("status unavailable");
 }
 private long available(){
  ActivityManager a=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
  if(a==null)return -1;ActivityManager.MemoryInfo i=new ActivityManager.MemoryInfo();a.getMemoryInfo(i);
  return i.lowMemory?-1:i.availMem;
 }
 private int thermal(){
  if(Build.VERSION.SDK_INT<29)return -1;
  PowerManager p=(PowerManager)context.getSystemService(Context.POWER_SERVICE);
  return p==null?-1:p.getCurrentThermalStatus();
 }
 private boolean cool(){int t=thermal();return t>=0&&t<=1;}
 private boolean validRunner(File f)throws Exception{
  if(!f.isFile()||!f.canExecute()||f.length()!=8163600L)return false;
  java.security.MessageDigest d=java.security.MessageDigest.getInstance("SHA-256");
  try(InputStream in=new FileInputStream(f)){byte[] b=new byte[65536];int n;while((n=in.read(b))>0)d.update(b,0,n);}
  return GgufCore.hex(d.digest()).equals(RUNNER_SHA);
 }
 public boolean generate(String input,int threads,int tokens,Listener l){
  final String prompt;
  try{prompt=GgufCore.safePrompt(input);}catch(Exception e){main.post(new Runnable(){public void run(){l.done(false,"问题须为单段、最多256 UTF-8字节");}});return false;}
  if((threads!=4&&threads!=6)||(tokens!=64&&tokens!=128)||!begin())return false;
  new Thread(new Runnable(){public void run(){
   EngineLease lease=EngineLease.tryAcquire();File promptFile=null;Process p=null;
   if(lease==null){finish(l,false,"其他推理任务正在运行");return;}
   boolean ok=false;String result="推理失败或未完整结束";
   try{
    if(!ready()){result="请先完成模型校验导入";return;}
    if(Build.VERSION.SDK_INT<34){result="独立引擎要求Android API34+";return;}
    long avail=available();if(avail<4*GIB||!cool()){result="内存或热状态不满足启动门禁";return;}
    long anonCap=Math.min(HARD,avail-RESERVE);
    File bin=new File(context.getApplicationInfo().nativeLibraryDir,"libllama_gguf.so");
    if(!validRunner(bin)){result="独立推理引擎缺失或SHA不符";return;}
    promptFile=File.createTempFile("gguf-prompt-",".txt",context.getCacheDir());
    try(FileOutputStream f=new FileOutputStream(promptFile)){f.write(prompt.getBytes(StandardCharsets.UTF_8));}
    if(cancel.get())return;
    if(available()<4*GIB||!cool()||field(new File("/proc/self/status"),"VmRSS")>=HARD){result="启动前安全门禁未通过";return;}
    List<String> cmd=Arrays.asList(bin.getAbsolutePath(),"-m",model().getAbsolutePath(),"-f",promptFile.getAbsolutePath(),
      "--mmap","--no-direct-io","--no-repack","--device","none","-ngl","0","--fit","off","-c","512","--no-context-shift","-b","16","-ub","8",
      "-t",String.valueOf(threads),"-tb","4","-np","1","--no-warmup","--single-turn","--simple-io","--color","off",
      "--reasoning","off","--show-timings","--perf","--temp","0","-n",String.valueOf(tokens));
    // Android public java.lang.Process has no pid(). Fixed shell only emits its own PID and
    // execs POSITIONAL arguments without interpolation. Prompt never enters this command string.
    List<String> wrapped=new ArrayList<>(Arrays.asList("/system/bin/sh","-c","printf 'MMOE_PID %s\\n' \"$$\"; exec \"$@\"","mm-bridge"));
    wrapped.addAll(cmd);
    ProcessBuilder pb=new ProcessBuilder(wrapped);pb.directory(context.getFilesDir());
    Iterator<String> env=pb.environment().keySet().iterator();while(env.hasNext()){String k=env.next();if(k.startsWith("LLAMA_ARG_")||k.startsWith("MOBILEMOE_"))env.remove();}
    pb.environment().put("MOBILEMOE_DEFER_MMAP","1");
    p=pb.start();process=p;p.getOutputStream().close();
    final Process child=p;final long start=SystemClock.elapsedRealtime();final String[] parserResult={null};
    final BufferedInputStream stream=new BufferedInputStream(child.getInputStream());
    FutureTask<String> pidRead=new FutureTask<String>(new Callable<String>(){public String call()throws Exception{return readPid(stream);}});
    Thread pidThread=new Thread(pidRead,"gguf-pid");pidThread.start();
    String pid=pidRead.get(2,TimeUnit.SECONDS);
    String identity=procIdentity(pid);
    if(cancel.get())return;
    final AtomicBoolean failed=new AtomicBoolean(false);
    Thread stderr=new Thread(new Runnable(){public void run(){try(InputStream in=child.getErrorStream()){byte[] b=new byte[8192];while(in.read(b)>0){} }catch(IOException ignored){}}},"gguf-stderr");stderr.start();
    Thread stdout=new Thread(new Runnable(){public void run(){
     GgufCore.CliParser parser=new GgufCore.CliParser(prompt,new java.util.function.Consumer<String>(){public void accept(String text){main.post(new Runnable(){public void run(){if(!cancel.get())l.delta(text);}});}});
     try(Reader r=new InputStreamReader(stream,StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT))){
      char[] b=new char[512];int n;while((n=r.read(b))>0)parser.feed(new String(b,0,n));parserResult[0]=parser.finish();
     }catch(Exception e){failed.set(true);}
    }},"gguf-stdout");stdout.start();
    state(l,"本地运行 · 仅CPU · 512上下文");
    String stop=null;long peak=0;File childStatus=new File("/proc/"+pid+"/status"),selfStatus=new File("/proc/self/status");
    while(child.isAlive()){
     if(cancel.get()){stop="已停止";break;}
     if(failed.get()){stop="输出解析失败";break;}
     if(SystemClock.elapsedRealtime()-start>180000){stop="180秒超时";break;}
     if(available()<RESERVE||!cool()){stop="内存不足或热状态升高";break;}
     try{
      if(!procIdentity(pid).equals(identity))throw new IOException("pid changed");
      long rss=field(childStatus,"VmRSS"),hwm=field(childStatus,"VmHWM"),self=field(selfStatus,"VmRSS");
      peak=Math.max(peak,Math.max(rss,hwm)+self);
      if(peak>HARD||field(childStatus,"RssAnon")+field(childStatus,"RssShmem")>anonCap){stop="达到内存上限";break;}
     }catch(Exception e){if(child.isAlive())stop="无法可靠读取进程内存";break;}
     if(child.waitFor(250,TimeUnit.MILLISECONDS))break;
    }
    if(stop!=null)child.destroyForcibly();
    if(!child.waitFor(5,TimeUnit.SECONDS)){result="进程停止未确认";return;}
    stdout.join(3000);stderr.join(3000);
    if(stop!=null){result=stop;return;}
    if(cancel.get()){result="已停止";return;}
    if(peak==0||child.exitValue()!=0||failed.get()||stdout.isAlive()||parserResult[0]==null){result="引擎退出或输出未完整验证";return;}
    ok=true;result=parserResult[0]+" · 已观测RSS峰值 "+String.format(Locale.ROOT,"%.2f GiB",(double)peak/GIB);
   }catch(Exception e){if(cancel.get())result="已停止";}
   finally{
    if(p!=null&&p.isAlive()){p.destroyForcibly();try{if(!p.waitFor(5,TimeUnit.SECONDS)){state(l,"旧进程未确认退出，保持推理互斥");return;}}catch(InterruptedException e){Thread.currentThread().interrupt();return;}}
    process=null;if(promptFile!=null)promptFile.delete();lease.close();finish(l,ok,result);
   }
  }},"gguf-runner").start();return true;
 }
}
