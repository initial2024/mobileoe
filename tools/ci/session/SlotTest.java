package app.mobilemoe.chat.gguf;
import java.io.*;
import java.security.*;
public final class SlotTest {
 static int n;static void c(boolean b){if(!b)throw new AssertionError(n);n++;}
 interface F{void run()throws Exception;}static void reject(F f)throws Exception{try{f.run();throw new AssertionError("reject");}catch(IOException|IllegalArgumentException e){n++;}}
 public static void main(String[] args)throws Exception{
  String a="a".repeat(64),b="b".repeat(64);long bytes=9_299_295_808L;
  GgufSlot s=new GgufSlot(a,bytes,100,131072,true,false,"");c(!s.readyFor(b));GgufSlot z=GgufSlot.decode(s.encode());c(z!=null&&z.sha.equals(a)&&z.bytes==bytes&&!z.expectedHashMatched);
  z=s.afterSmoke(b);c(z.readyFor(b)&&!z.readyFor(a)&&!z.clearSmoke().readyFor(b));c(GgufSlot.decode(z.encode()).readyFor(b));
  c(GgufSlot.decode("2|bad")==null&&GgufSlot.decode(z.encode().replace("|1|0|","|2|0|"))==null);
  reject(()->new GgufSlot("../bad",bytes,1,8192,true,false,""));reject(()->new GgufSlot(a,17L*1024*1024*1024,1,8192,true,false,""));
  c(GgufSlot.normalizedExpected(" "+a.toUpperCase()+" ").equals(a));reject(()->GgufSlot.normalizedExpected("bad"));
  byte[] data={1,2,3,4,5};String sha=GgufSlot.hex(MessageDigest.getInstance("SHA-256").digest(data));ByteArrayOutputStream out=new ByteArrayOutputStream();
  GgufSlot.CopyResult result=GgufSlot.copyBounded(new ByteArrayInputStream(data),out,10,sha,()->false,()->100,10,x->{});
  c(result.bytes==5&&result.sha.equals(sha)&&java.util.Arrays.equals(out.toByteArray(),data));
  reject(()->GgufSlot.copyBounded(new ByteArrayInputStream(data),new ByteArrayOutputStream(),4,"",()->false,()->100,10,x->{}));
  reject(()->GgufSlot.copyBounded(new ByteArrayInputStream(data),new ByteArrayOutputStream(),10,a,()->false,()->100,10,x->{}));
  reject(()->GgufSlot.copyBounded(new ByteArrayInputStream(data),new ByteArrayOutputStream(),10,"",()->true,()->100,10,x->{}));
  reject(()->GgufSlot.copyBounded(new ByteArrayInputStream(data),new ByteArrayOutputStream(),10,"",()->false,()->12,10,x->{}));
  c(GgufSlot.smokeAccepted("1\n","",2,false));c(!GgufSlot.smokeAccepted("1","",2,true)&&!GgufSlot.smokeAccepted("2","",2,false)&&!GgufSlot.smokeAccepted("1","x",2,false));
  System.out.println("PASS "+n+" slot receipt, stream copy byte/hash/cancel/reserve and strict smoke eligibility tests");
 }
}
