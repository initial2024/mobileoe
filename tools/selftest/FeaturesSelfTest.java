import app.mobilemoe.chat.attach.AttachmentExtractor;
import app.mobilemoe.chat.attach.AttachmentPrompt;
import app.mobilemoe.chat.download.HfClient;
import app.mobilemoe.chat.download.HfDownloader;
import app.mobilemoe.chat.download.ModelFiles;
import app.mobilemoe.chat.tokens.ContextCompressor;
import app.mobilemoe.chat.tokens.ContextUsage;
import app.mobilemoe.chat.tokens.PromptFormat;
import app.mobilemoe.chat.tokens.TokenCalibrator;
import app.mobilemoe.chat.tokens.TokenCounter;
import app.mobilemoe.chat.tokens.Turn;
import app.mobilemoe.chat.tools.BuiltinTools;
import app.mobilemoe.chat.tools.Calculator;
import app.mobilemoe.chat.tools.Tool;
import app.mobilemoe.chat.tools.ToolCall;
import app.mobilemoe.chat.tools.ToolRegistry;
import app.mobilemoe.chat.tools.ToolRunner;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Plain-JVM checks for the token, tool, attachment and download packages. Run with run-features.sh. */
public class FeaturesSelfTest {
    static int pass = 0, fail = 0;

    static void check(String name, boolean ok) {
        if (ok) pass++; else { fail++; System.out.println("FAIL: " + name); }
    }

