package app.mobilemoe.chat.gguf;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Offline stdin/stdout transport for the pinned b9590 machine-worker protocol.
 * A caller must supply an independently verified binary and an actual device guard.
 * One owner thread calls request; close may be called concurrently.
 */
public final class MachineTransport implements AutoCloseable {
 public interface Guard { void check() throws IOException; }
 public interface Sink { void delta(String channel,String text); }
 public static final class Message {
  public final String role,content;
  Message(String r,String c){role=r;content=c;}
 }
 public static final class Result {
  public final String answer,thinking;
  public final int prompt,cache,generated,dropped,priorCommon,priorTokens,totalPrompt,draft,accepted;
  public final boolean truncated;
  public final String profileSummary,prefetchSummary;public final int flatOps;
  public final double prefill,decode;
  Result(String answer,String thinking,int prompt,int cache,int generated,int dropped,int priorCommon,int priorTokens,int totalPrompt,int draft,int accepted,boolean truncated,double prefill,double decode,String profileSummary,int flatOps,String prefetchSummary){
   this.answer=answer;this.thinking=thinking;this.prompt=prompt;this.cache=cache;this.generated=generated;this.dropped=dropped;this.priorCommon=priorCommon;this.priorTokens=priorTokens;this.totalPrompt=totalPrompt;this.draft=draft;this.accepted=accepted;this.truncated=truncated;this.prefill=prefill;this.decode=decode;this.profileSummary=profileSummary;this.flatOps=flatOps;this.prefetchSummary=prefetchSummary;
  }
 }
 private static final int MAX_FRAME=65536, MAX_TEXT=16384;
 private static final String PREFIX="MMOE_JSON ";
 private final Process child; private final Guard guard;
 private final int context;private final boolean expectedProfile,expectedFlat,expectedPrefetch;
 private final BlockingQueue<String> queue=new ArrayBlockingQueue<>(256);
 private final ScheduledExecutorService watchdog=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"mm-machine-guard");t.setDaemon(true);return t;});
 private volatile boolean closed,ready,active;
 private volatile long idleSince=System.nanoTime();
 private volatile IOException failure;
 private long nextId=1;
 private final OutputStream out;
 private final Thread reader,err;
 private static final String EOF="\u0000";
 public MachineTransport(Process p,int ctx,Guard g,long readyMs)throws IOException {this(p,ctx,g,readyMs,false);}
 public MachineTransport(Process p,int ctx,Guard g,long readyMs,boolean expectedFused)throws IOException {this(p,ctx,g,readyMs,expectedFused,false);}
 public MachineTransport(Process p,int ctx,Guard g,long readyMs,boolean expectedFused,boolean expectedProfile)throws IOException {this(p,ctx,g,readyMs,expectedFused,expectedProfile,false);}
 public MachineTransport(Process p,int ctx,Guard g,long readyMs,boolean expectedFused,boolean expectedProfile,boolean expectedFlat)throws IOException {this(p,ctx,g,readyMs,expectedFused,expectedProfile,expectedFlat,false);}
 public MachineTransport(Process p,int ctx,Guard g,long readyMs,boolean expectedFused,boolean expectedProfile,boolean expectedFlat,boolean expectedPrefetch)throws IOException {
  if(p==null||g==null||!RunProfile.contextAllowed(ctx)||readyMs<=0||readyMs>180000)throw new IOException("configuration");
  child=p;context=ctx;this.expectedProfile=expectedProfile;this.expectedFlat=expectedFlat;this.expectedPrefetch=expectedPrefetch;guard=g;out=p.getOutputStream();active=true;
  reader=new Thread(()->readLoop(p.getInputStream()),"mm-machine-stdout");reader.setDaemon(true);reader.start();
  err=new Thread(()->{try(InputStream in=p.getErrorStream()){byte[] b=new byte[4096];while(in.read(b)!=-1){}}catch(IOException ignored){}},"mm-machine-stderr");err.setDaemon(true);err.start();
  watchdog.scheduleWithFixedDelay(()->{
   if(closed)return;
   try{guard.check();if(!active&&System.nanoTime()-idleSince>TimeUnit.MINUTES.toNanos(2))throw new IOException("idle release");}
   catch(Exception e){fail(new IOException("resource guard",e));}
  },0,200,TimeUnit.MILLISECONDS);
  try{
   Map<String,String> r=read(deadline(readyMs));
   exact(r,"kind","context","iq2_fused","profile_active","flat_configured","prefetch_configured");
   if(!"ready".equals(str(r,"kind"))||number(r,"context")!=ctx||number(r,"iq2_fused")!=(expectedFused?1:0)||bool(r,"profile_active")!=expectedProfile||bool(r,"flat_configured")!=expectedFlat||bool(r,"prefetch_configured")!=expectedPrefetch)throw new IOException("handshake or IQ2 path unsupported");
   ready=true;idleSince=System.nanoTime();active=false;
  }catch(IOException|RuntimeException e){close();throw new IOException("worker failed to become ready",e);}
 }
 public boolean alive(){return ready&&!closed&&child.isAlive();}
 private static long deadline(long ms){return System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(ms);}
 private void fail(IOException e){if(failure==null)failure=e;close();}
 private void readLoop(InputStream raw) {
  try(InputStream in=new BufferedInputStream(raw)){
   ByteArrayOutputStream frame=new ByteArrayOutputStream();
   for(int v;(v=in.read())!=-1;){
    if(v==10){
     String s=frame.toString("UTF-8");frame.reset();
     if(s.startsWith(PREFIX)&&!queue.offer(s.substring(PREFIX.length()),1,TimeUnit.SECONDS))throw new IOException("frame backpressure");
    }else{if(frame.size()>=MAX_FRAME)throw new IOException("oversize frame");frame.write(v);}
   }
   if(frame.size()!=0)throw new IOException("partial frame at EOF");
   queue.offer(EOF);
  }catch(Exception e){if(!closed)fail(new IOException("worker stream",e));}
 }
 private Map<String,String> read(long until)throws IOException{
  for(;;){
   if(failure!=null)throw failure;
   if(closed)throw new IOException("closed");
   long n=until-System.nanoTime();if(n<=0)throw new IOException("deadline");
   try{
    String s=queue.poll(Math.min(n,TimeUnit.MILLISECONDS.toNanos(200)),TimeUnit.NANOSECONDS);
    if(s==null){if(!child.isAlive()&&queue.isEmpty())throw new IOException("child ended");continue;}
    if(s.equals(EOF))throw new IOException("EOF");
    return parse(s);
   }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("interrupted",e);}
  }
 }
 // Worker emits a flat object with ASCII key/value strings, booleans, numeric values.
 // Strict grammar rejects duplicate, unsupported or ambiguous fields.
 private static final Pattern FIELD=Pattern.compile("\\s*\"([a-z0-9_]+)\"\\s*:\\s*(\"[a-zA-Z0-9_]*\"|true|false|-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)\\s*");
 static Map<String,String> parse(String s)throws IOException{
  if(!s.startsWith("{")||!s.endsWith("}"))throw new IOException("object");
  Map<String,String> m=new HashMap<>();int i=1;
  while(i<s.length()-1){
   Matcher f=FIELD.matcher(s);f.region(i,s.length()-1);
   if(!f.lookingAt()||m.put(f.group(1),f.group(2))!=null)throw new IOException("field");
   i=f.end();if(i==s.length()-1)break;
   if(s.charAt(i++)!=','||i==s.length()-1)throw new IOException("separator");
  }return m;
 }
 private static void exact(Map<String,String> m,String... keys)throws IOException{if(!m.keySet().equals(new HashSet<>(Arrays.asList(keys))))throw new IOException("schema");}
 private static String str(Map<String,String> m,String k)throws IOException{String v=m.get(k);if(v==null||!v.startsWith("\""))throw new IOException("string");return v.substring(1,v.length()-1);}
 private static int number(Map<String,String> m,String k)throws IOException{try{int v=Integer.parseInt(m.get(k));if(v<0)throw new NumberFormatException();return v;}catch(RuntimeException e){throw new IOException("integer",e);}}
 private static String parseProfile(Map<String,String> r)throws IOException{
  exact(r,"kind","id","graphs","limited","wall_us","iq2_us","down_us","other_moe_us","dense_attn_us","fused_us","other_us","iq2_n","down_n","other_moe_n","dense_attn_n","fused_n","other_n","wide_mm_us","other_mm_us","flash_us","wide_mm_n","other_mm_n","flash_n");
  int graphs=number(r,"graphs");boolean limited=bool(r,"limited");
  if(graphs<1||graphs>256||(limited&&graphs!=256))throw new IOException("profile graph count");
  long wall=profileLong(r,"wall_us"),sum=0;StringBuilder b=new StringBuilder("原生算子采样 "+graphs+" 图"+(limited?"（达到采集上限，非全程）":"")+" · "+wall/1000+" ms");
  String[] names={"IQ2","IQ4/Q4","其他MoE","矩阵/注意力","融合","其他"};
  String[] keys={"iq2","down","other_moe","dense_attn","fused","other"};
  for(int i=0;i<keys.length;i++){long us=profileLong(r,keys[i]+"_us");int n=number(r,keys[i]+"_n");sum+=us;
   if(n>100000000||(n==0&&us!=0))throw new IOException("profile count");
   b.append(" · ").append(names[i]).append(" ").append(us/1000).append("ms/").append(n);
  }
  if(wall==0||sum>wall)throw new IOException("profile time bounds");
  long split=0;long splitN=0;
  String[] subNames={"宽输出矩阵","其他矩阵","Flash注意力"},subKeys={"wide_mm","other_mm","flash"};
  for(int i=0;i<3;i++){long us=profileLong(r,subKeys[i]+"_us");int c=number(r,subKeys[i]+"_n");if(c>100000000||(c==0&&us!=0))throw new IOException("matrix subdivision");split+=us;splitN+=c;b.append(" · ").append(subNames[i]).append(" ").append(us/1000).append("ms/").append(c);}
  if(split!=profileLong(r,"dense_attn_us")||splitN!=number(r,"dense_attn_n"))throw new IOException("matrix totals");
  return b.toString();
 }
 private static long profileLong(Map<String,String> m,String k)throws IOException{try{long v=Long.parseLong(m.get(k));if(v<0||v>1000000000000L)throw new NumberFormatException();return v;}catch(RuntimeException e){throw new IOException("profile integer",e);}}
 private static double decimal(Map<String,String> m,String k)throws IOException{try{double v=Double.parseDouble(m.get(k));if(!Double.isFinite(v)||v<0)throw new NumberFormatException();return v;}catch(RuntimeException e){throw new IOException("decimal",e);}}
 private static boolean bool(Map<String,String> m,String k)throws IOException{String v=m.get(k);if("true".equals(v))return true;if("false".equals(v))return false;throw new IOException("boolean");}
 private static String quote(String s)throws IOException{
  if(s==null||s.isEmpty()||s.indexOf(0)>=0)throw new IOException("text");
  ByteBuffer valid=StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).encode(CharBuffer.wrap(s));
  if(valid.remaining()>MAX_TEXT)throw new IOException("text too large");
  StringBuilder b=new StringBuilder("\"");
  for(char c:s.toCharArray()){if(c=='"'||c=='\\')b.append('\\').append(c);else if(c<32)b.append(String.format(Locale.ROOT,"\\u%04x",(int)c));else b.append(c);}
  return b.append('"').toString();
 }
 static byte[] requestBytes(long id,int tokens,List<HistoryCodec.Turn> history,String question)throws IOException{
  if(id<=0||id>Integer.MAX_VALUE||(tokens!=64&&tokens!=128&&tokens!=256)||history==null)throw new IOException("request");
  // Bound request bytes: only complete most recent pairs; actual token trim remains native.
  String q="{\"id\":"+id+",\"max_tokens\":"+tokens+",\"messages\":[";
  String tail="{\"role\":\"user\",\"content\":"+quote(question)+"}]}\n";
  String pairs="";
  for(int i=history.size()-1;i>=Math.max(0,history.size()-32);i--){
   HistoryCodec.Turn turn=history.get(i);
   if(turn.truncated)break; // Do not silently convert cutoff into normal completed history; keep only contiguous complete suffix.
   RunProfile.Thought split=RunProfile.splitThought(turn.answer);
   String stage;
   try{stage="{\"role\":\"user\",\"content\":"+quote(turn.question)+"},{\"role\":\"assistant\",\"content\":"+quote(split.answer)+"},";}
   catch(IOException e){break;}
   if((q+stage+pairs+tail).getBytes(StandardCharsets.UTF_8).length>MAX_FRAME)break;
   pairs=stage+pairs;
  }
  byte[] data=(q+pairs+tail).getBytes(StandardCharsets.UTF_8);if(data.length>MAX_FRAME)throw new IOException("request bound");
  return data;
 }
 private static final class Utf8 {
  final CharsetDecoder decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
  byte[] pending=new byte[0]; int total; final StringBuilder text=new StringBuilder();
  String add(String hex,boolean end)throws IOException{
   if((hex.length()&1)!=0||hex.length()>MAX_TEXT*2)throw new IOException("hex length");
   byte[] data=new byte[pending.length+hex.length()/2];System.arraycopy(pending,0,data,0,pending.length);
   for(int i=0;i<hex.length();i+=2){int a=Character.digit(hex.charAt(i),16),b=Character.digit(hex.charAt(i+1),16);if(a<0||b<0)throw new IOException("hex");data[pending.length+i/2]=(byte)(a*16+b);}
   total+=hex.length()/2;if(total>MAX_TEXT)throw new IOException("output limit");
   ByteBuffer bytes=ByteBuffer.wrap(data);CharBuffer chars=CharBuffer.allocate(data.length+2);
   CoderResult r=decoder.decode(bytes,chars,end);if(r.isError())r.throwException();
   if(end){if(bytes.hasRemaining())throw new IOException("split UTF8");r=decoder.flush(chars);if(r.isError())r.throwException();}
   pending=new byte[bytes.remaining()];bytes.get(pending);chars.flip();String s=chars.toString();text.append(s);return s;
  }
 }
 public synchronized Result request(List<HistoryCodec.Turn> history,String question,int tokens,long ms,Sink sink)throws IOException{
  if(!alive()||ms<=0||ms>180000||sink==null)throw new IOException("not ready");
  long id=nextId++;byte[] data=requestBytes(id,tokens,history,question);long end=deadline(ms);
  active=true;
  try{
   guard.check();out.write(data);out.flush();
   String profileSummary=null;int prompt=-1,dropped=-1,common=-1,prior=-1; Utf8 answer=new Utf8(),thought=new Utf8();
   for(;;){
    Map<String,String> r=read(end);String kind=str(r,"kind");
    if("fatal".equals(kind)||"error".equals(kind))throw new IOException("native rejected request");
    if(number(r,"id")!=id)throw new IOException("request mismatch");
    if("plan".equals(kind)){
     exact(r,"kind","id","context","prompt_tokens","dropped_pairs","prior_prompt_common","prior_prompt_tokens");
     if(prompt>=0||number(r,"context")!=context)throw new IOException("plan");
     prompt=number(r,"prompt_tokens");dropped=number(r,"dropped_pairs");common=number(r,"prior_prompt_common");prior=number(r,"prior_prompt_tokens");if(common>prompt||common>prior||prior>context)throw new IOException("prefix receipt");
     if(prompt>context-tokens-2||dropped>32)throw new IOException("context overflow");
    }else if("delta".equals(kind)){
     exact(r,"kind","id","channel","hex");if(prompt<0||profileSummary!=null)throw new IOException("missing plan or late delta");
     String ch=str(r,"channel");Utf8 u="answer".equals(ch)?answer:"thinking".equals(ch)?thought:null;
     if(u==null)throw new IOException("channel");String part=u.add(str(r,"hex"),false);if(!part.isEmpty())sink.delta(ch,part);
    }else if("profile".equals(kind)){
     if(!expectedProfile||profileSummary!=null||prompt<0)throw new IOException("unexpected profile");
     profileSummary=parseProfile(r);
    }else if("done".equals(kind)){
     exact(r,"kind","id","truncated","prompt_n","cache_n","generated_n","prefill_tps","decode_tps","draft_n","draft_accepted","flat_ops","pf_attempts","pf_hints","pf_bytes","pf_resident","pf_errors");
     if(prompt<0||expectedProfile!=(profileSummary!=null))throw new IOException("missing plan or profile");answer.add("",true);thought.add("",true);
     int gen=number(r,"generated_n"),cached=number(r,"cache_n"),eval=number(r,"prompt_n");
     int flatOps=number(r,"flat_ops");if(flatOps>100000000||(!expectedFlat&&flatOps!=0))throw new IOException("flat operation receipt");
     int pa=number(r,"pf_attempts"),ph=number(r,"pf_hints"),pr=number(r,"pf_resident"),pe=number(r,"pf_errors");long pb=profileLong(r,"pf_bytes");
     if(pa>100000000||(long)ph+pr+pe!=pa||pb>(long)ph*524288L||pb>536870912L||pb<(long)ph*4096L||(ph==0&&pb!=0)||(!expectedPrefetch&&(pa!=0||pb!=0)))throw new IOException("prefetch receipt");
     String pf=expectedPrefetch?"已选择专家预读：合法检查 "+pa+" · 已建议 "+ph+" · "+pb+" bytes（非实际读取） · 已驻留 "+pr+" · 失败 "+pe+(pb==536870912L?" · 本轮预算已满":""):null;
     if(answer.text.length()==0||gen>tokens||cached>context||eval>context||number(r,"draft_accepted")>number(r,"draft_n"))throw new IOException("invalid receipt");
     return new Result(answer.text.toString(),thought.text.toString(),eval,cached,gen,dropped,common,prior,prompt,number(r,"draft_n"),number(r,"draft_accepted"),bool(r,"truncated"),decimal(r,"prefill_tps"),decimal(r,"decode_tps"),profileSummary,flatOps,pf);
    }else throw new IOException("unknown kind");
   }
  }catch(IOException|RuntimeException e){close();throw new IOException("request stopped; session discarded",e);}
  finally{idleSince=System.nanoTime();active=false;}
 }
 @Override public void close(){
  closed=true;ready=false;watchdog.shutdownNow();
  // Destroy first: a full input pipe must not delay cancellation on out.close().
  child.destroyForcibly();try{out.close();}catch(IOException ignored){}
 }
 public boolean awaitStopped(long ms)throws InterruptedException{return child.waitFor(ms,TimeUnit.MILLISECONDS);}
}
