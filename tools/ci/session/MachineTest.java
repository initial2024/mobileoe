package app.mobilemoe.chat.gguf;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
public class MachineTest {
 static int count;
 static void check(boolean b){if(!b)throw new AssertionError("assert "+count);count++;}
 static void reject(Throwing f)throws Exception{try{f.run();throw new AssertionError("expected rejection");}catch(IOException expected){count++;}}
 interface Throwing{void run()throws Exception;}
 static Process process(String mode)throws IOException{return new ProcessBuilder("python3","fixture.py",mode).start();}
 public static void main(String[] args)throws Exception{
  String question="中文 \"quoted\" \\";
  List<HistoryCodec.Turn> h=new ArrayList<>();
  try(MachineTransport t=new MachineTransport(process("ok"),512,()->{},3000)){
   StringBuilder answer=new StringBuilder(),thinking=new StringBuilder();
   MachineTransport.Result a=t.request(h,question,64,3000,(c,s)->{if(c.equals("answer"))answer.append(s);else thinking.append(s);});
   check(a.answer.equals("你好"));check(a.thinking.equals("思"));check(answer.toString().equals(a.answer));check(thinking.toString().equals(a.thinking));
   check(a.cache==0&&a.prompt==22&&a.generated==2&&!a.truncated);check(t.alive());
   h.add(new HistoryCodec.Turn(question,"[Start thinking]\n私密思考\n[End thinking]\n你好"));
   MachineTransport.Result b=t.request(h,question,64,3000,(c,s)->{});
   check(b.cache==18&&b.prompt==4&&b.answer.equals(a.answer));check(b.priorCommon==18&&b.priorTokens==22&&b.totalPrompt==22);check(b.draft==3&&b.accepted==2);
   check(new RunProfile(6,128,false,false,true).speculativeArgs().equals(Arrays.asList("--spec-type","ngram-simple","--spec-ngram-simple-size-n","3","--spec-ngram-simple-size-m","3","--spec-ngram-simple-min-hits","2")));
   check(new RunProfile(6,128,false,false).speculativeArgs().isEmpty());
   check(!new RunProfile(6,128,false,false).fused);
   check(new RunProfile(6,128,false,false,false,true).fused);
   check(RunProfile.contextAllowed(4096)&&RunProfile.contextAllowed(8192)&&!RunProfile.contextAllowed(100000));check(t.alive());
   byte[] frame=MachineTransport.requestBytes(9,64,h,question);String text=new String(frame,StandardCharsets.UTF_8);
   check(!text.contains("私密思考"));check(text.contains("你好"));check(text.contains("\\\"quoted\\\""));
  }
  try(MachineTransport t=new MachineTransport(process("fused"),512,()->{},3000,true)){check(t.alive());}
  reject(()->new MachineTransport(process("ok"),512,()->{},3000,true));
  check(!new RunProfile(6,128,false,false).profiling);
  check(new RunProfile(6,128,false,false,false,true,true).profiling);
  try(MachineTransport t=new MachineTransport(process("profileok"),512,()->{},3000,false,true)){
   MachineTransport.Result first=t.request(Collections.emptyList(),question,64,3000,(c,v)->{});
   check(first.profileSummary.contains("IQ2 3ms/2"));check(first.profileSummary.contains("2 图"));check(first.profileSummary.contains("宽输出矩阵 1ms/1"));check(t.alive());
  }
  try(MachineTransport t=new MachineTransport(process("profilelimited"),512,()->{},3000,false,true)){
   check(t.request(Collections.emptyList(),question,64,3000,(c,v)->{}).profileSummary.contains("非全程"));
  }
  reject(()->new MachineTransport(process("ok"),512,()->{},3000,false,true));
  reject(()->new MachineTransport(process("profileok"),512,()->{},3000,false,false));
  for(String mode:Arrays.asList("profilemissing","profilebad")){
   try(MachineTransport t=new MachineTransport(process(mode),512,()->{},3000,false,true)){
    reject(()->t.request(Collections.emptyList(),question,64,3000,(c,v)->{}));check(t.awaitStopped(3000));
   }
  }
  check(!new RunProfile(6,128,false,false).flat);
  check(new RunProfile(6,128,false,false,false,false,true,true).flat);
  try{new RunProfile(6,128,false,false,true,false,false,true);throw new AssertionError("flat+lookup accepted");}catch(IllegalArgumentException expected){count++;}
  try{new RunProfile(6,128,false,false,false,true,false,true);throw new AssertionError("flat+fusion accepted");}catch(IllegalArgumentException expected){count++;}
  for(String mode:Arrays.asList("flatactive","flatfallback")){
   try(MachineTransport t=new MachineTransport(process(mode),512,()->{},3000,false,false,true)){
    check(t.request(Collections.emptyList(),question,64,3000,(c,v)->{}).flatOps==(mode.equals("flatactive")?5:0));check(t.alive());
   }
  }
  reject(()->new MachineTransport(process("ok"),512,()->{},3000,false,false,true));
  try(MachineTransport t=new MachineTransport(process("wrongflat"),512,()->{},3000)){
   reject(()->t.request(Collections.emptyList(),question,64,3000,(c,v)->{}));check(t.awaitStopped(3000));
  }
  check(!new RunProfile(6,128,false,false).prefetch);
  check(new RunProfile(6,128,false,false,false,false,true,false,true).prefetch);
  try{new RunProfile(6,128,false,false,false,false,false,true,true);throw new AssertionError("flat+prefetch accepted");}catch(IllegalArgumentException expected){count++;}
  try(MachineTransport t=new MachineTransport(process("prefetchok"),512,()->{},3000,false,false,false,true)){
   MachineTransport.Result out=t.request(Collections.emptyList(),question,64,3000,(c,v)->{});
   check(out.prefetchSummary.contains("65536 bytes"));check(out.prefetchSummary.contains("非实际读取"));check(t.alive());
  }
  reject(()->new MachineTransport(process("ok"),512,()->{},3000,false,false,false,true));
  try(MachineTransport t=new MachineTransport(process("prefetchbad"),512,()->{},3000,false,false,false,true)){
   reject(()->t.request(Collections.emptyList(),question,64,3000,(c,v)->{}));check(t.awaitStopped(3000));
  }
  for(String mode:Arrays.asList("wrong","invalid")){
   try(MachineTransport t=new MachineTransport(process(mode),512,()->{},3000)){
    reject(()->t.request(Collections.emptyList(),question,64,3000,(c,s)->{}));
    check(!t.alive());check(t.awaitStopped(3000));
   }
  }
  try(MachineTransport t=new MachineTransport(process("sleep"),512,()->{},3000)){
   reject(()->t.request(Collections.emptyList(),question,64,250,(c,s)->{}));check(t.awaitStopped(3000));
  }
  final java.util.concurrent.atomic.AtomicBoolean stop=new java.util.concurrent.atomic.AtomicBoolean();
  try(MachineTransport t=new MachineTransport(process("sleep"),512,()->{if(stop.get())throw new IOException("thermal test");},3000)){
   stop.set(true);reject(()->t.request(Collections.emptyList(),question,64,3000,(c,s)->{}));check(t.awaitStopped(3000));
  }
  reject(()->MachineTransport.parse("{\"id\":1,\"id\":2}"));
  reject(()->MachineTransport.parse("{\"id\":1,}"));
  reject(()->MachineTransport.parse("{\"id\":NaN}"));
  reject(()->MachineTransport.requestBytes(1,64,Collections.emptyList(),"\ud800"));
  for(int i=0;i<65;i++)h.add(new HistoryCodec.Turn("x".repeat(8192),"y".repeat(8192)));
  check(MachineTransport.requestBytes(1,64,h,question).length<=65536);
  System.out.println("PASS "+count+" assertions; actual child process pipe; synthetic worker only");
 }
}
