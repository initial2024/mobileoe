package app.mobilemoe.chat.gguf;
import java.util.*;
/** Actual b9590 fixed options. Context remains 512 until native multi-turn token gate. */
public final class RunProfile {
 public final int threads,tokens,batch,microbatch;public final boolean thinking,lookup,fused,profiling,flat,prefetch;
 public RunProfile(int threads,int tokens,boolean thinking,boolean prefillLarge){this(threads,tokens,thinking,prefillLarge,false);}
 public RunProfile(int threads,int tokens,boolean thinking,boolean prefillLarge,boolean lookup){this(threads,tokens,thinking,prefillLarge,lookup,false);}
 public RunProfile(int threads,int tokens,boolean thinking,boolean prefillLarge,boolean lookup,boolean fused){this(threads,tokens,thinking,prefillLarge,lookup,fused,false);}
 public RunProfile(int threads,int tokens,boolean thinking,boolean prefillLarge,boolean lookup,boolean fused,boolean profiling){this(threads,tokens,thinking,prefillLarge,lookup,fused,profiling,false);}
 public RunProfile(int threads,int tokens,boolean thinking,boolean prefillLarge,boolean lookup,boolean fused,boolean profiling,boolean flat){this(threads,tokens,thinking,prefillLarge,lookup,fused,profiling,flat,false);}
 public RunProfile(int threads,int tokens,boolean thinking,boolean prefillLarge,boolean lookup,boolean fused,boolean profiling,boolean flat,boolean prefetch){
  if(threads!=4&&threads!=6&&threads!=8)throw new IllegalArgumentException("threads");
  if(tokens!=64&&tokens!=128&&tokens!=256)throw new IllegalArgumentException("token cap");
  this.threads=threads;this.tokens=tokens;this.thinking=thinking;this.lookup=lookup;this.fused=fused;this.profiling=profiling;this.flat=flat;this.prefetch=prefetch;if((lookup&&fused)||(flat&&(lookup||fused))||(prefetch&&(lookup||fused||flat)))throw new IllegalArgumentException("isolate experiments");batch=prefillLarge?32:16;microbatch=prefillLarge?16:8;
 }
 public static boolean contextAllowed(int c){return c==512||c==1024||c==2048||c==4096||c==8192;}
 public List<String> speculativeArgs(){return lookup?Arrays.asList("--spec-type","ngram-simple","--spec-ngram-simple-size-n","3","--spec-ngram-simple-size-m","3","--spec-ngram-simple-min-hits","2"):Collections.emptyList();}
 public List<String> args(){
  List<String> a=new ArrayList<>(Arrays.asList("-c","512","--no-context-shift","-b",Integer.toString(batch),"-ub",Integer.toString(microbatch),
   "-t",Integer.toString(threads),"-tb","4","--reasoning",thinking?"on":"off","-n",Integer.toString(tokens)));
  if(thinking){a.add("--reasoning-budget");a.add(Integer.toString(tokens/2));}
  return a;
 }
 public static final class Thought {
  public final String thought,answer;public final boolean thinking,ended;
  Thought(String thought,String answer,boolean thinking,boolean ended){this.thought=thought;this.answer=answer;this.thinking=thinking;this.ended=ended;}
 }
 public static Thought splitThought(String text){
  final String start="[Start thinking]",end="[End thinking]";
  // Only recognize leading native CLI marker; do not reinterpret arbitrary later Markdown text.
  int first=text.indexOf(start);
  if(first<0||!text.substring(0,first).trim().isEmpty())return new Thought("",text,false,true);
  int a=first+start.length(),last=text.indexOf(end,a);
  if(last<0)return new Thought(text.substring(a).trim(),"",true,false);
  return new Thought(text.substring(a,last).trim(),text.substring(last+end.length()).trim(),true,true);
 }
}
