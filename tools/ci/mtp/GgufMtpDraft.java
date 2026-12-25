package app.mobilemoe.chat.gguf;
import java.io.*;
import java.security.*;
import java.util.function.BooleanSupplier;
/** Strict single official Q8_0 draft admission. Exact audited header and entire file fingerprint.
 * No network, no weights included, does not alter original model or core inference. */
public final class GgufMtpDraft {
 public static final long BYTES=461766784L, HEADER=15767552L;
 public static final String SHA="ea4f772ffb70e02127c5f142f9ed9af97add7ca0f2bcc7b277244a9771b436bd", HEAD_SHA="23b6e86fbfa8a1e29e7d58977a4f857b6acc2a06634b547775164d9e489fae1c";
 public static final String TARGET="7fe9129eebedf4b3af8312c13f85b6734938915f60dfd633b1ff52355cf9f613";
 private static final long GIB=1024L*1024*1024;
 public static boolean launchEligible(String target,int ctx,long available,boolean cool,boolean otherExperiments){return TARGET.equals(target)&&ctx==512&&available>=4L*GIB&&cool&&!otherExperiments;}
 public static void verify(InputStream in, BooleanSupplier cancel)throws IOException {verifyPinned(in,BYTES,HEADER,SHA,HEAD_SHA,cancel);}
 // Package-private fixture path only; public admission always fixes real known SHA+length.
 static void verifyPinned(InputStream in,long size,long head,String full,String header,BooleanSupplier cancel)throws IOException{
  if(in==null||cancel==null||size<=0||head<=0||head>size||full==null||header==null)throw new IOException("contract");
  try{MessageDigest all=MessageDigest.getInstance("SHA-256"),hdr=MessageDigest.getInstance("SHA-256");byte[] buf=new byte[64*1024];long pos=0;
   while(pos<size){if(cancel.getAsBoolean())throw new InterruptedIOException("cancel");int n=in.read(buf,0,(int)Math.min(buf.length,size-pos));if(n<=0)throw new EOFException("short/stalled draft");all.update(buf,0,n);if(pos<head){int k=(int)Math.min(n,head-pos);hdr.update(buf,0,k);}pos+=n;}
   if(cancel.getAsBoolean())throw new InterruptedIOException("cancel");if(in.read()!=-1)throw new IOException("overlong draft");
   if(!hex(hdr.digest()).equals(header)||!hex(all.digest()).equals(full))throw new IOException("draft digest mismatch");
  }catch(NoSuchAlgorithmException e){throw new IOException(e);}
 }
 static String hex(byte[] bytes){StringBuilder s=new StringBuilder(64);for(byte b:bytes){s.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));}return s.toString();}
 private GgufMtpDraft(){}
}
