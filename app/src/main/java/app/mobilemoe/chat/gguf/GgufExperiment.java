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
 private final Object machineLock=new Object();
 private volatile MachineOwner machine;
 private static final class MachineOwner {
  final Process child;final EngineLease lease;final MachineTransport transport;final String profile,pid;
  final java.util.concurrent.atomic.AtomicLong peak;
  MachineOwner(Process p,EngineLease l,MachineTransport t,String key,String pid,java.util.concurrent.atomic.AtomicLong peak){child=p;lease=l;transport=t;profile=key;this.pid=pid;this.peak=peak;}
 }
 private File machineBinary(){return new File(context.getApplicationInfo().nativeLibraryDir,"libllama_machine.so");}
 private String machineDigest() throws IOException {
  try(BufferedReader in=new BufferedReader(new InputStreamReader(context.getAssets().open("gguf/MACHINE_SHA256"),StandardCharsets.US_ASCII))){
   String value=in.readLine();if(value==null||!value.matches("[0-9a-f]{64}")||in.readLine()!=null)throw new IOException("machine digest receipt");return value;
  }
 }
 /** No user-facing multi-turn option unless a separate worker and its build receipt were packaged. */
 public boolean machineAvailable(){
  try{return machineBinary().isFile()&&machineBinary().canExecute()&&machineDigest().length()==64;}catch(IOException e){return false;}
 }
 private void stopMachine(){
  MachineOwner old=machine;
  if(old!=null)old.transport.close();
 }
 private void reapMachine(final MachineOwner owner){
  new Thread(()->{
   try{owner.child.waitFor();}catch(InterruptedException e){Thread.currentThread().interrupt();return;}
   owner.transport.close();
   synchronized(machineLock){if(machine==owner)machine=null;if(process==owner.child)process=null;owner.lease.close();}
  },"gguf-session-reaper").start();
 }
 private boolean verifiedMachine()throws Exception{
  if(!machineAvailable())return false;
  java.security.MessageDigest d=java.security.MessageDigest.getInstance("SHA-256");
  try(InputStream in=new FileInputStream(machineBinary())){byte[] buf=new byte[65536];int n;while((n=in.read(buf))>0)d.update(buf,0,n);}
  return GgufCore.hex(d.digest()).equals(machineDigest());
 }
 private MachineOwner createMachine(RunProfile profile,int ctx,String key)throws Exception{
  if(Build.VERSION.SDK_INT<34||available()<4*GIB||!cool()||!ready()||!verifiedMachine())throw new IOException("machine launch gate");
  EngineLease lease=EngineLease.tryAcquire();if(lease==null)throw new IOException("engine busy");
  Process p=null;boolean handed=false;
  try{
   long cap=Math.min(HARD,available()-RESERVE);if(cap<=0||!cool()||cancel.get())throw new IOException("machine launch gate");
   List<String> cmd=new ArrayList<>(Arrays.asList("/system/bin/sh","-c","printf 'MMOE_PID %s\\n' \"$$\"; exec \"$@\"","mm-bridge",
    machineBinary().getAbsolutePath(),"-m",model().getAbsolutePath(),"--mmap","--no-direct-io","--no-repack","--device","none","-ngl","0","--fit","off",
    "-np","1","--no-warmup","--simple-io","--color","off","--temp","0","--no-context-shift","-c",Integer.toString(ctx),
    "-b",Integer.toString(profile.batch),"-ub",Integer.toString(profile.microbatch),"-t",Integer.toString(profile.threads),"-tb","4",
    "--reasoning",profile.thinking?"on":"off","-n",Integer.toString(profile.tokens)));
   // Context <= actual SWA window (1024): preserve full KV to avoid needless early checkpoints.
   if(ctx<=1024)cmd.add("--swa-full");
   cmd.addAll(profile.speculativeArgs());
   ProcessBuilder pb=new ProcessBuilder(cmd);pb.directory(context.getFilesDir());
   Iterator<String> it=pb.environment().keySet().iterator();while(it.hasNext()){String k=it.next();if(k.startsWith("LLAMA_ARG_")||k.startsWith("MOBILEMOE_"))it.remove();}
   pb.environment().put("MOBILEMOE_DEFER_MMAP","1");pb.environment().put("MOBILEMOE_MACHINE","1");if(profile.fused)pb.environment().put("MOBILEMOE_IQ2_FUSED","1");if(profile.profiling)pb.environment().put("MOBILEMOE_PROFILE","1");if(profile.flat)pb.environment().put("MOBILEMOE_FLAT_EXPERTS","1");if(profile.prefetch)pb.environment().put("MOBILEMOE_EXPERT_PREFETCH","1");
   p=pb.start();process=p;final Process child=p;
   FutureTask<String> fr=new FutureTask<>(()->readPid(child.getInputStream()));new Thread(fr,"mm-machine-pid").start();
   String pid=fr.get(2,TimeUnit.SECONDS);ProcCounters first=procSample(pid);
   File status=new File("/proc/"+pid+"/status"),self=new File("/proc/self/status");
   java.util.concurrent.atomic.AtomicLong peak=new java.util.concurrent.atomic.AtomicLong();
   MachineTransport.Guard guard=()->{
    if(cancel.get()||available()<RESERVE||!cool()||!child.isAlive())throw new IOException("device resource");
    if(first.start!=procSample(pid).start)throw new IOException("pid changed");
    long rss=Math.max(field(status,"VmRSS"),field(status,"VmHWM"))+field(self,"VmRSS");
    peak.accumulateAndGet(rss,Math::max);
    if(rss>HARD||field(status,"RssAnon")+field(status,"RssShmem")>cap)throw new IOException("memory cap");
   };
   MachineTransport t=new MachineTransport(child,ctx,guard,180000,profile.fused,profile.profiling,profile.flat,profile.prefetch);
   MachineOwner owner=new MachineOwner(child,lease,t,key,pid,peak);
   synchronized(machineLock){machine=owner;}reapMachine(owner);handed=true;return owner;
  }finally{
   if(!handed){if(p!=null){p.destroyForcibly();try{if(!p.waitFor(5,TimeUnit.SECONDS)){final Process unreaped=p;new Thread(()->{try{unreaped.waitFor();lease.close();}catch(InterruptedException e){Thread.currentThread().interrupt();}},"mm-machine-failed-reaper").start();throw new IOException("stop unconfirmed");}}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("stop unconfirmed",e);} }process=null;lease.close();}
  }
 }
 public boolean generateSession(String input,RunProfile profile,int ctx,List<HistoryCodec.Turn> history,Listener l){
  if(profile==null||history==null||l==null||!machineAvailable()||!RunProfile.contextAllowed(ctx))return false;
  try{MachineTransport.requestBytes(1,profile.tokens,history,input);}catch(IOException e){main.post(()->l.done(false,"问题为空或UTF-8输入超过16KiB"));return false;}
  if(!begin())return false;
  final List<HistoryCodec.Turn> snapshot=new ArrayList<>(history);
  new Thread(()->{
   boolean ok=false;String result="会话未完成，已安全停止";MachineOwner owner=null;
   try{
    String key=ctx+":"+profile.threads+":"+profile.batch+":"+profile.microbatch+":"+profile.thinking+":"+profile.lookup+":"+profile.fused+":"+profile.profiling+":"+profile.flat+":"+profile.prefetch;
    owner=machine;
    if(owner!=null&&(!owner.transport.alive()||!owner.profile.equals(key))){
     owner.transport.close();if(!owner.transport.awaitStopped(5000))throw new IOException("old worker");
     synchronized(machineLock){if(machine==owner)machine=null;if(process==owner.child)process=null;owner.lease.close();}
     owner=null;
    }
    if(cancel.get()||!ready())throw new IOException("cancel or model unavailable");
    if(owner==null){state(l,"正在加载CPU本地会话"+(profile.fused?" · IQ2融合实验":""));owner=createMachine(profile,ctx,key);}
    else state(l,"复用本地会话，正在计算");
    ProcCounters before=null;try{before=procSample(owner.pid);}catch(Exception unavailable){}
    final boolean[] thought={false},answer={false};
    MachineTransport.Result r=owner.transport.request(snapshot,input,profile.tokens,180000,(ch,part)->{
     String prefix="";
     if(ch.equals("thinking")&&!thought[0]){thought[0]=true;prefix="[Start thinking]\n";}
     if(ch.equals("answer")&&!answer[0]){answer[0]=true;if(thought[0])prefix="\n[End thinking]\n";}
     final String delta=prefix+part;main.post(()->{if(!cancel.get())l.delta(delta);});
    });
    if(cancel.get())throw new IOException("cancel");
    String io="I/O/CPU=未知";try{if(before!=null)io=before.delta(procSample(owner.pid));}catch(Exception unavailable){}
    ok=true;result=String.format(Locale.ROOT,"预填 %.2f t/s · 生成 %.2f t/s · KV复用 %d token · RSS %.2f GiB",r.prefill,r.decode,r.cache,(double)owner.peak.get()/GIB)+
       "\n原生预填="+r.prompt+" · 前次原始提示共同前缀="+r.priorCommon+"/"+r.priorTokens+" · 本轮提示="+r.totalPrompt+" · 实际生成="+r.generated+" · 草稿通过="+r.accepted+"/"+r.draft+" · 丢弃历史对="+r.dropped+(r.truncated?" · 达到生成限制":"")+(profile.fused?" · IQ2融合已确认":"")+"\n"+io+(r.profileSummary==null?"":"\n"+r.profileSummary)+(profile.flat?"\n跨专家队列：实际执行 "+r.flatOps+" 算子"+(r.flatOps==0?"（本轮均使用原调度）":""):"")+(r.prefetchSummary==null?"":"\n"+r.prefetchSummary);
   }catch(Exception e){if(owner!=null)owner.transport.close();if(cancel.get())result="已取消并释放会话";}
   finally{finish(l,ok,result);}
  },"gguf-machine-call").start();return true;
 }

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
  cancel.set(true);stopMachine();Process p=process;if(p!=null)p.destroyForcibly();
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
 private static ProcCounters procSample(String pid)throws IOException{
  String stat,io=null;
  try(BufferedReader r=new BufferedReader(new FileReader("/proc/"+pid+"/stat"))){stat=r.readLine();}
  if(stat==null)throw new IOException("stat");
  try(BufferedReader r=new BufferedReader(new FileReader("/proc/"+pid+"/io"))){StringBuilder b=new StringBuilder();String line;while((line=r.readLine())!=null){if(b.length()+line.length()>4096)throw new IOException("io bound");b.append(line).append('\n');}io=b.toString();}catch(IOException ignored){}
  try{return ProcCounters.parse(stat,io,android.os.Process.myPid());}catch(RuntimeException e){throw new IOException("not owned process",e);}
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
  try{return generate(input,new RunProfile(threads,tokens,false,false),l);}catch(IllegalArgumentException e){return false;}
 }
 public boolean generate(String input,RunProfile profile,Listener l){
  final String prompt;
  try{prompt=GgufCore.safePrompt(input);}catch(Exception e){main.post(new Runnable(){public void run(){l.done(false,"问题须为单段、最多256 UTF-8字节");}});return false;}
  if(profile==null||!begin())return false;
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
    List<String> cmd=new ArrayList<>(Arrays.asList(bin.getAbsolutePath(),"-m",model().getAbsolutePath(),"-f",promptFile.getAbsolutePath(),
      "--mmap","--no-direct-io","--no-repack","--device","none","-ngl","0","--fit","off",
      "-np","1","--no-warmup","--single-turn","--simple-io","--color","off","--show-timings","--perf","--temp","0"));
    cmd.addAll(profile.args());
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
    ProcCounters firstSample=procSample(pid),lastSample=firstSample;
    if(cancel.get())return;
    final AtomicBoolean failed=new AtomicBoolean(false);
    Thread stderr=new Thread(new Runnable(){public void run(){try(InputStream in=child.getErrorStream()){byte[] b=new byte[8192];while(in.read(b)>0){} }catch(IOException ignored){}}},"gguf-stderr");stderr.start();
    Thread stdout=new Thread(new Runnable(){public void run(){
     GgufCore.CliParser parser=new GgufCore.CliParser(prompt,new java.util.function.Consumer<String>(){public void accept(String text){main.post(new Runnable(){public void run(){if(!cancel.get())l.delta(text);}});}});
     try(Reader r=new InputStreamReader(stream,StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT))){
      char[] b=new char[512];int n;while((n=r.read(b))>0)parser.feed(new String(b,0,n));parserResult[0]=parser.finish();
     }catch(Exception e){failed.set(true);}
    }},"gguf-stdout");stdout.start();
    state(l,"CPU · "+profile.threads+"线程 · "+(profile.thinking?"思考":"快速"));
    String stop=null;long peak=0;File childStatus=new File("/proc/"+pid+"/status"),selfStatus=new File("/proc/self/status");
    while(child.isAlive()){
     if(cancel.get()){stop="已停止";break;}
     if(failed.get()){stop="输出解析失败";break;}
     if(SystemClock.elapsedRealtime()-start>180000){stop="180秒超时";break;}
     if(available()<RESERVE||!cool()){stop="内存不足或热状态升高";break;}
     try{
      lastSample=procSample(pid);if(lastSample.start!=firstSample.start)throw new IOException("pid changed");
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
    ok=true;result=parserResult[0]+" · RSS "+String.format(Locale.ROOT,"%.2f GiB",(double)peak/GIB)+"\n"+firstSample.delta(lastSample);
   }catch(Exception e){if(cancel.get())result="已停止";}
   finally{
    if(p!=null&&p.isAlive()){p.destroyForcibly();try{if(!p.waitFor(5,TimeUnit.SECONDS)){state(l,"旧进程未确认退出，保持推理互斥");return;}}catch(InterruptedException e){Thread.currentThread().interrupt();return;}}
    process=null;if(promptFile!=null)promptFile.delete();lease.close();finish(l,ok,result);
   }
  }},"gguf-runner").start();return true;
 }
}
