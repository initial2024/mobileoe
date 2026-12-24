package app.mobilemoe.chat.gguf;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;
/** Completed-turn transcript only, bounded, strict UTF-8. No model-state claim. */
public final class HistoryCodec {
 public static final int MAX_BYTES=256*1024, MAX_TURNS=64;
 public static final class Turn {
  public final String question,answer;public final boolean truncated;
  public Turn(String q,String a){this(q,a,false);}
  public Turn(String q,String a,boolean truncated){if(q==null||a==null||q.isEmpty()||a.isEmpty())throw new IllegalArgumentException("empty turn");question=q;answer=a;this.truncated=truncated;}
 }
 private static byte[] digest(byte[] b)throws IOException{try{return MessageDigest.getInstance("SHA-256").digest(b);}catch(NoSuchAlgorithmException e){throw new IOException(e);}}
 private static void writeText(DataOutputStream d,String s,int max)throws IOException{
  byte[] a=s.getBytes(StandardCharsets.UTF_8);if(a.length<1||a.length>max)throw new IOException("text limit");d.writeInt(a.length);d.write(a);
 }
 private static String readText(DataInputStream d,int max)throws IOException{
  int n=d.readInt();if(n<=0||n>max)throw new IOException("text limit");byte[] a=new byte[n];d.readFully(a);
  return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(a)).toString();
 }
 public static byte[] encode(List<Turn> turns)throws IOException{
  if(turns.size()>MAX_TURNS)throw new IOException("too many turns");
  ByteArrayOutputStream out=new ByteArrayOutputStream();
  DataOutputStream d=new DataOutputStream(out);d.writeInt(0x4d484732);d.writeInt(turns.size());
  for(Turn t:turns){d.writeByte(t.truncated?1:0);writeText(d,t.question,8192);writeText(d,t.answer,65536);if(out.size()>MAX_BYTES-32)throw new IOException("history too large");}
  byte[] body=out.toByteArray();out.write(digest(body));return out.toByteArray();
 }
 public static List<Turn> decode(byte[] raw)throws IOException{
  if(raw.length<40||raw.length>MAX_BYTES)throw new IOException("size");
  byte[] body=Arrays.copyOf(raw,raw.length-32),check=Arrays.copyOfRange(raw,raw.length-32,raw.length);
  if(!MessageDigest.isEqual(digest(body),check))throw new IOException("digest");
  DataInputStream d=new DataInputStream(new ByteArrayInputStream(body));
  int version=d.readInt();if(version!=0x4d484731&&version!=0x4d484732)throw new IOException("format");int n=d.readInt();if(n<0||n>MAX_TURNS)throw new IOException("turn count");
  List<Turn> turns=new ArrayList<>();for(int i=0;i<n;i++){int flag=version==0x4d484732?d.readUnsignedByte():0;if(flag>1)throw new IOException("turn flag");turns.add(new Turn(readText(d,8192),readText(d,65536),flag==1));}
  if(d.read()!=-1)throw new IOException("trailing data");return turns;
 }
}
