package app.mobilemoe.chat.gguf;
import java.util.*;
public final class MarkdownTest{
 static int count;
 static void eq(boolean ok){if(!ok)throw new AssertionError("check "+count);count++;}
 static String flat(String s){StringBuilder b=new StringBuilder();for(MarkdownRuns.Run r:MarkdownRuns.parse(s))b.append(r.text);return b.toString();}
 public static void main(String[] a){
  eq(flat("### 标题\n* 第一项\n- 第二项\n**加粗** *斜体*").equals("标题\n• 第一项\n• 第二项\n加粗 斜体"));
  eq(MarkdownRuns.parse("### 标题").get(0).style==MarkdownRuns.Style.HEADING);
  eq(MarkdownRuns.parse("*斜体*").get(0).style==MarkdownRuns.Style.ITALIC);
  eq(flat("3 * 4 与 C#").equals("3 * 4 与 C#"));
  eq(flat("\\*literal").equals("*literal"));
  eq(flat("`a*b`").equals("a*b"));
  eq(flat("```\n# code\n* code\n```").equals("\n# code\n* code\n"));
  eq(flat("未闭合 **内容").equals("未闭合 **内容"));
  eq(new RunProfile(6,256,false,false).tokens==256);
  try { HistoryCodec.Turn t=new HistoryCodec.Turn("问题","部分",true); eq(HistoryCodec.decode(HistoryCodec.encode(List.of(t))).get(0).truncated); eq(!new HistoryCodec.Turn("问","答").truncated); String request=new String(MachineTransport.requestBytes(1,128,List.of(t),"重问"),java.nio.charset.StandardCharsets.UTF_8);eq(!request.contains("部分")); }catch(java.io.IOException e){throw new AssertionError(e);}
  System.out.println("PASS "+count+" markdown/token-control assertions");
 }
}
