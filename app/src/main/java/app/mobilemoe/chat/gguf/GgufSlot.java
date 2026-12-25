package app.mobilemoe.chat.gguf;
import java.io.*;
import java.security.*;
import java.util.Locale;
import java.util.function.*;

/** Pure Java local slot receipt and bounded copy primitives. No network or model execution. */
public final class GgufSlot {
 public static final long MAX_BYTES=16L*1024*1024*1024, MIN_BYTES=4L*1024*1024*1024,RESERVE=5L*1024*1024*1024;
 public static final int MAX_SLOTS=16;
 public final String sha,runnerSha;
 public final long bytes,mtime,context;
 public final boolean exactExperiments,expectedHashMatched;
 public GgufSlot(String sha,long bytes,long mtime,long context,boolean exact,boolean expected,String runner){
  if(!validSha(sha)||bytes<MIN_BYTES||bytes>MAX_BYTES||mtime<=0||context<2048||context>1048576L||runner==null||(!runner.isEmpty()&&!validSha(runner)))throw new IllegalArgumentException("slot");
  this.sha=sha;this.bytes=bytes;this.mtime=mtime;this.context=context;this.exactExperiments=exact;this.expectedHashMatched=expected;this.runnerSha=runner;
 }
 public static boolean validSha(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
 public static String normalizedExpected(String s){String x=s==null?"":s.trim().toLowerCase(Locale.ROOT);if(!x.isEmpty()&&!validSha(x))throw new IllegalArgumentException("expected SHA-256");return x;}
 public String encode(){return "1|"+sha+"|"+bytes+"|"+mtime+"|"+context+"|"+(exactExperiments?1:0)+"|"+(expectedHashMatched?1:0)+"|"+runnerSha;}
 public static GgufSlot decode(String s){
  if(s==null||s.length()>256)return null;
  try{String[] x=s.split("\\|",-1);if(x.length!=8||!x[0].equals("1")||!(x[5].equals("0")||x[5].equals("1"))||!(x[6].equals("0")||x[6].equals("1")))return null;
   return new GgufSlot(x[1],Long.parseLong(x[2]),Long.parseLong(x[3]),Long.parseLong(x[4]),x[5].equals("1"),x[6].equals("1"),x[7]);
  }catch(RuntimeException e){return null;}
 }
 public boolean readyFor(String runner){return validSha(runner)&&runner.equals(runnerSha);}
 public GgufSlot afterSmoke(String runner){if(!validSha(runner))throw new IllegalArgumentException("runner");return new GgufSlot(sha,bytes,mtime,context,exactExperiments,expectedHashMatched,runner);}
 public GgufSlot clearSmoke(){return new GgufSlot(sha,bytes,mtime,context,exactExperiments,expectedHashMatched,"");}
 public static final class CopyResult{public final long bytes;public final String sha;CopyResult(long b,String s){bytes=b;sha=s;}}
 static String hex(byte[] data){StringBuilder s=new StringBuilder();for(byte b:data)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
 /** Stream only user-selected input into caller-owned stage; no destination publish. */
 static CopyResult copyBounded(InputStream in,OutputStream out,long cap,String expected,BooleanSupplier cancel,LongSupplier usable,long reserve,LongConsumer progress)throws IOException{
  if(cap<=0||reserve<0)throw new IOException("copy contract");String want=normalizedExpected(expected);
  try{
   MessageDigest d=MessageDigest.getInstance("SHA-256");byte[] buf=new byte[1024*1024];long total=0,last=0;
   while(true){if(cancel.getAsBoolean())throw new InterruptedIOException("cancel");
    if(usable.getAsLong()<reserve)throw new IOException("disk reserve");
    int n=in.read(buf);if(n<0)break;if(n==0)throw new IOException("stalled stream");
    if(total>cap-n||usable.getAsLong()<reserve+n)throw new IOException("size/disk bound");
    out.write(buf,0,n);d.update(buf,0,n);total+=n;
    if(total-last>=64L*1024*1024){progress.accept(total);last=total;}
   }
   if(cancel.getAsBoolean())throw new InterruptedIOException("cancel");
   String sha=hex(d.digest());if(!want.isEmpty()&&!want.equals(sha))throw new IOException("SHA-256 mismatch");
   if(total==0||usable.getAsLong()<reserve)throw new IOException("empty/disk reserve");progress.accept(total);return new CopyResult(total,sha);
  }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
 }
 public static CopyResult copyToStage(InputStream in,File stage,String expected,BooleanSupplier cancel,LongSupplier usable,LongConsumer progress)throws IOException{
  CopyResult copied;try(FileOutputStream out=new FileOutputStream(stage)){copied=copyBounded(in,out,MAX_BYTES,expected,cancel,usable,RESERVE,progress);out.getFD().sync();}
  if(copied.bytes<MIN_BYTES)throw new IOException("file too small for 26B candidate");return copied;
 }
 public static boolean smokeAccepted(String answer,String thinking,int generated,boolean truncated){return answer!=null&&answer.trim().equals("1")&&(thinking==null||thinking.trim().isEmpty())&&generated>0&&generated<=64&&!truncated;}
}
