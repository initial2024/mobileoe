package app.mobilemoe.chat.gguf;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Header/table preflight for local, single-file Gemma4 26B variants. Not a model loader or trust proof. */
public final class GgufCompatibility {
 static final long MAX_FILE=16L*1024*1024*1024,MAX_HEADER=256L*1024*1024;
 static final int MAX_KV=8192,MAX_TENSORS=8192,MAX_ARRAY=1_000_000,MAX_STRING=1_048_576;
 // ggml_type enum and ggml-common.h pinned b9590 static_assert block geometries; removed types rejected.
 private static final int[][] GEOMETRY={
  {1,4},{1,2},{32,18},{32,20},null,null,{32,22},{32,24},{32,34},{32,36},
  {256,84},{256,110},{256,144},{256,176},{256,210},{256,292},
  {256,66},{256,74},{256,98},{256,50},{32,18},{256,110},{256,82},{256,136},
  {1,1},{1,2},{1,4},{1,8},{1,8},{256,56},{1,2},null,null,null,{256,54},{256,66},null,null,null,{32,17},{64,36},{128,18}
 };
 public static final class Report {
  public final long bytes,headerBytes,vocab,context;public final int tensors,combinedLayers,separateLayers;
  public final Set<Integer> quantTypes; public final boolean exactExperimentalShapesAndTypes;
  Report(long b,long h,long v,long c,int t,int combined,int separate,Set<Integer>q,boolean ex){bytes=b;headerBytes=h;vocab=v;context=c;tensors=t;combinedLayers=combined;separateLayers=separate;quantTypes=Collections.unmodifiableSet(new TreeSet<>(q));exactExperimentalShapesAndTypes=ex;}
 }
 private static final class R {
  final InputStream in; final long fileLength;long pos;
  R(InputStream in,long len){this.in=in;fileLength=len;}
  void bound(long n)throws IOException{if(n<0||pos>Math.min(fileLength,MAX_HEADER)-n)throw bad("header bound");}
  int u8()throws IOException{bound(1);int v=in.read();if(v<0)throw bad("truncated");pos++;return v;}
  long u32()throws IOException{return (long)u8()|(long)u8()<<8|(long)u8()<<16|(long)u8()<<24;}
  long u64()throws IOException{long lo=u32(),hi=u32();if(hi>0x7fffffffL)throw bad("unsigned range");return lo|hi<<32;}
  byte[] bytes(int n)throws IOException{bound(n);byte[]v=new byte[n];for(int at=0;at<n;){int k=in.read(v,at,n-at);if(k<=0)throw bad("truncated");at+=k;pos+=k;}return v;}
  void skip(long n)throws IOException{bound(n);while(n>0){long k=in.skip(n);if(k<=0){u8();n--;}else {pos+=k;n-=k;}}}
  long stringLength()throws IOException{long n=u64();if(n>MAX_STRING)throw bad("string bound");return n;}
  String text(int limit)throws IOException{long n=stringLength();if(n>limit)throw bad("text bound");try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes((int)n))).toString();}catch(CharacterCodingException e){throw bad("UTF8");}}
  void skipString()throws IOException{skip(stringLength());}
 }
 private static IOException bad(String s){return new IOException("GGUF preflight: "+s);}
 private static long mul(long a,long b)throws IOException{try{return Math.multiplyExact(a,b);}catch(ArithmeticException e){throw bad("size overflow");}}
 private static long add(long a,long b)throws IOException{try{return Math.addExact(a,b);}catch(ArithmeticException e){throw bad("size overflow");}}
 private static long align(long n,long a)throws IOException{return add(n,a-1)&-a;}
 private static int scalarBytes(int t)throws IOException{
  switch(t){case 0:case 1:case 7:return 1;case 2:case 3:return 2;case 4:case 5:case 6:return 4;case 10:case 11:case 12:return 8;default:throw bad("unknown scalar type");}
 }
 private static void discardScalar(R r,int t)throws IOException{if(t==8)r.skipString();else r.skip(scalarBytes(t));}
 private static long number(R r,int t)throws IOException{if(t==0)return r.u8();if(t==2)return r.u8()|(long)r.u8()<<8;if(t==4)return r.u32();if(t==10)return r.u64();throw bad("integer field type");}
 private static final class T {final long[] d;final int type;final long off,size;T(long[] d,int t,long o,long s){this.d=d;type=t;off=o;size=s;}}
 private static boolean shape(T t,long... d){return t!=null&&Arrays.equals(t.d,d);}
 private static final Set<String> NUMS=new HashSet<>(Arrays.asList("general.alignment","split.count","split.no","gemma4.block_count","gemma4.embedding_length","gemma4.expert_count","gemma4.expert_used_count","gemma4.expert_feed_forward_length","gemma4.context_length","gemma4.attention.sliding_window"));
 private static void require(Map<String,Long> m,String k,long v)throws IOException{if(!Objects.equals(m.get(k),v))throw bad("incompatible "+k);}
 public static Report inspect(InputStream in,long fileLength)throws IOException{
  if(in==null||fileLength<4L*1024*1024*1024||fileLength>MAX_FILE)throw bad("file size outside research admission");
  R r=new R(in,fileLength);if(r.u8()!='G'||r.u8()!='G'||r.u8()!='U'||r.u8()!='F'||r.u32()!=3)throw bad("version");
  long nt=r.u64(),nk=r.u64();if(nt<1||nt>MAX_TENSORS||nk<1||nk>MAX_KV)throw bad("table count");
  Set<String> keys=new HashSet<>();Map<String,Long> nums=new HashMap<>();String arch=null,tok=null;long vocab=0;boolean template=false;
  for(int i=0;i<nk;i++){
   String key=r.text(256);if(key.isEmpty()||!keys.add(key))throw bad("duplicate metadata key");
   long raw=r.u32();if(raw>12)throw bad("unknown metadata type");int type=(int)raw;
   if(NUMS.contains(key)){nums.put(key,number(r,type));continue;}
   if(key.equals("general.architecture")||key.equals("tokenizer.ggml.model")){
    if(type!=8)throw bad("architecture/tokenizer type");String val=r.text(64);
    if(key.equals("general.architecture"))arch=val;else tok=val;continue;
   }
   if(key.equals("tokenizer.chat_template")||key.equals("tokenizer.chat_template.default")){
    if(type!=8)throw bad("template type");long n=r.stringLength();if(n>0)template=true;r.skip(n);continue;
   }
   if(type==9){
    long rawElem=r.u32(),count=r.u64();if(rawElem>12||rawElem==9||count>MAX_ARRAY)throw bad("array bounds/type");int elem=(int)rawElem;
    if(key.equals("tokenizer.ggml.tokens")){if(elem!=8||count<100000||count>400000)throw bad("token count");vocab=count;}
    if(elem==8){for(long c=0;c<count;c++)r.skipString();}else r.skip(mul(count,scalarBytes(elem)));
   }else {if(key.equals("tokenizer.ggml.tokens"))throw bad("token table type");discardScalar(r,type);}
  }
  if(!"gemma4".equals(arch)||!"gemma4".equals(tok)||!template||vocab==0)throw bad("architecture/tokenizer/template");
  require(nums,"gemma4.block_count",30);require(nums,"gemma4.embedding_length",2816);require(nums,"gemma4.expert_count",128);
  require(nums,"gemma4.expert_used_count",8);require(nums,"gemma4.expert_feed_forward_length",704);
  if(nums.containsKey("gemma4.attention.sliding_window"))require(nums,"gemma4.attention.sliding_window",1024);
  long ctx=nums.getOrDefault("gemma4.context_length",0L);if(ctx<2048||ctx>1_048_576L)throw bad("context");
  if(nums.getOrDefault("split.count",1L)!=1L||nums.getOrDefault("split.no",0L)!=0L)throw bad("single GGUF only");
  long alignment=nums.getOrDefault("general.alignment",32L);if(alignment<8||alignment>4096||(alignment&(alignment-1))!=0)throw bad("alignment");
  Map<String,T> tensors=new HashMap<>();List<T> ranges=new ArrayList<>();Set<Integer>types=new TreeSet<>();
  for(int i=0;i<nt;i++){
   String name=r.text(256);long rank=r.u32();if(name.isEmpty()||rank<1||rank>4||tensors.containsKey(name))throw bad("tensor rank/name");
   long[] d=new long[(int)rank];for(int k=0;k<rank;k++){d[k]=r.u64();if(d[k]<1||d[k]>Integer.MAX_VALUE)throw bad("tensor dimension");}
   long rt=r.u32();if(rt>=GEOMETRY.length||GEOMETRY[(int)rt]==null)throw bad("unsupported quant type");int t=(int)rt;
   int[] g=GEOMETRY[t];if(d[0]%g[0]!=0)throw bad("quant block alignment");
   long size=mul(d[0]/g[0],g[1]);for(int k=1;k<d.length;k++)size=mul(size,d[k]);
   long off=r.u64();if(off%alignment!=0)throw bad("tensor offset alignment");
   T x=new T(d,t,off,size);tensors.put(name,x);ranges.add(x);types.add(t);
  }
  long data=align(r.pos,alignment);ranges.sort(Comparator.comparingLong(x->x.off));long prev=0;
  for(T x:ranges){if(x.off<prev)throw bad("tensor overlap");prev=add(x.off,x.size);if(add(data,prev)>fileLength)throw bad("truncated tensor extent");}
  if(!shape(tensors.get("token_embd.weight"),2816,vocab))throw bad("vocab embedding");
  int combined=0,separate=0;boolean experimental=true;
  for(int i=0;i<30;i++){
   String k="blk."+i+".ffn_";T gu=tensors.get(k+"gate_up_exps.weight"),g=tensors.get(k+"gate_exps.weight"),u=tensors.get(k+"up_exps.weight"),d=tensors.get(k+"down_exps.weight");
   if(!shape(d,704,2816,128))throw bad("expert down shape");
   if(gu!=null){if(!shape(gu,2816,1408,128)||g!=null||u!=null)throw bad("combined expert shape");combined++;experimental&=gu.type==16;}
   else {if(!shape(g,2816,704,128)||!shape(u,2816,704,128))throw bad("separate expert shape");separate++;experimental=false;}
   experimental&=(d.type==2||d.type==20);
  }
  return new Report(fileLength,data,vocab,ctx,(int)nt,combined,separate,types,experimental);
 }
 private GgufCompatibility(){}
}
