package app.mobilemoe.chat.gguf;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
public final class LocalAdmissionTest {
 static int pass;
 static void check(boolean b){if(!b)throw new AssertionError("test "+pass);pass++;}
 interface F{void run()throws Exception;}
 static void reject(F f)throws Exception{try{f.run();throw new AssertionError("expected rejection");}catch(IOException expected){pass++;}}
 static void u32(ByteArrayOutputStream b,long v){for(int i=0;i<4;i++)b.write((int)(v>>(8*i))&255);}
 static void u64(ByteArrayOutputStream b,long v){for(int i=0;i<8;i++)b.write((int)(v>>(8*i))&255);}
 static void text(ByteArrayOutputStream b,String s){byte[] a=s.getBytes(StandardCharsets.UTF_8);u64(b,a.length);b.writeBytes(a);}
 static void num(ByteArrayOutputStream b,String k,long n){text(b,k);u32(b,4);u32(b,n);}
 static void str(ByteArrayOutputStream b,String k,String s){text(b,k);u32(b,8);text(b,s);}
 static long align(long n){return (n+31)&-32;}
 static class Fixture{final byte[] header;final long size;Fixture(byte[] h,long s){header=h;size=s;}}
 static long tensor(ByteArrayOutputStream b,String name,int type,long offset,long bytes,long... dims){text(b,name);u32(b,dims.length);for(long d:dims)u64(b,d);u32(b,type);u64(b,offset);return align(offset+bytes);}
 static Fixture fixture(String mode,boolean separate){
  ByteArrayOutputStream b=new ByteArrayOutputStream();b.writeBytes(new byte[]{'G','G','U','F'});u32(b,mode.equals("v2")?2:3);
  u64(b,separate?91:61);u64(b,13+(mode.equals("duplicate")?1:0));
  str(b,"general.architecture",mode.equals("wrongarch")?"llama":"gemma4");str(b,"tokenizer.ggml.model","gemma4");str(b,"tokenizer.chat_template","synthetic template");
  num(b,"general.alignment",mode.equals("badalign")?17:32);text(b,"split.count");u32(b,2);b.write(mode.equals("split")?2:1);b.write(0);
  num(b,"gemma4.block_count",30);num(b,"gemma4.embedding_length",2816);num(b,"gemma4.expert_count",mode.equals("experts")?64:128);num(b,"gemma4.expert_used_count",8);num(b,"gemma4.expert_feed_forward_length",704);num(b,"gemma4.context_length",131072);num(b,"gemma4.attention.sliding_window",1024);
  text(b,"tokenizer.ggml.tokens");u32(b,9);u32(b,8);u64(b,100000);for(int i=0;i<100000;i++)u64(b,0);
  if(mode.equals("duplicate"))num(b,"gemma4.block_count",30);
  long off=0;off=tensor(b,"token_embd.weight",8,off,2816L/32*34*100000,2816,100000);
  for(int i=0;i<30;i++){
   String k="blk."+i+".ffn_";
   if(separate){
    off=tensor(b,k+"gate_exps.weight",16,off,2816L/256*66*704*128,2816,704,128);
    off=tensor(b,k+"up_exps.weight",16,off,2816L/256*66*704*128,2816,704,128);
   }else{
    long addr=(i==0&&mode.equals("overlap"))?0:off;
    int type=mode.equals("badtype")&&i==0?4:16;
    long dim=(mode.equals("badblock")&&i==0)?2815:2816;
    off=tensor(b,k+"gate_up_exps.weight",type,addr,2816L/256*66*1408*128,dim,1408,128);
   }
   off=tensor(b,k+"down_exps.weight",20,off,704L/32*18*2816*128,704,(mode.equals("badshape")&&i==0)?2815:2816,128);
  }
  return new Fixture(b.toByteArray(),align(b.size())+off);
 }
 static GgufCompatibility.Report read(Fixture f)throws IOException{return GgufCompatibility.inspect(new ByteArrayInputStream(f.header),f.size);}
 public static void main(String[] args)throws Exception{
  Fixture a=fixture("",false);GgufCompatibility.Report ra=read(a);check(ra.combinedLayers==30&&ra.separateLayers==0&&ra.exactExperimentalShapesAndTypes&&ra.vocab==100000);
  Fixture b=fixture("",true);GgufCompatibility.Report rb=read(b);check(rb.separateLayers==30&&rb.combinedLayers==0&&!rb.exactExperimentalShapesAndTypes);
  for(String mode:Arrays.asList("v2","wrongarch","badalign","split","experts","duplicate","overlap","badtype","badblock","badshape"))reject(()->read(fixture(mode,false)));
  reject(()->GgufCompatibility.inspect(new ByteArrayInputStream(a.header),a.size-4096));
  reject(()->GgufCompatibility.inspect(new ByteArrayInputStream(Arrays.copyOf(a.header,50)),a.size));
  reject(()->GgufCompatibility.inspect(new ByteArrayInputStream(a.header),17L*1024*1024*1024));
  check(a.header.length<2_000_000&&b.header.length<2_000_000); // no actual weights allocated
  String s=GgufLocalSettings.validated(4,4096,256,true,true,true,8192).encode();
  GgufLocalSettings x=GgufLocalSettings.decode(s,true,8192);check(x.threads==4&&x.context==4096&&x.output==256&&x.thinking&&x.prefillLarge);
  x=GgufLocalSettings.decode(s,false,8192);check(x.context==512&&x.output==128);
  x=GgufLocalSettings.decode(s,true,2048);check(x.context==512&&x.output==256);
  x=GgufLocalSettings.decode("1,99,999999,900,0,0",true,8192);check(x.threads==6&&x.context==512&&x.output==128);
  x=GgufLocalSettings.decode("999,4,512,64,1,1",true,8192);check(x.threads==6&&!x.thinking&&!x.prefillLarge);
  String k1=GgufLocalSettings.key("a".repeat(64)),k2=GgufLocalSettings.key("b".repeat(64));check(!k1.equals(k2));
  try{GgufLocalSettings.key("../unsafe");throw new AssertionError("key accepted");}catch(IllegalArgumentException expected){pass++;}
  System.out.println("PASS "+pass+" synthetic metadata and setting bounds; no weight payload, no native loader/model execution");
 }
}
