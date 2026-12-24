package app.mobilemoe.chat.gguf;
import java.util.*;
/** Minimal safe formatting: bold and inline monospace. No HTML, links or remote resources. */
public final class MarkdownRuns {
 public enum Style {PLAIN,BOLD,CODE}
 public static final class Run{
  public final String text;public final Style style;
  Run(String text,Style style){this.text=text;this.style=style;}
 }
 public static List<Run> parse(String text){
  List<Run> list=new ArrayList<>();StringBuilder plain=new StringBuilder();
  int i=0;while(i<text.length()){
   String mark=null;Style style=null;
   if(text.startsWith("```",i)){mark="```";style=Style.CODE;}
   else if(text.startsWith("**",i)){mark="**";style=Style.BOLD;}
   else if(text.charAt(i)=='`'&&!text.startsWith("```",i)){mark="`";style=Style.CODE;}
   if(mark!=null){
    int end=text.indexOf(mark,i+mark.length());
    if(end>i+mark.length()&&(mark.length()==3||text.substring(i+mark.length(),end).indexOf('\n')<0)){
     if(plain.length()>0){list.add(new Run(plain.toString(),Style.PLAIN));plain.setLength(0);}
     list.add(new Run(text.substring(i+mark.length(),end),style));i=end+mark.length();continue;
    }
   }
   // Escapes remain literal; control formatting never executes a tool.
   plain.append(text.charAt(i));i++;
  }
  if(plain.length()>0)list.add(new Run(plain.toString(),Style.PLAIN));return list;
 }
}
