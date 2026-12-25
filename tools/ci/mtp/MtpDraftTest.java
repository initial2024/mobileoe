package app.mobilemoe.chat.gguf;
import java.io.*;import java.security.*;import java.util.*;
public final class MtpDraftTest {
 static int count;static void yes(boolean b){if(!b)throw new AssertionError();count++;}
 static String hash(byte[] b)throws Exception{return GgufMtpDraft.hex(MessageDigest.getInstance("SHA-256").digest(b));}
 static void reject(RunnableIO f){try{f.run();throw new AssertionError("accepted");}catch(IOException expected){count++;}}
 interface RunnableIO{void run()throws IOException;}
 public static void main(String[] args)throws Exception{
  byte[] data={1,2,3,4,5};String h=hash(data),p=hash(Arrays.copyOf(data,3));
  GgufMtpDraft.verifyPinned(new ByteArrayInputStream(data),5,3,h,p,()->false);count++;
  reject(()->GgufMtpDraft.verifyPinned(new ByteArrayInputStream(new byte[]{1,2,8,4,5}),5,3,h,p,()->false));
  reject(()->GgufMtpDraft.verifyPinned(new ByteArrayInputStream(new byte[]{1,2,3,4,8}),5,3,h,p,()->false));
  reject(()->GgufMtpDraft.verifyPinned(new ByteArrayInputStream(data),4,3,h,p,()->false));
  reject(()->GgufMtpDraft.verifyPinned(new ByteArrayInputStream(data),6,3,h,p,()->false));
  reject(()->GgufMtpDraft.verifyPinned(new ByteArrayInputStream(data),5,3,h,p,()->true));
  reject(()->GgufMtpDraft.verify(new ByteArrayInputStream(data),()->false));
  String t=GgufMtpDraft.TARGET;long a=4L*1024*1024*1024;
  yes(GgufMtpDraft.launchEligible(t,512,a,true,false));yes(!GgufMtpDraft.launchEligible("unverified",512,a,true,false));yes(!GgufMtpDraft.launchEligible(t,1024,a,true,false));yes(!GgufMtpDraft.launchEligible(t,512,a-1,true,false));yes(!GgufMtpDraft.launchEligible(t,512,a,false,false));yes(!GgufMtpDraft.launchEligible(t,512,a,true,true));
  System.out.println("PASS "+count+" synthetic pinned digest/length/cancel and launch eligibility cases; no model execution");
 }
}
