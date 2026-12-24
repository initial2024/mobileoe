package app.mobilemoe.chat.gguf;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.function.*;
import java.util.regex.*;
/** Pure Java, independent of Android. Exact known model and CLI source-specific parser. */
public final class GgufCore {
 public static final long MODEL_BYTES=9299295808L, DISK_RESERVE=5L*1024*1024*1024;
 public static final String MODEL_SHA="7fe9129eebedf4b3af8312c13f85b6734938915f60dfd633b1ff52355cf9f613";
 public static final String MODEL_NAME="gemma-4-26b-iq2-xxs.gguf";
 private static final byte[] HEADER={'G','G','U','F',3,0,0,0};
 public static String safePrompt(String p){
  p=p.trim();
  if(p.isEmpty()||p.getBytes(StandardCharsets.UTF_8).length>256||p.startsWith("/")||p.indexOf('\u0000')>=0||p.indexOf('\r')>=0||p.indexOf('\n')>=0)throw new IllegalArgumentException("仅支持单段、最多256 UTF-8字节的普通问题");
  for(int i=0;i<p.length();i++)if(Character.isISOControl(p.charAt(i)))throw new IllegalArgumentException("控制字符");
  return p;
 }
 public static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return s.toString();}
 static void verifyCopy(InputStream in,OutputStream out,long expected,String digest,BooleanSupplier cancelled,LongConsumer progress)throws IOException{
  if(expected<HEADER.length||!digest.matches("[0-9a-f]{64}"))throw new IOException("invalid contract");
  try{
   MessageDigest sha=MessageDigest.getInstance("SHA-256");
   byte[] buf=new byte[1024*1024];long total=0;
   while(total<expected){
    if(cancelled.getAsBoolean())throw new InterruptedIOException("cancelled");
    int ask=(int)Math.min(buf.length,expected-total),got=in.read(buf,0,ask);
    if(got<=0)throw new EOFException("short or stalled file");
    for(int i=0;i<got&&total+i<HEADER.length;i++)if(buf[i]!=HEADER[(int)total+i])throw new IOException("not GGUF v3");
    out.write(buf,0,got);sha.update(buf,0,got);total+=got;progress.accept(total);
   }
   if(cancelled.getAsBoolean())throw new InterruptedIOException("cancelled");
   if(in.read()!=-1)throw new IOException("oversize file");
   if(!hex(sha.digest()).equals(digest))throw new IOException("SHA-256 mismatch");
  }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
 }
 public static void verifyModel(File file,BooleanSupplier cancelled,LongConsumer progress)throws IOException{
  try(InputStream in=new FileInputStream(file)){
   verifyCopy(in,new OutputStream(){public void write(int b){} public void write(byte[] b,int off,int n){}},MODEL_BYTES,MODEL_SHA,cancelled,progress);
  }
 }
 public static void copyModel(InputStream in,File staged,BooleanSupplier cancelled,LongConsumer progress)throws IOException{
  try(FileOutputStream out=new FileOutputStream(staged)){verifyCopy(in,out,MODEL_BYTES,MODEL_SHA,cancelled,progress);out.getFD().sync();}
 }
 /** Echo marker follows b9590 cli.cpp exact short-prompt branch, not a protocol for other CLI versions. */
 public static final class CliParser{
  private final String echo;
  private final Consumer<String> delta;
  private final StringBuilder buffer=new StringBuilder();
  private boolean begun=false,footer=false,finished=false;
  private static final String MARK="\n\n[ Prompt: ";
  private static final Pattern END=Pattern.compile("\\n\\n\\[ Prompt: ([0-9]+(?:\\.[0-9]+)?) t/s \\| Generation: ([0-9]+(?:\\.[0-9]+)?) t/s \\]\\n\\nExiting\\.\\.\\.\\n$");
  private int emitted=0;
  private final StringBuilder observed=new StringBuilder();
  public CliParser(String prompt,Consumer<String> delta){echo="\n> "+safePrompt(prompt)+"\n\n";this.delta=delta;}
  public void feed(String s)throws IOException{
   if(finished)throw new IOException("closed stream");
   buffer.append(s);if(buffer.length()>65536)throw new IOException("CLI frame too large");
   if(!begun){
    int at=buffer.indexOf(echo);if(at<0)return;
    buffer.delete(0,at+echo.length());begun=true;
   }
   if(footer)return;
   int at=buffer.indexOf(MARK);
   if(at>=0){emit(buffer.substring(0,at));buffer.delete(0,at);footer=true;return;}
   int keep=0;for(int n=1;n<MARK.length()&&n<=buffer.length();n++)if(buffer.substring(buffer.length()-n).equals(MARK.substring(0,n)))keep=n;
   int send=buffer.length()-keep;
   // UTF-16 reader chunk may split a surrogate pair.
   if(send>0&&Character.isHighSurrogate(buffer.charAt(send-1)))send--;
   emit(buffer.substring(0,send));buffer.delete(0,send);
  }
  private void emit(String s)throws IOException{
   if(s.isEmpty())return;emitted+=s.length();if(emitted>32768)throw new IOException("reply too long");observed.append(s);delta.accept(s);
  }
  public String finish()throws IOException{
   if(finished)throw new IOException("closed stream");finished=true;
   if(!begun)throw new IOException("CLI echo marker missing");
   Matcher m=END.matcher(buffer);
   if(!m.find())throw new IOException("CLI completion footer missing");
   String timing="Prompt "+m.group(1)+" t/s · Generation "+m.group(2)+" t/s";
   emit(buffer.substring(0,m.start()));buffer.setLength(0);
   RunProfile.Thought thought=RunProfile.splitThought(observed.toString());
   if(thought.thinking&&(!thought.ended||thought.answer.isEmpty()))throw new IOException("thinking without final answer");
   if(emitted==0||observed.toString().startsWith("Error: ")||observed.indexOf("\nError: ")>=0)throw new IOException("empty or CLI error reply");
   return timing;
  }
 }
}
