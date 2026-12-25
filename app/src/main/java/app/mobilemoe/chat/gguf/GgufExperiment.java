package app.mobilemoe.chat.gguf;
import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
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
 private volatile String activeSha=GgufCore.MODEL_SHA;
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
 private MachineOwner createMachineFor(File modelPath,RunProfile profile,int ctx,String key,long readyMs)throws Exception{
  if(Build.VERSION.SDK_INT<34||available()<4*GIB||!cool()||modelPath==null||!modelPath.isFile()||!verifiedMachine())throw new IOException("machine launch gate");
  EngineLease lease=EngineLease.tryAcquire();if(lease==null)throw new IOException("engine busy");
  Process p=null;boolean handed=false;
  try{
   long cap=Math.min(HARD,available()-RESERVE);if(cap<=0||!cool()||cancel.get())throw new IOException("machine launch gate");
   List<String> cmd=new ArrayList<>(Arrays.asList("/system/bin/sh","-c","printf 'MMOE_PID %s\\n' \"$$\"; exec \"$@\"","mm-bridge",
    machineBinary().getAbsolutePath(),"-m",modelPath.getAbsolutePath(),"--mmap","--no-direct-io","--no-repack","--device","none","-ngl","0","--fit","off",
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
   MachineTransport t=new MachineTransport(child,ctx,guard,readyMs,profile.fused,profile.profiling,profile.flat,profile.prefetch);
   MachineOwner owner=new MachineOwner(child,lease,t,key,pid,peak);
   synchronized(machineLock){machine=owner;}reapMachine(owner);handed=true;return owner;
  }finally{
   if(!handed){if(p!=null){p.destroyForcibly();try{if(!p.waitFor(5,TimeUnit.SECONDS)){final Process unreaped=p;new Thread(()->{try{unreaped.waitFor();lease.close();}catch(InterruptedException e){Thread.currentThread().interrupt();}},"mm-machine-failed-reaper").start();throw new IOException("stop unconfirmed");}}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("stop unconfirmed",e);} }process=null;lease.close();}
  }
 }
 public boolean generateSession(String input,RunProfile profile,int ctx,List<HistoryCodec.Turn> history,Listener l){
  if(profile==null||history==null||l==null||!machineAvailable()||!RunProfile.contextAllowed(ctx)||ctx>maxContext())return false;
  if(!isOriginal()&&(profile.lookup||profile.fused||profile.flat||profile.prefetch))return false;
  try{MachineTransport.requestBytes(1,profile.tokens,history,input);}catch(IOException e){main.post(()->l.done(false,"问题为空或UTF-8输入超过16KiB"));return false;}
  if(!begin())return false;
  final List<HistoryCodec.Turn> snapshot=new ArrayList<>(history);
  new Thread(()->{
   boolean ok=false;String result="会话未完成，已安全停止";MachineOwner owner=null;
   try{
    String key=activeSha+":"+ctx+":"+profile.threads+":"+profile.batch+":"+profile.microbatch+":"+profile.thinking+":"+profile.lookup+":"+profile.fused+":"+profile.profiling+":"+profile.flat+":"+profile.prefetch;
    owner=machine;
    if(owner!=null&&(!owner.transport.alive()||!owner.profile.equals(key))){
     owner.transport.close();if(!owner.transport.awaitStopped(5000))throw new IOException("old worker");
     synchronized(machineLock){if(machine==owner)machine=null;if(process==owner.child)process=null;owner.lease.close();}
     owner=null;
    }
    if(cancel.get()||!ready())throw new IOException("cancel or model unavailable");
    if(owner==null){state(l,"正在加载CPU本地会话"+(profile.fused?" · IQ2融合实验":""));owner=createMachineFor(model(),profile,ctx,key,180000);}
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
 public GgufExperiment(Context c){
  context=c.getApplicationContext();
  try{String saved=catalog().getString("active",GgufCore.MODEL_SHA);if(GgufCore.MODEL_SHA.equals(saved)||record(saved)!=null)activeSha=saved;}catch(ClassCastException ignored){}
 }
 private SharedPreferences catalog(){return context.getSharedPreferences("gguf-catalog-v1",0);}
 private File dir(){return new File(context.getFilesDir(),"gguf-v2");}
 private File originalFile(){return new File(dir(),GgufCore.MODEL_NAME);}
 private File slotsDir()throws IOException{
  File root=dir().getCanonicalFile(),d=new File(root,"slots");
  if(!d.getCanonicalFile().equals(d))throw new IOException("slot directory");
  return d;
 }
 private File slotFile(String sha)throws IOException{
  if(!GgufSlot.validSha(sha)||GgufCore.MODEL_SHA.equals(sha))throw new IOException("slot id");
  File d=slotsDir().getCanonicalFile(),f=new File(d,sha+".gguf");
  if(!f.getCanonicalFile().equals(f))throw new IOException("slot path");
  return f;
 }
 private File model()throws IOException{return isOriginal()?originalFile():slotFile(activeSha);}
 private GgufSlot record(String sha){
  if(!GgufSlot.validSha(sha)||GgufCore.MODEL_SHA.equals(sha))return null;
  try{GgufSlot r=GgufSlot.decode(catalog().getString("slot_"+sha,null));return r!=null&&r.sha.equals(sha)?r:null;}catch(ClassCastException e){return null;}
 }
 private boolean matches(GgufSlot r){
  try{File f=slotFile(r.sha);return f.isFile()&&f.length()==r.bytes&&f.lastModified()==r.mtime;}catch(Exception e){return false;}
 }
 private boolean slotReady(String sha){
  GgufSlot r=record(sha);if(r==null||!matches(r)||!machineAvailable())return false;
  try{return r.readyFor(machineDigest());}catch(IOException e){return false;}
 }
 public String modelSha(){return activeSha;}
 public boolean isOriginal(){return GgufCore.MODEL_SHA.equals(activeSha);}
 public long maxContext(){GgufSlot r=isOriginal()?null:record(activeSha);return Math.min(8192L,r==null?8192L:r.context);}
 public String modelLabel(){return isOriginal()?"Gemma 4 26B · 原模型":"Gemma 4 26B · "+activeSha.substring(0,8);}
 public List<GgufSlot> listSlots(){
  List<GgufSlot> out=new ArrayList<>();
  for(String k:catalog().getAll().keySet()){if(!k.startsWith("slot_"))continue;GgufSlot r=record(k.substring(5));if(r!=null)out.add(r);}
  out.sort(Comparator.comparing(x->x.sha));return out;
 }
 public boolean slotUsable(String sha){return slotReady(sha);}
 public boolean slotCanValidate(String sha){GgufSlot r=record(sha);return r!=null&&matches(r)&&machineAvailable();}
 public String slotStatus(String sha){
  GgufSlot r=record(sha);if(r==null||!matches(r))return "文件缺失或已改动";
  if(slotReady(sha))return "短推理通过";
  return r.runnerSha.isEmpty()?"结构确认 · 待真机测试":"引擎已升级 · 需重新测试";
 }
 public GgufLocalSettings loadLocalSettings(boolean machineReady){
  String raw=null;try{raw=context.getSharedPreferences("gguf-profiles",0).getString(GgufLocalSettings.key(activeSha),null);}catch(ClassCastException ignored){}
  return GgufLocalSettings.decode(raw,machineReady,maxContext());
 }
 public void saveLocalSettings(int threads,int ctx,int output,boolean thinking,boolean prefillLarge,boolean machineReady){
  GgufLocalSettings v=GgufLocalSettings.validated(threads,ctx,output,thinking,prefillLarge,machineReady,maxContext());
  context.getSharedPreferences("gguf-profiles",0).edit().putString(GgufLocalSettings.key(activeSha),v.encode()).apply();
 }
 public boolean ready(){
  if(!isOriginal())return slotReady(activeSha);
  File f=originalFile();long verified=context.getSharedPreferences("gguf-v2",0).getLong("verified_mtime",-1);
  return f.isFile()&&f.length()==GgufCore.MODEL_BYTES&&f.lastModified()==verified;
 }
 public boolean hasLocalFile(){return isOriginal()&&originalFile().isFile();}
 private void closeForTransition()throws Exception{
  MachineOwner old=machine;if(old==null){if(process!=null&&process.isAlive())throw new IOException("old process");return;}
  old.transport.close();if(!old.transport.awaitStopped(5000))throw new IOException("old worker");
  synchronized(machineLock){if(machine==old)machine=null;if(process==old.child)process=null;old.lease.close();}
 }
 public boolean selectModel(String sha,Listener l){
  if(l==null||!GgufSlot.validSha(sha)||(!GgufCore.MODEL_SHA.equals(sha)&&!slotReady(sha))||!begin())return false;
  new Thread(()->{boolean ok=false;String result="切换失败，原模型保留";try{
   closeForTransition();if(cancel.get())throw new IOException("cancel");
   if(!GgufCore.MODEL_SHA.equals(sha)&&!slotReady(sha))throw new IOException("not ready");
   if(!catalog().edit().putString("active",sha).commit())throw new IOException("selection receipt");
   activeSha=sha;ok=true;result="已切换模型；旧KV已释放";
  }catch(Exception ignored){}finally{finish(l,ok,result);}},"gguf-select").start();return true;
 }
 public boolean importVariant(Uri uri,String expected,Listener l){
  final String want;try{want=GgufSlot.normalizedExpected(expected);}catch(IllegalArgumentException e){return false;}
  if(uri==null||!"content".equals(uri.getScheme())||l==null||!machineAvailable()||!begin())return false;
  new Thread(()->{
   EngineLease lease=null;File stage=null,published=null;boolean ok=false;String result="候选导入失败；原模型未改动";
   try{
    closeForTransition();if(cancel.get())throw new InterruptedIOException();
    lease=EngineLease.tryAcquire();if(lease==null)throw new IOException("engine busy");
    if(listSlots().size()>=GgufSlot.MAX_SLOTS){result="候选槽已满，未修改文件";return;}
    File d=slotsDir();if(!d.isDirectory()&&!d.mkdirs())throw new IOException("directory");
    if(d.getUsableSpace()<GgufSlot.MIN_BYTES+GgufSlot.RESERVE){result="空间不足；须保留5GiB";return;}
    stage=File.createTempFile("candidate-",".part",d);state(l,"正在本地复制并计算候选SHA-256");
    GgufSlot.CopyResult copied;
    try(InputStream in=context.getContentResolver().openInputStream(uri)){
     if(in==null)throw new IOException("provider");importing=in;
     copied=GgufSlot.copyToStage(in,stage,want,()->cancel.get(),d::getUsableSpace,n->main.post(()->l.progress(n)));
    }finally{importing=null;}
    if(cancel.get())throw new InterruptedIOException();
    if(GgufCore.MODEL_SHA.equals(copied.sha)){result="与原模型SHA相同，请使用原模型入口；未重复保存";return;}
    GgufSlot old=record(copied.sha);
    if(old!=null&&matches(old)){ok=true;result="候选已存在；未重复保存";return;}
    GgufCompatibility.Report report;
    try(InputStream in=new BufferedInputStream(new FileInputStream(stage))){importing=in;report=GgufCompatibility.inspect(in,copied.bytes);}
    catch(IOException incompatible){String reason=incompatible.getMessage();result="候选结构未通过"+(reason!=null&&reason.startsWith("GGUF preflight: ")?" · "+reason.substring(16):"")+"；未修改原模型";return;}
    finally{importing=null;}
    state(l,"GGUF结构确认；等待独立真机短推理");
    File dest=slotFile(copied.sha);
    if(cancel.get())throw new InterruptedIOException();
    if(dest.exists()){
     // Recover a crash-orphan only after exact SHA and length against same user-selected bytes.
     if(!dest.isFile()||dest.length()!=copied.bytes){result="同名槽内容无效；未覆盖任何文件";return;}
     state(l,"核验同SHA旧槽；不覆盖原文件");
     try(InputStream in=new FileInputStream(dest)){importing=in;
      GgufSlot.CopyResult verified=GgufSlot.copyBounded(in,new OutputStream(){public void write(int x){}public void write(byte[] x,int o,int n){}},copied.bytes,copied.sha,()->cancel.get(),()->Long.MAX_VALUE,0,n->{});
      if(verified.bytes!=copied.bytes)throw new IOException("orphan size");
     }finally{importing=null;}
     if(cancel.get()||!dest.setWritable(false,true))throw new IOException("orphan changed");
    }else{
     if(!stage.setWritable(false,true))throw new IOException("staged file");
     java.nio.file.Files.move(stage.toPath(),dest.toPath());stage=null;published=dest;
    }
    GgufSlot r=new GgufSlot(copied.sha,copied.bytes,dest.lastModified(),report.context,report.exactExperimentalShapesAndTypes,!want.isEmpty(),"");
    if(!matches(r)||!catalog().edit().putString("slot_"+r.sha,r.encode()).commit())throw new IOException("slot receipt");
    published=null;ok=true;result="候选结构确认；请在模型菜单点击短推理验证，尚不可运行";
   }catch(Exception e){if(cancel.get())result="已取消；未修改原模型";else if("SHA-256 mismatch".equals(e.getMessage()))result="候选SHA-256与预期不符；未保存";else if("size/disk bound".equals(e.getMessage())||"disk reserve".equals(e.getMessage()))result="候选超过大小/磁盘保留门禁；未保存";}
   finally{if(stage!=null)stage.delete();if(published!=null)published.delete();if(lease!=null)lease.close();finish(l,ok,result);}
  },"gguf-slot-import").start();return true;
 }
 public boolean validateVariant(String sha,Listener l){
  GgufSlot first=record(sha);
  if(l==null||first==null||!matches(first)||!machineAvailable()||!begin())return false;
  new Thread(()->{
   MachineOwner owner=null;boolean ok=false;String result="短推理未通过；候选保持禁用";
   try{
    closeForTransition();if(cancel.get())throw new InterruptedIOException();
    GgufSlot r=record(sha);if(r==null||!matches(r))throw new IOException("slot changed");
    if(Build.VERSION.SDK_INT<34||available()<4*GIB||!cool()){result="内存不足或热状态升高；稍后测试";return;}
    String runner=machineDigest();r=r.clearSmoke();
    if(!catalog().edit().putString("slot_"+sha,r.encode()).commit())throw new IOException("receipt");
    result="候选原生加载未通过或资源保护停止；保持禁用";
    state(l,"真机加载候选 · CPU6T/512ctx");
    RunProfile p=new RunProfile(6,64,false,false);
    long start=SystemClock.elapsedRealtime();
    owner=createMachineFor(slotFile(sha),p,512,"SMOKE:"+sha,120000);
    result="候选已加载，但完整固定短问未通过；保持禁用";
    state(l,"候选已原生加载；仅本地固定短问验证");
    long remaining=Math.min(60000L,180000L-(SystemClock.elapsedRealtime()-start));
    if(remaining<=0)throw new IOException("smoke deadline");
    MachineTransport.Result smoke=owner.transport.request(Collections.emptyList(),"Reply with exactly the digit 1, no other text.",64,remaining,(ch,t)->{});
    boolean accepted=GgufSlot.smokeAccepted(smoke.answer,smoke.thinking,smoke.generated,smoke.truncated);
    closeForTransition();owner=null;
    if(cancel.get()||!accepted||!matches(r)||!runner.equals(machineDigest()))throw new IOException("smoke");
    if(!catalog().edit().putString("slot_"+sha,r.afterSmoke(runner).encode()).commit())throw new IOException("receipt");
    ok=true;result="候选通过本机加载及完整短问；可以手动选择";
   }catch(Exception e){if(cancel.get())result="已取消；候选未启用";}
   finally{if(owner!=null)owner.transport.close();finish(l,ok,result);}
  },"gguf-slot-smoke").start();return true;
 }
 public boolean busy(){return busy.get();}
 private void state(Listener l,String s){main.post(new Runnable(){public void run(){l.state(s);}});}
 private void finish(Listener l,boolean ok,String s){busy.set(false);main.post(new Runnable(){public void run(){l.done(ok,s);}});}
 public void cancel(){
  cancel.set(true);stopMachine();Process p=process;if(p!=null)p.destroyForcibly();
  InputStream in=importing;if(in!=null)new Thread(new Runnable(){public void run(){try{in.close();}catch(IOException ignored){}}},"gguf-import-cancel").start();
 }
 private boolean begin(){if(!busy.compareAndSet(false,true))return false;cancel.set(false);return true;}
 public boolean importModel(Uri uri,Listener l){
  if(uri==null||!"content".equals(uri.getScheme())||!isOriginal()||!begin())return false;
  new Thread(new Runnable(){public void run(){
   EngineLease lease=EngineLease.tryAcquire();File stage=null;
   if(lease==null){finish(l,false,"其他推理任务正在运行");return;}
   boolean ok=false;String result="导入失败；原文件未修改";
   try{
    File d=dir();if(!d.isDirectory()&&!d.mkdirs())throw new IOException("directory");
    if(ready()){ok=true;result="已验证，无需重复导入";return;}
    if(originalFile().exists()){result="已有文件；请点重新校验，不覆盖原文件";return;}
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
    if(!stage.renameTo(originalFile()))throw new IOException("rename");
    stage=null;
    if(!context.getSharedPreferences("gguf-v2",0).edit().putLong("verified_mtime",originalFile().lastModified()).commit())throw new IOException("verification receipt");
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
    GgufCore.verifyModel(originalFile(),new java.util.function.BooleanSupplier(){public boolean getAsBoolean(){return cancel.get();}},new java.util.function.LongConsumer(){public void accept(long n){if(n-last[0]>=64L*1024*1024||n==GgufCore.MODEL_BYTES){last[0]=n;main.post(new Runnable(){public void run(){l.progress(n);}});}}});
    if(cancel.get())throw new InterruptedIOException();
    if(!context.getSharedPreferences("gguf-v2",0).edit().putLong("verified_mtime",originalFile().lastModified()).commit())throw new IOException("receipt");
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
  if(profile==null||!isOriginal()||!begin())return false;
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
    List<String> cmd=new ArrayList<>(Arrays.asList(bin.getAbsolutePath(),"-m",originalFile().getAbsolutePath(),"-f",promptFile.getAbsolutePath(),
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