    static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) System.out.println("FAIL: " + name + "\n  expected=[" + expected + "]\n  actual  =[" + actual + "]");
        if (ok) pass++; else fail++;
    }

    static boolean near(double a, double b, double tol) { return Math.abs(a - b) <= tol; }

    // ================================================================== tokens

    static PromptFormat fmt() {
        return new PromptFormat("<|begin_of_text|>", "<|header_start|>system<|header_end|>\n\n", "<|eot|>",
                "<|header_start|>user<|header_end|>\n\n", "<|eot|>",
                "<|header_start|>assistant<|header_end|>\n\n", "<|eot|>", "<|header_start|>assistant<|header_end|>\n\n");
    }

    static String randomText(Random r, int ascii, int cjk) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < ascii; i++) b.append((char) ('a' + r.nextInt(26)));
        for (int i = 0; i < cjk; i++) b.append((char) (0x4e00 + r.nextInt(2000)));
        return b.toString();
    }

    static void tokenTests() {
        TokenCalibrator c = new TokenCalibrator();
        check("calibrator prior counts", c.count("hello world") > 0 && c.count("") == 0);
        eq("special tokens count one each", 1, c.count("<|eot|>"));
        Random r = new Random(7);
        double a = 0.25, b = 0.8;
        for (int i = 0; i < 40; i++) {
            String body = randomText(r, 200 + r.nextInt(1500), r.nextInt(600));
            String prompt = "<|begin_of_text|>" + body + "<|eot|>";
            int real = (int) Math.round(a * body.length() * 0 + a * countAscii(body) + b * (body.length() - countAscii(body))) + 2;
            c.observe(prompt, real, 0);
        }
        check("calibrator learns ascii rate", near(c.tokensPerAsciiChar(), 0.25, 0.04));
        check("calibrator learns other rate", near(c.tokensPerOtherChar(), 0.8, 0.12));
        String probe = randomText(r, 1000, 400);
        double expected = 0.25 * 1000 + 0.8 * 400;
        check("calibrated estimate close", near(c.count(probe), expected, expected * 0.08));
        TokenCalibrator loaded = TokenCalibrator.load(c.save());
        eq("save/load keeps the estimate", c.count(probe), loaded.count(probe));
        check("garbage state gives a fresh calibrator", TokenCalibrator.load("nonsense").observations() == 0 && TokenCalibrator.load(null).observations() == 0);
        TokenCalibrator d = new TokenCalibrator();
        d.observe("x", 5, 0);
        d.observe("short", 1000, 0);
        check("tiny or absurd samples stay within clamps", d.tokensPerAsciiChar() <= 1.2 && d.tokensPerOtherChar() >= 0.3);
    }

    static int countAscii(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < 0x80) n++;
        return n;
    }

    static List<Turn> turns(int pairs, int chars) {
        List<Turn> t = new ArrayList<>();
        StringBuilder filler = new StringBuilder();
        for (int i = 0; i < chars; i++) filler.append('a');
        for (int i = 0; i < pairs; i++) {
            t.add(new Turn(true, "question " + i + " " + filler, ""));
            t.add(new Turn(false, "answer " + i + " " + filler, ""));
        }
        return t;
    }

    static void usageAndCompressionTests() {
        PromptFormat f = fmt();
        List<Turn> t = turns(3, 100);
        ContextUsage u = ContextUsage.compute(f, "Be brief.", "", "", t, "", "next question", 4096, 512, null);
        check("usage parts add up", u.prompt() == u.system + u.summary + u.history + u.attachments + u.input + u.overhead);
        check("usage fraction in range", u.fraction() > 0 && u.fraction() < 1 && u.percent() >= 0);
        check("usage ok level", u.level(80) == ContextUsage.Level.OK);
        check("usage rows end with reserve", "reserve".equals(u.rows().get(u.rows().size() - 1).key) && u.rows().get(0).label(true).length() > 0);
        ContextUsage empty = ContextUsage.compute(f, "Be brief.", "", "", new ArrayList<>(), "", "", 8192, 2048, null);
        eq("empty conversation displays zero", 0, empty.displayedPrompt());
        eq("empty conversation meter is zero percent", 0, empty.displayedPercent());
        check("empty conversation still accounts for reserve and template", empty.total() > 2048);
        eq("active conversation only displays prompt", u.prompt(), u.displayedPrompt());
        ContextUsage big = ContextUsage.compute(f, "", "", "", turns(30, 600), "", "", 2048, 512, null);
        check("usage full level", big.level(80) == ContextUsage.Level.FULL && big.free() == 0);
        ContextUsage withAtt = ContextUsage.compute(f, "", "tools text", "old summary", t, "[Attachment 1: a.txt]\nbody", "", 4096, 512, null);
        check("usage counts summary, attachments and extra system", withAtt.summary > 0 && withAtt.attachments > 0 && withAtt.system > u.system - 5);
        eq("join", "a\n\nb", ContextUsage.join(" a ", "b "));

        List<Turn> hist = turns(8, 300);
        ContextCompressor.Plan p = ContextCompressor.plan(f, "", "", "", hist, 4096, 512, 4, null);
        check("plan folds the old turns", p.worthIt() && p.foldCount == 12);
        check("kept part starts with a user turn", hist.get(p.foldCount).user);
        check("plan shrinks the prompt", p.tokensAfter < p.tokensBefore && p.summaryMaxTokens >= 80);
        ContextCompressor.Plan odd = ContextCompressor.plan(f, "", "", "", hist, 4096, 512, 5, null);
        check("odd keepLast still starts the kept part with a user turn", odd.worthIt() && hist.get(odd.foldCount).user);
        check("too little history is not worth it", !ContextCompressor.plan(f, "", "", "", turns(1, 50), 4096, 512, 4, null).worthIt());
        check("shouldCompress needs threshold and plan", !ContextCompressor.shouldCompress(u, 80, p) && ContextCompressor.shouldCompress(big, 80, p));

        String sp = ContextCompressor.summaryPrompt(f, "earlier facts", hist.subList(0, p.foldCount), 4096, p.summaryMaxTokens, null);
        check("summary prompt structure", sp.startsWith("<|begin_of_text|>") && sp.endsWith(f.generationPrefix) && sp.contains("Summarize the conversation") && sp.contains("[Earlier summary]\nearlier facts"));
        TokenCounter tc = new TokenCounter() { @Override public int count(String x) { return x == null ? 0 : (int) Math.ceil(x.length() * 0.35); } };
        List<Turn> huge = turns(60, 2000);
        String shrunk = ContextCompressor.summaryPrompt(f, "", huge, 2048, 200, tc);
        check("summary prompt is shortened to fit", tc.count(shrunk) <= 2048 - 200 + 150 && shrunk.contains("older messages omitted"));

        String qd = ContextCompressor.quickDigest("User: earlier line", hist.subList(0, 4), 2000);
        check("quick digest keeps old summary and adds turns", qd.startsWith("User: earlier line") && qd.contains("Assistant: answer 0"));
        String cut = ContextCompressor.quickDigest("", hist.subList(0, 12), 120);
        check("quick digest respects the size limit", cut.length() <= 160 && cut.contains("answer 5"));
        eq("clean summary strips prefix", "The user likes tea.", ContextCompressor.cleanSummary("Summary: The user likes tea."));
        eq("clean summary strips fences", "text", ContextCompressor.cleanSummary("```\ntext\n```"));
        eq("clean summary empty", "", ContextCompressor.cleanSummary("   "));
    }

    // ================================================================== tools

    static void toolTests() {
        eq("calc basic", "26", Calculator.format(Calculator.eval("2 + 3 * 8")));
        eq("calc parens and unary", "-9", Calculator.format(Calculator.eval("-(4+5)")));
        eq("calc power right assoc", "512", Calculator.format(Calculator.eval("2^3^2")));
        eq("calc star star", "8", Calculator.format(Calculator.eval("2**3")));
        eq("calc negative power", "-4", Calculator.format(Calculator.eval("-2^2")));
        eq("calc float noise", "0.3", Calculator.format(Calculator.eval("0.1+0.2")));
        eq("calc functions", "5", Calculator.format(Calculator.eval("sqrt(9) + max(1, 2)")));
        eq("calc constants", "3.14159265359", Calculator.format(Calculator.eval("pi")));
        eq("calc unicode operators", "6", Calculator.format(Calculator.eval("2\u00d73")));
        eq("calc factorial", "120", Calculator.format(Calculator.eval("fact(5)")));
        eq("calc round digits", "3.14", Calculator.format(Calculator.eval("round(3.14159, 2)")));
        eq("calc exponent literal", "1500", Calculator.format(Calculator.eval("1.5e3")));
        eq("calc modulo", "1", Calculator.format(Calculator.eval("10 % 3")));
        String[] bad = {"", "1/0", "2+", "(1+2", "foo(1)", "2pi", "sqrt(-1)", "ln(0)", "1 2", "5 % 0", "9^9^9^9"};
        for (String b : bad) {
            boolean threw = false;
            try { Calculator.eval(b); } catch (IllegalArgumentException e) { threw = true; }
            check("calc rejects: " + b, threw);
        }
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 300; i++) deep.append('(');
        deep.append('1');
        for (int i = 0; i < 300; i++) deep.append(')');
        boolean deepThrew = false;
        try { Calculator.eval(deep.toString()); } catch (IllegalArgumentException e) { deepThrew = true; }
        check("calc nesting limit", deepThrew);

        eq("unit km to mi", "26.2188", fmtTrim(BuiltinTools.UnitConvertTool.convert(42.195, "km", "mi"), 4));
        eq("unit temperature", "212", Calculator.format(BuiltinTools.UnitConvertTool.convert(100, "C", "F")));
        eq("unit kelvin", "273.15", Calculator.format(BuiltinTools.UnitConvertTool.convert(0, "celsius", "k")));
        eq("unit data", "1.024", Calculator.format(BuiltinTools.UnitConvertTool.convert(1, "KiB", "kb")));
        boolean mismatch = false;
        try { BuiltinTools.UnitConvertTool.convert(1, "kg", "km"); } catch (IllegalArgumentException e) { mismatch = e.getMessage().contains("cannot convert"); }
        check("unit category mismatch", mismatch);

        Clock fixed = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneId.of("UTC"));
        ToolRegistry reg = BuiltinTools.defaultRegistry(fixed);
        check("registry names", reg.names().equals(Arrays.asList("calculator", "datetime", "unit_convert")));
        String section = reg.systemSection();
        check("system section lists the tools", section.contains("<tool_call>") && section.contains("- calculator:") && section.contains("- unit_convert:"));
        Map<String, Object> tz = new LinkedHashMap<>();
        tz.put("timezone", "Asia/Tokyo");
        try {
            String r = reg.get("datetime").run(tz);
            check("datetime in another zone", r.startsWith("2026-11-30T21:00:00+09:00") && r.contains("Monday"));
        } catch (Exception e) { check("datetime run", false); }

        ToolCall c1 = ToolRegistry.parseCall("Let me compute.\n<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"12*(3+4)\"}}</tool_call>");
        check("parse call with tags", c1 != null && c1.error == null && c1.name.equals("calculator") && "12*(3+4)".equals(c1.arguments.get("expression")) && c1.before.trim().equals("Let me compute."));
        ToolCall c2 = ToolRegistry.parseCall("<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"1+1\"}}");
        check("parse call without closing tag", c2 != null && c2.error == null && "1+1".equals(c2.arguments.get("expression")));
        ToolCall c3 = ToolRegistry.parseCall("<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"1+1\"}");
        check("parse call repairs a missing brace", c3 != null && c3.error == null);
        ToolCall c4 = ToolRegistry.parseCall("{\"name\": \"datetime\", \"arguments\": {}}");
        check("parse bare json call", c4 != null && c4.error == null && c4.name.equals("datetime"));
        ToolCall c5 = ToolRegistry.parseCall("<tool_call>not json</tool_call>");
        check("parse malformed call reports an error", c5 != null && c5.error != null);
        check("plain answer is no call", ToolRegistry.parseCall("The answer is 42.") == null && ToolRegistry.parseCall("{\"a\": 1}") == null);
        ToolCall c6 = ToolRegistry.parseCall("<tool_call>{\"name\": \"x\", \"arguments\": \"{\\\"k\\\": 1}\"}</tool_call>");
        check("string arguments are parsed", c6 != null && c6.error == null && Long.valueOf(1).equals(c6.arguments.get("k")));
        ToolCall c7 = ToolRegistry.parseCall("<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"}{\"}}</tool_call>");
        check("braces inside strings do not confuse the parser", c7 != null && c7.error == null && "}{".equals(c7.arguments.get("expression")));
        eq("text before call", "Let me compute.", ToolRegistry.textBeforeCall("Let me compute.\n<tool_call>{}</tool_call>"));
        eq("stops", "</tool_call>", ToolRegistry.stops()[0]);

        eq("run calculator tool", "12*(3+4) = 84", ToolRunner.run(reg, c1, 2000));
        check("unknown tool", ToolRunner.run(reg, ToolRegistry.parseCall("<tool_call>{\"name\": \"nope\", \"arguments\": {}}</tool_call>"), 2000).startsWith("ERROR: unknown tool"));
        check("tool error is reported", ToolRunner.run(reg, ToolRegistry.parseCall("<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"1/0\"}}</tool_call>"), 2000).contains("division by zero"));
        check("malformed call gives an error text", ToolRunner.run(reg, c5, 2000).startsWith("ERROR:"));
        ToolRegistry slow = new ToolRegistry().register(new Tool() {
            @Override public String name() { return "slow"; }
            @Override public String description() { return "sleeps"; }
            @Override public String parameters() { return "{}"; }
            @Override public String run(Map<String, Object> args) throws Exception { Thread.sleep(5000); return "late"; }
        });
        long t0 = System.currentTimeMillis();
        String slowResult = ToolRunner.run(slow, ToolRegistry.parseCall("<tool_call>{\"name\": \"slow\", \"arguments\": {}}</tool_call>"), 300);
        check("tool timeout", slowResult.contains("too long") && System.currentTimeMillis() - t0 < 3000);
        check("result message", ToolRunner.resultMessage(c1, "84").startsWith("Tool result (calculator):\n84"));
    }

    static String fmtTrim(double v, int digits) {
        String s = String.format(java.util.Locale.US, "%." + digits + "f", v);
        return s;
    }

    // ================================================================== attachments

    static AttachmentExtractor.Result extract(String name, byte[] data) { return extract(name, "", data); }

    static AttachmentExtractor.Result extract(String name, String mime, byte[] data) {
        return new AttachmentExtractor().extract(name, mime, new ByteArrayInputStream(data), data.length, 100000);
    }

    static byte[] zip(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bos)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    static void attachmentTests() throws IOException {
        AttachmentExtractor.Result r = extract("notes.txt", "Hello\r\nWorld\r\n\r\n\r\n\r\nEnd".getBytes(StandardCharsets.UTF_8));
        check("text file", r.ok() && r.kind.equals("text") && r.text.equals("Hello\nWorld\n\nEnd"));
        r = extract("main.py", "print('hi')\n".getBytes(StandardCharsets.UTF_8));
        check("code kind", r.ok() && r.kind.equals("code"));
        r = extract("zh.txt", "\u4f60\u597d\uff0c\u4e16\u754c\uff01\u8fd9\u662f\u4e00\u6bb5\u4e2d\u6587\u3002".getBytes(Charset.forName("GB18030")));
        check("gb18030 text is detected", r.ok() && r.text.startsWith("\u4f60\u597d\uff0c\u4e16\u754c"));
        byte[] u16 = "Hi \u4e16\u754c".getBytes(StandardCharsets.UTF_16LE);
        byte[] u16bom = new byte[u16.length + 2];
        u16bom[0] = (byte) 0xFF; u16bom[1] = (byte) 0xFE;
        System.arraycopy(u16, 0, u16bom, 2, u16.length);
        r = extract("u16.txt", u16bom);
        check("utf-16 with BOM", r.ok() && r.text.equals("Hi \u4e16\u754c"));
        byte[] bom8 = ("\uFEFFabc").getBytes(StandardCharsets.UTF_8);
        check("utf-8 BOM stripped", extract("a.txt", bom8).text.equals("abc"));

        r = extract("page.html", "<html><head><style>p{}</style><script>var x=1;</script></head><body><h1>Title</h1><p>Fish &amp; chips&nbsp;&#169; &lt;ok&gt;</p><ul><li>one</li><li>two</li></ul></body></html>".getBytes(StandardCharsets.UTF_8));
        check("html to text", r.ok() && r.kind.equals("web") && r.text.contains("Title") && r.text.contains("Fish & chips") && r.text.contains("<ok>") && !r.text.contains("var x") && r.text.contains("one\ntwo"));
        r = extract("movie.srt", "1\n00:00:01,000 --> 00:00:02,000\n<i>Hello</i>\n\n2\n00:00:03,000 --> 00:00:04,000\nWorld\n".getBytes(StandardCharsets.UTF_8));
        check("srt to text", r.ok() && r.kind.equals("subtitles") && r.text.equals("Hello\nWorld"));
        r = extract("movie.vtt", "WEBVTT\n\n00:00.000 --> 00:01.000\nLine one\n".getBytes(StandardCharsets.UTF_8));
        check("vtt to text", r.ok() && r.text.equals("Line one"));
        r = extract("data.csv", "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8));
        check("csv kind", r.ok() && r.kind.equals("table") && r.text.equals("a,b\n1,2"));

        Map<String, String> docx = new LinkedHashMap<>();
        docx.put("[Content_Types].xml", "<Types/>");
        docx.put("word/document.xml", "<?xml version=\"1.0\"?><w:document xmlns:w=\"x\"><w:body><w:p><w:pPr><w:tabs><w:tab w:val=\"left\"/></w:tabs></w:pPr><w:r><w:t>First paragraph</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>Second</w:t><w:tab/><w:t>col</w:t></w:r></w:p>"
                + "<w:tbl><w:tr><w:tc><w:p><w:r><w:t>A1</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B1</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>");
        r = extract("doc.docx", zip(docx));
        check("docx text", r.ok() && r.kind.equals("document") && r.text.startsWith("First paragraph\nSecond\tcol") && r.text.contains("A1") && r.text.contains("B1") && !r.text.startsWith("\t"));

        Map<String, String> xlsx = new LinkedHashMap<>();
        xlsx.put("xl/workbook.xml", "<workbook><sheets><sheet name=\"Prices\" sheetId=\"1\" r:id=\"rId1\"/><sheet name=\"Notes\" sheetId=\"2\" r:id=\"rId2\"/></sheets></workbook>");
        xlsx.put("xl/sharedStrings.xml", "<sst><si><t>Item</t></si><si><t>Price</t></si><si><r><t>App</t></r><r><t>le</t></r></si></sst>");
        xlsx.put("xl/worksheets/sheet1.xml", "<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c></row>"
                + "<row r=\"2\"><c r=\"A2\" t=\"s\"><v>2</v></c><c r=\"C2\"><v>3.5</v></c></row></sheetData></worksheet>");
        xlsx.put("xl/worksheets/sheet2.xml", "<worksheet><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>hello</t></is></c><c r=\"B1\" t=\"b\"><v>1</v></c></row></sheetData></worksheet>");
        r = extract("book.xlsx", zip(xlsx));
        check("xlsx text", r.ok() && r.kind.equals("table") && r.text.contains("## Prices\nItem\tPrice\nApple\t\t3.5") && r.text.contains("## Notes\nhello\tTRUE"));

        Map<String, String> pptx = new LinkedHashMap<>();
        pptx.put("ppt/slides/slide2.xml", "<p:sld><a:p><a:r><a:t>Second slide</a:t></a:r></a:p></p:sld>");
        pptx.put("ppt/slides/slide1.xml", "<p:sld><a:p><a:r><a:t>Title</a:t></a:r></a:p><a:p><a:r><a:t>Bullet</a:t></a:r></a:p></p:sld>");
        r = extract("deck.pptx", zip(pptx));
        check("pptx text in slide order", r.ok() && r.kind.equals("slides") && r.text.indexOf("--- Slide 1 ---") < r.text.indexOf("--- Slide 2 ---") && r.text.contains("Title\nBullet"));

        Map<String, String> odt = new LinkedHashMap<>();
        odt.put("content.xml", "<office:document-content><office:body><office:text><text:h>Heading</text:h><text:p>Body<text:s text:c=\"2\"/>text</text:p></office:text></office:body></office:document-content>");
        r = extract("letter.odt", zip(odt));
        check("odt text", r.ok() && r.text.equals("Heading\nBody  text"));

        check("pdf unsupported", extract("a.pdf", "%PDF-1.4".getBytes(StandardCharsets.UTF_8)).code.equals("pdf"));
        check("image unsupported by mime", extract("photo", "image/jpeg", new byte[10]).code.equals("image"));
        check("video unsupported", extract("clip.mp4", new byte[10]).code.equals("video"));
        check("legacy office unsupported", extract("old.doc", new byte[10]).code.equals("legacy_office"));
        check("archive unsupported", extract("x.zip", new byte[10]).code.equals("archive"));
        check("binary content", extract("blob.dat2", new byte[]{1, 2, 0, 3, 0, 0, 4}).code.equals("binary"));
        check("empty file", extract("e.txt", "   \n ".getBytes(StandardCharsets.UTF_8)).code.equals("empty"));
        check("too large by size hint", new AttachmentExtractor().extract("big.txt", "", new ByteArrayInputStream(new byte[1]), 100L * 1024 * 1024, 1000).code.equals("too_large"));
        check("corrupt docx", extract("bad.docx", "not a zip".getBytes(StandardCharsets.UTF_8)).status != AttachmentExtractor.Status.OK);
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 5000; i++) longText.append("line ").append(i).append('\n');
        AttachmentExtractor.Result cut = new AttachmentExtractor().extract("long.txt", "", new ByteArrayInputStream(longText.toString().getBytes(StandardCharsets.UTF_8)), -1, 1000);
        check("text cut at maxChars", cut.ok() && cut.truncated && cut.text.length() == 1000 && cut.totalChars > 1000);
        AttachmentExtractor withPlugin = new AttachmentExtractor().register("png", new AttachmentExtractor.Plugin() {
            @Override public AttachmentExtractor.Result extract(String fileName, String mime, byte[] data) {
                return AttachmentExtractor.Result.ok("text", "OCR:" + data.length, 6, false, "");
            }
        });
        check("plugin takes over an extension", withPlugin.extract("p.png", "", new ByteArrayInputStream(new byte[4]), 4, 100).text.equals("OCR:4"));
        check("explain texts exist", AttachmentExtractor.explain("pdf", true).contains("PDF") && AttachmentExtractor.explain("video", false).contains("subtitle"));

        List<AttachmentPrompt.Item> items = new ArrayList<>();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 6000; i++) big.append("word").append(i).append(' ');
        items.add(new AttachmentPrompt.Item("small.txt", "text", "tiny content", 12));
        items.add(new AttachmentPrompt.Item("big.txt", "text", big.toString(), big.length()));
        String block = AttachmentPrompt.build(items, 600, null);
        check("small attachment kept whole", block.contains("[Attachment 1: small.txt (text, 12 chars)]\ntiny content\n[End of attachment 1]"));
        check("big attachment shortened in the middle", block.contains("characters omitted") && block.contains("shortened") && block.contains("word0 ") && block.contains("word5999"));
        check("block stays near the budget", block.length() < 600 / 0.35 + 600);
        eq("empty item list", "", AttachmentPrompt.build(new ArrayList<AttachmentPrompt.Item>(), 100, null));
        eq("compose without attachments", "hi", AttachmentPrompt.compose("", " hi "));
        check("compose adds a default request", AttachmentPrompt.compose("[Attachment 1]", "").endsWith("summarize them."));
        check("compose puts the block first", AttachmentPrompt.compose("BLOCK", "question").equals("BLOCK\n\nquestion"));
    }

    // ================================================================== download

    static HttpServer server;
    static String base;
    static byte[] modelData;
    static String modelSha;
    static final Map<String, String> seenAuth = new ConcurrentHashMap<>();
    static volatile String cdnMode = "normal";
    static final AtomicInteger cdnRequests = new AtomicInteger();

    static String sha(byte[] d) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] x = md.digest(d);
        StringBuilder b = new StringBuilder();
        for (byte v : x) b.append(String.format("%02x", v));
        return b.toString();
    }

    static void send(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(code, b.length == 0 ? -1 : b.length);
        if (b.length > 0) try (OutputStream os = ex.getResponseBody()) { os.write(b); }
        ex.close();
    }

    static void serveBytes(HttpExchange ex, byte[] data, String mode, int request) throws IOException {
        String range = ex.getRequestHeaders().getFirst("Range");
        long start = 0;
        boolean partial = false;
        if (range != null && !mode.equals("ignoreRange") && range.startsWith("bytes=")) {
            start = Long.parseLong(range.substring(6).replace("-", "").trim());
            partial = true;
        }
        if (start >= data.length) { ex.sendResponseHeaders(416, -1); ex.close(); return; }
        long len = data.length - start;
        if (partial) {
            ex.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + (data.length - 1) + "/" + data.length);
            ex.sendResponseHeaders(206, len);
        } else {
            ex.sendResponseHeaders(200, data.length);
        }
        long from = partial ? start : 0;
        long count = data.length - from;
        OutputStream os = ex.getResponseBody();
        try {
            if (mode.equals("flaky") && request == 1) {
                os.write(data, (int) from, (int) (count / 2));
                os.flush();
                ex.close();
                return;
            }
            int chunk = mode.equals("slow") ? 32 * 1024 : 256 * 1024;
            for (long off = from; off < data.length; off += chunk) {
                int n = (int) Math.min(chunk, data.length - off);
                os.write(data, (int) off, n);
                os.flush();
                if (mode.equals("slow")) { try { Thread.sleep(40); } catch (InterruptedException ignored) { } }
            }
            os.close();
        } catch (IOException ignored) {
            // client went away or we cut the stream on purpose
        } finally {
            ex.close();
        }
    }

    static void startServer() throws Exception {
        Random r = new Random(11);
        modelData = new byte[3 * 1024 * 1024 + 777];
        r.nextBytes(modelData);
        modelSha = sha(modelData);
        final byte[] tok = "{\"version\":\"1.0\"}".getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final int port = server.getAddress().getPort();
        base = "http://127.0.0.1:" + port;
        server.createContext("/api/models/test/repo/tree/main", new HttpHandler() {
            @Override public void handle(HttpExchange ex) throws IOException {
                seenAuth.put("tree", String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
                String json = "[{\"type\":\"directory\",\"path\":\"pkg\"},"
                        + "{\"type\":\"file\",\"path\":\"pkg/model.pte\",\"size\":" + modelData.length + ",\"lfs\":{\"oid\":\"" + modelSha + "\",\"size\":" + modelData.length + "}},"
                        + "{\"type\":\"file\",\"path\":\"pkg/tokenizer.json\",\"size\":" + tok.length + "},"
                        + "{\"type\":\"file\",\"path\":\"README.md\",\"size\":10}]";
                send(ex, 200, json);
            }
        });
        server.createContext("/api/models/paged/repo/tree/main", ex -> {
            if (ex.getRequestURI().getQuery().contains("cursor=2")) {
                send(ex, 200, "[{\"type\":\"file\",\"path\":\"second.pte\"}]");
            } else {
                ex.getResponseHeaders().set("Link", "</api/models/paged/repo/tree/main?cursor=2>; rel=\"next\"");
                send(ex, 200, "[{\"type\":\"file\",\"path\":\"first.pte\"}]");
            }
        });
        server.createContext("/api/models/port/repo/tree/main", ex -> {
            ex.getResponseHeaders().set("Link",
                    "<http://127.0.0.1:1/api/models/port/repo/tree/main?cursor=2>; rel=\"next\"");
            send(ex, 200, "[]");
        });
        server.createContext("/api/models/gated/repo/tree/main", new HttpHandler() {
            @Override public void handle(HttpExchange ex) throws IOException { send(ex, 403, "{}"); }
        });
        server.createContext("/api/models/none/repo/tree/main", new HttpHandler() {
            @Override public void handle(HttpExchange ex) throws IOException { send(ex, 404, "{}"); }
        });
        server.createContext("/api/models", new HttpHandler() {
            @Override public void handle(HttpExchange ex) throws IOException {
                send(ex, 200, "[{\"id\":\"facebook/MobileMoE-S-PTE\"},{\"modelId\":\"facebook/MobileMoE-L-PTE\"},{\"id\":\"bad id\"}]");
            }
        });
        server.createContext("/test/repo/resolve/main/pkg/model.pte", new HttpHandler() {
            @Override public void handle(HttpExchange ex) throws IOException {
                seenAuth.put("resolve", String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
                ex.getResponseHeaders().add("Location", "http://localhost:" + port + "/cdn/model.pte");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            }
        });
        server.createContext("/token/repo/resolve/main/model.pte", ex -> send(ex, 401, "{}"));
        server.createContext("/gated/repo/resolve/main/model.pte", ex -> send(ex, 403, "{}"));
        server.createContext("/test/repo/resolve/main/pkg/tokenizer.json", new HttpHandler() {
            @Override public void handle(HttpExchange ex) throws IOException { serveBytes(ex, tok, "normal", 0); }
        });
        server.createContext("/cdn/model.pte", new HttpHandler() {
            @Override public void handle(HttpExchange ex) throws IOException {
                seenAuth.put("cdn", String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
                byte[] d = modelData;
                if (cdnMode.equals("corrupt")) { d = modelData.clone(); d[100] ^= 0x55; }
                serveBytes(ex, d, cdnMode, cdnRequests.incrementAndGet());
            }
        });
        server.start();
    }

    static File tmpDir() throws IOException { return java.nio.file.Files.createTempDirectory("mm-dl").toFile(); }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    static byte[] read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    static void downloadTests() throws Exception {
        startServer();
        try {
            HfClient client = new HfClient(base, "tok123", true);
            List<HfClient.RepoFile> files = client.listFiles("test/repo", "main");
            eq("listing skips folders", 3, files.size());
            eq("listing sends the token to the API host", "Bearer tok123", seenAuth.get("tree"));
            check("listing reads lfs sha and size", files.get(0).sha256.equals(modelSha) && files.get(0).size == modelData.length && files.get(0).name().equals("model.pte"));
            check("search results are validated", client.searchModels("facebook", "MobileMoE", 10).equals(Arrays.asList("facebook/MobileMoE-S-PTE", "facebook/MobileMoE-L-PTE")));
            List<HfClient.RepoFile> paged = client.listFiles("paged/repo", "main");
            check("relative same-origin pagination", paged.size() == 2 && paged.get(1).name().equals("second.pte"));
            boolean invalidPagination = false;
            try { client.listFiles("port/repo", "main"); }
            catch (IOException e) { invalidPagination = e.getMessage().contains("Invalid next page"); }
            check("pagination cannot change effective port", invalidPagination);
            int gated = 0, missing = 0;
            try { client.listFiles("gated/repo", "main"); } catch (HfClient.ApiException e) { gated = e.status; }
            try { client.listFiles("none/repo", "main"); } catch (HfClient.ApiException e) { missing = e.status; }
            check("403 and 404 are reported with their status", gated == 403 && missing == 404);
            boolean refusedHttp = false;
            try { new HfClient(base, "", false).listFiles("test/repo", "main"); } catch (IOException e) { refusedHttp = e.getMessage().contains("non-HTTPS"); }
            check("plain http is refused by default", refusedHttp);
            boolean badId = false;
            try { client.listFiles("../etc", "main"); } catch (IOException e) { badId = true; }
            check("invalid repository id is refused", badId);

            ModelFiles.Selection sel = ModelFiles.recommend(files, "repo");
            check("recommend picks model and tokenizer, skips readme", sel.files.size() == 2 && sel.folder.equals("pkg") && sel.totalBytes() == modelData.length + "{\"version\":\"1.0\"}".length());

            File dir = tmpDir();
            try {
                HfDownloader dl = new HfDownloader(client);
                final AtomicInteger progressCalls = new AtomicInteger();
                final long[] last = {0, 0};
                HfDownloader.Result res = dl.download("test/repo", "main", sel.files, sel.folder, dir, true, new HfDownloader.Listener() {
                    @Override public void onPlan(int n, long total) { last[1] = total; }
                    @Override public void onFileStart(int i, int n, String p, long s) { }
                    @Override public void onProgress(long done, long total, long bps) { progressCalls.incrementAndGet(); last[0] = done; }
                    @Override public void onFileDone(int i, int n, String p) { }
                }, null);
                eq("download ok", HfDownloader.Status.OK, res.status);
                check("model file identical", Arrays.equals(modelData, read(new File(dir, "model.pte"))));
                check("tokenizer file written without the folder prefix", new File(dir, "tokenizer.json").isFile());
                check("no part files left", dir.list().length == 2);
                check("progress reaches the total", last[0] == last[1] && progressCalls.get() > 0);
                eq("token goes to the API host", "Bearer tok123", seenAuth.get("resolve"));
                eq("token is NOT forwarded to the CDN host", "null", seenAuth.get("cdn"));
                int before = cdnRequests.get();
                HfDownloader.Result again = dl.download("test/repo", "main", sel.files, sel.folder, dir, true, null, null);
                check("second run skips finished files", again.status == HfDownloader.Status.OK && cdnRequests.get() == before);
                byte[] tampered = modelData.clone();
                tampered[0] ^= 1;
                java.nio.file.Files.write(new File(dir, "model.pte").toPath(), tampered);
                HfDownloader.Result repaired = dl.download("test/repo", "main", sel.files, sel.folder, dir, true, null, null);
                check("cached same-size corrupt file is replaced",
                        repaired.status == HfDownloader.Status.OK && Arrays.equals(modelData, read(new File(dir, "model.pte"))));
            } finally { deleteTree(dir); }

            // connection cut in the middle: the downloader resumes with a Range request
            File dir2 = tmpDir();
            try {
                cdnMode = "flaky";
                cdnRequests.set(0);
                HfDownloader.Result res = new HfDownloader(client).download("test/repo", "main", sel.files, "pkg", dir2, true, null, null);
                eq("flaky download recovers", HfDownloader.Status.OK, res.status);
                check("resumed content is identical", Arrays.equals(modelData, read(new File(dir2, "model.pte"))) && cdnRequests.get() >= 2);
            } finally { cdnMode = "normal"; deleteTree(dir2); }

            // partial file left by an earlier run + server that ignores Range
            File dir3 = tmpDir();
            try {
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(new File(dir3, "model.pte.part"))) { o.write(modelData, 0, 500000); }
                cdnMode = "ignoreRange";
                HfDownloader.Result res = new HfDownloader(client).download("test/repo", "main", sel.files, "pkg", dir3, true, null, null);
                eq("server ignoring Range is handled", HfDownloader.Status.OK, res.status);
                check("content correct after restart", Arrays.equals(modelData, read(new File(dir3, "model.pte"))));
            } finally { cdnMode = "normal"; deleteTree(dir3); }

            // resume from a partial file with a normal server
            File dir4 = tmpDir();
            try {
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(new File(dir4, "model.pte.part"))) { o.write(modelData, 0, 1234567); }
                cdnRequests.set(0);
                HfDownloader.Result res = new HfDownloader(client).download("test/repo", "main", sel.files, "pkg", dir4, true, null, null);
                eq("resume from a partial file", HfDownloader.Status.OK, res.status);
                check("resumed file is identical (digest covered the old part)", Arrays.equals(modelData, read(new File(dir4, "model.pte"))));
            } finally { deleteTree(dir4); }

            // damaged content is caught by the checksum
            File dir5 = tmpDir();
            try {
                cdnMode = "corrupt";
                HfDownloader.Result res = new HfDownloader(client).download("test/repo", "main", sel.files, "pkg", dir5, true, null, null);
                eq("checksum mismatch detected", HfDownloader.Status.CHECKSUM, res.status);
                check("bad file is not kept", !new File(dir5, "model.pte").exists() && !new File(dir5, "model.pte.part").exists());
            } finally { cdnMode = "normal"; deleteTree(dir5); }

            // cancel while a slow transfer is running; the part file stays for the next try
            File dir6 = tmpDir();
            try {
                cdnMode = "slow";
                final AtomicBoolean cancel = new AtomicBoolean(false);
                new Thread(new Runnable() { @Override public void run() { try { Thread.sleep(400); } catch (InterruptedException ignored) { } cancel.set(true); } }).start();
                HfDownloader.Result res = new HfDownloader(client).download("test/repo", "main", sel.files, "pkg", dir6, true, null, cancel);
                eq("cancel", HfDownloader.Status.CANCELLED, res.status);
                check("partial file kept after cancel", new File(dir6, "model.pte.part").isFile() && !new File(dir6, "model.pte").exists());
            } finally { cdnMode = "normal"; deleteTree(dir6); }

            File authDir = tmpDir();
            try {
                List<HfClient.RepoFile> protectedFiles = Arrays.asList(new HfClient.RepoFile("model.pte", 16, ""));
                HfDownloader downloader = new HfDownloader(client);
                HfDownloader.Result noToken = downloader.download("token/repo", "main", protectedFiles, "", authDir, true, null, null);
                HfDownloader.Result noLicense = downloader.download("gated/repo", "main", protectedFiles, "", authDir, true, null, null);
                check("download keeps HTTP 401 for authorization UX", noToken.status == HfDownloader.Status.AUTH && noToken.httpStatus == 401);
                check("download keeps HTTP 403 for authorization UX", noLicense.status == HfDownloader.Status.AUTH && noLicense.httpStatus == 403);
            } finally { deleteTree(authDir); }

            // errors and safety
            File dir7 = tmpDir();
            try {
                List<HfClient.RepoFile> evil = new ArrayList<>();
                evil.add(new HfClient.RepoFile("../evil.pte", 10, ""));
                eq("path traversal refused", HfDownloader.Status.ERROR, new HfDownloader(client).download("test/repo", "main", evil, "", dir7, true, null, null).status);
                List<HfClient.RepoFile> nope = new ArrayList<>();
                nope.add(new HfClient.RepoFile("pkg/missing.pte", 10, ""));
                eq("missing file is NOT_FOUND", HfDownloader.Status.NOT_FOUND, new HfDownloader(client).download("test/repo", "main", nope, "pkg", dir7, true, null, null).status);
                List<HfClient.RepoFile> huge = new ArrayList<>();
                huge.add(new HfClient.RepoFile("pkg/model.pte", Long.MAX_VALUE / 4, ""));
                eq("not enough space", HfDownloader.Status.NO_SPACE, new HfDownloader(client).download("test/repo", "main", huge, "pkg", dir7, true, null, null).status);
                eq("empty list", HfDownloader.Status.ERROR, new HfDownloader(client).download("test/repo", "main", new ArrayList<HfClient.RepoFile>(), "", dir7, true, null, null).status);
            } finally { deleteTree(dir7); }
        } finally {
            server.stop(0);
        }

        List<HfClient.RepoFile> multi = new ArrayList<>();
        multi.add(new HfClient.RepoFile("mobilemoe-s-pte/model.pte", 100, ""));
        multi.add(new HfClient.RepoFile("mobilemoe-s-pte/tokenizer.json", 5, ""));
        multi.add(new HfClient.RepoFile("mobilemoe-l-pte/model.pte", 300, ""));
        multi.add(new HfClient.RepoFile("mobilemoe-l-pte/special_tokens_map.json", 5, ""));
        multi.add(new HfClient.RepoFile("tokenizer.json", 7, ""));
        multi.add(new HfClient.RepoFile("LICENSE", 3, ""));
        multi.add(new HfClient.RepoFile("README.md", 3, ""));
        ModelFiles.Selection l = ModelFiles.recommend(multi, "MobileMoE-L-PTE");
        check("folder matching the repo name wins", l.folder.equals("mobilemoe-l-pte") && l.otherFolders.size() == 1);
        check("root tokenizer and license are added when the folder has none", names(l).contains("tokenizer.json") && names(l).contains("LICENSE") && !names(l).contains("README.md"));
        eq("local folder name", "mobilemoe-l-pte", ModelFiles.localName("facebook/MobileMoE-L-PTE", l.folder));
        eq("local folder name for root models", "MobileMoE-S-PTE", ModelFiles.localName("facebook/MobileMoE-S-PTE", ""));
        check("no pte gives an empty selection", ModelFiles.recommend(Arrays.asList(new HfClient.RepoFile("a.txt", 1, "")), "x").isEmpty());
    }

    static List<String> names(ModelFiles.Selection s) {
        List<String> n = new ArrayList<>();
        for (HfClient.RepoFile f : s.files) n.add(f.name());
        return n;
    }

    public static void main(String[] args) throws Exception {
        tokenTests();
        usageAndCompressionTests();
        toolTests();
        attachmentTests();
        downloadTests();
        System.out.println("passed=" + pass + " failed=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
