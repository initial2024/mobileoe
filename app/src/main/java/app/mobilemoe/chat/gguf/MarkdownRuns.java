package app.mobilemoe.chat.gguf;
import java.util.*;
/** Minimal safe formatting: bold and inline monospace. No HTML, links or remote resources. */
public final class MarkdownRuns {
 public enum Style {PLAIN,BOLD,CODE,ITALIC,HEADING}
 public static final class Run{
  public final String text;public final Style style;
  Run(String text,Style style){this.text=text;this.style=style;}
 }
 public static List<Run> parse(String text){return parse(text,true);}
 private static List<Run> parse(String text,boolean blocks){
  List<Run> list=new ArrayList<>();StringBuilder plain=new StringBuilder();
  int i=0;while(i<text.length()){
   if(blocks&&(i==0||text.charAt(i-1)=='\n')){
    int e=i;while(e<text.length()&&e-i<6&&text.charAt(e)=='#')e++;
    if(e>i&&e<text.length()&&text.charAt(e)==' '){
     if(plain.length()>0){list.add(new Run(plain.toString(),Style.PLAIN));plain.setLength(0);}
     int end=text.indexOf('\n',e+1);if(end<0)end=text.length();
     for(Run r:parse(text.substring(e+1,end),false))list.add(new Run(r.text,r.style==Style.PLAIN?Style.HEADING:r.style));
     i=end;continue;
    }
    if(i+1<text.length()&&"*+-".indexOf(text.charAt(i))>=0&&text.charAt(i+1)==' '){plain.append("• ");i+=2;continue;}
   }
   if(text.charAt(i)=='\\'&&i+1<text.length()&&"*#`\\".indexOf(text.charAt(i+1))>=0){plain.append(text.charAt(i+1));i+=2;continue;}
   String mark=null;Style style=null;
   if(text.startsWith("```",i)){mark="```";style=Style.CODE;}
   else if(text.startsWith("**",i)){mark="**";style=Style.BOLD;}
   else if(text.charAt(i)=='*'&&i+1<text.length()&&!Character.isWhitespace(text.charAt(i+1))){mark="*";style=Style.ITALIC;}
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
