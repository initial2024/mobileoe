package app.mobilemoe.chat.attach;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import org.xml.sax.Attributes;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Turns an attached file into plain text for a text-only model: text and code files (with
 * charset detection), HTML, subtitles, CSV, and the zipped office formats (docx, xlsx, pptx,
 * odt, ods, odp). Anything that needs OCR or a vision model (images, video, PDF) is reported as
 * UNSUPPORTED with a code, unless a Plugin is registered for that extension. Pure Java.
 */
public final class AttachmentExtractor {
    public enum Status { OK, UNSUPPORTED, TOO_LARGE, EMPTY, ERROR }

    public static final class Result {
        public final Status status;
        /** text, code, table, document, slides, subtitles, web (only when status is OK). */
        public final String kind;
        /** pdf, image, video, audio, legacy_office, archive, binary, too_large, empty, damaged ... (when not OK). */
        public final String code;
        public final String text;
        /** Characters before any cutting. */
        public final int totalChars;
        public final boolean truncated;
        /** English note for logs; use explain() for user-facing text. */
        public final String note;

        Result(Status status, String kind, String code, String text, int totalChars, boolean truncated, String note) {
            this.status = status;
            this.kind = kind;
            this.code = code;
            this.text = text;
            this.totalChars = totalChars;
            this.truncated = truncated;
            this.note = note;
        }

        public boolean ok() { return status == Status.OK; }

        public static Result ok(String kind, String text, int total, boolean truncated, String note) {
            return new Result(Status.OK, kind, "", text, total, truncated, note);
        }

        public static Result fail(Status status, String code, String note) {
            return new Result(status, "", code, "", 0, false, note);
        }
    }

    /** Hook for formats that need extra libraries, for example OCR for images. */
    public interface Plugin {
        Result extract(String fileName, String mime, byte[] data) throws IOException;
    }

    public static final long MAX_FILE_BYTES = 32L * 1024 * 1024;
    private static final int TEXT_READ_CAP = 8 * 1024 * 1024;
    private static final long ZIP_UNCOMPRESSED_CAP = 64L * 1024 * 1024;
    private static final int ZIP_ENTRY_CAP = 5000;
    private static final int XLSX_MAX_ROWS = 5000;

    private static final Set<String> IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "tif", "tiff", "svg", "ico");
    private static final Set<String> VIDEO = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "flv", "wmv", "m4v", "ts");
    private static final Set<String> AUDIO = setOf("mp3", "wav", "m4a", "aac", "flac", "ogg", "opus", "amr", "wma");
    private static final Set<String> LEGACY = setOf("doc", "xls", "ppt", "rtf", "wps", "pages", "numbers", "key");
    private static final Set<String> ARCHIVE = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "apk");
    private static final Set<String> BINARY = setOf("exe", "dll", "so", "bin", "dat", "db", "sqlite", "class", "jar", "pte", "ptd", "safetensors", "gguf", "onnx");
    private static final Set<String> ZIPPED = setOf("docx", "xlsx", "pptx", "odt", "ods", "odp");
    private static final Set<String> CODE = setOf("py", "js", "ts", "tsx", "jsx", "java", "kt", "kts", "c", "cc", "cpp", "h", "hpp", "cs",
            "go", "rs", "swift", "sh", "bash", "sql", "css", "scss", "json", "jsonl", "xml", "yaml", "yml", "toml", "ini", "cfg",
            "gradle", "rb", "php", "lua", "r", "m", "dart", "tex", "bat", "ps1", "properties", "proto");

    private final Map<String, Plugin> plugins = new HashMap<>();

    public AttachmentExtractor register(String extension, Plugin plugin) {
        plugins.put(extension.toLowerCase(Locale.ROOT), plugin);
        return this;
    }

    /**
     * Reads and converts one file.
     * @param sizeHint size in bytes if known, otherwise -1
     * @param maxChars cap on the returned text (the rest is cut and reported as truncated)
     */
    public Result extract(String fileName, String mime, InputStream in, long sizeHint, int maxChars) {
        String name = fileName == null ? "" : fileName;
        String ext = extensionOf(name);
        String mm = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        try {
            if (sizeHint > MAX_FILE_BYTES) return Result.fail(Status.TOO_LARGE, "too_large", "file is larger than " + (MAX_FILE_BYTES >> 20) + " MB");
            Plugin plugin = plugins.get(ext);
            if (plugin != null) {
                byte[] all = readCapped(in, (int) MAX_FILE_BYTES + 1);
                if (all.length > MAX_FILE_BYTES) return Result.fail(Status.TOO_LARGE, "too_large", "file exceeds the size limit");
                Result extracted = plugin.extract(name, mm, all);
                if (!extracted.ok() || extracted.text.length() <= maxChars) return extracted;
                return Result.ok(extracted.kind, extracted.text.substring(0, Math.max(0, maxChars)),
                        extracted.totalChars, true, extracted.note);
            }
            String unsupported = unsupportedCode(ext, mm);
            if (unsupported != null) return Result.fail(Status.UNSUPPORTED, unsupported, "not supported: " + unsupported);
            if (ZIPPED.contains(ext)) {
                byte[] data = readCapped(in, (int) MAX_FILE_BYTES + 1);
                if (data.length > MAX_FILE_BYTES) return Result.fail(Status.TOO_LARGE, "too_large", "file exceeds the size limit");
                return office(ext, data, maxChars);
            }
            byte[] data = readCapped(in, TEXT_READ_CAP + 1);
            boolean cutByRead = data.length > TEXT_READ_CAP;
            if (cutByRead) data = java.util.Arrays.copyOf(data, TEXT_READ_CAP);
            if (looksBinary(data)) return Result.fail(Status.UNSUPPORTED, "binary", "binary content");
            String text = decode(data);
            String kind = CODE.contains(ext) ? "code" : "text";
            if (ext.equals("html") || ext.equals("htm") || ext.equals("xhtml") || mm.equals("text/html")) {
                text = htmlToText(text.length() > 2_000_000 ? text.substring(0, 2_000_000) : text);
                kind = "web";
            } else if (ext.equals("srt") || ext.equals("vtt")) {
                text = subtitlesToText(text);
                kind = "subtitles";
            } else if (ext.equals("csv") || ext.equals("tsv")) {
                kind = "table";
            }
            return finish(kind, tidy(text), maxChars, cutByRead);
        } catch (IOException | RuntimeException e) {
            return Result.fail(Status.ERROR, "damaged", String.valueOf(e.getMessage()));
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    /** User-facing explanation for a failed result code. */
    public static String explain(String code, boolean chinese) {
        switch (code) {
            case "pdf":
                return chinese ? "PDF 暂时不能直接读取文字。可以把内容复制成文本，或接入 OCR / PDF 解析模块。"
                        : "PDF text extraction is not built in. Copy the text, or plug in an OCR / PDF extractor.";
            case "image":
                return chinese ? "当前的语言模型看不见图片。接入 OCR 后可以提取图片里的文字。"
                        : "The language model cannot see images. With an OCR plugin the text in the picture can be extracted.";
            case "video":
                return chinese ? "模型无法理解视频画面。可以把字幕文件（.srt / .vtt）作为文件一起添加。"
                        : "The model cannot understand video frames. Add the subtitle file (.srt / .vtt) as a file instead.";
            case "audio":
                return chinese ? "暂不支持音频。可以添加转写出来的文字稿。" : "Audio is not supported. Add a transcript instead.";
            case "legacy_office":
                return chinese ? "不支持旧版 Office 格式，请另存为 .docx / .xlsx / .pptx。" : "Old Office formats are not supported; save as .docx / .xlsx / .pptx.";
            case "archive":
                return chinese ? "不支持压缩包，请先解压再添加里面的文件。" : "Archives are not supported; extract them and add the files inside.";
            case "binary":
                return chinese ? "这看起来是二进制文件，不能转成文字。" : "This looks like a binary file and cannot be turned into text.";
            case "too_large":
                return chinese ? "文件太大（上限 32 MB）。" : "The file is too large (limit 32 MB).";
            case "empty":
                return chinese ? "文件里没有可读取的文字。" : "There is no readable text in the file.";
            default:
                return chinese ? "文件读取失败，可能已损坏。" : "The file could not be read; it may be damaged.";
        }
    }

    // ------------------------------------------------------------------ plain text

    private static String unsupportedCode(String ext, String mime) {
        if (ext.equals("pdf") || mime.equals("application/pdf")) return "pdf";
        if (IMAGE.contains(ext) || mime.startsWith("image/")) return "image";
        if (VIDEO.contains(ext) || mime.startsWith("video/")) return "video";
        if (AUDIO.contains(ext) || mime.startsWith("audio/")) return "audio";
        if (LEGACY.contains(ext)) return "legacy_office";
        if (ARCHIVE.contains(ext)) return "archive";
        if (BINARY.contains(ext)) return "binary";
        return null;
    }

    static boolean looksBinary(byte[] d) {
        if (d.length >= 2 && ((d[0] & 0xff) == 0xFF && (d[1] & 0xff) == 0xFE || (d[0] & 0xff) == 0xFE && (d[1] & 0xff) == 0xFF)) return false;
        int n = Math.min(d.length, 8000);
        int control = 0;
        for (int i = 0; i < n; i++) {
            int b = d[i] & 0xff;
            if (b == 0) return true;
            if (b < 9 || (b > 13 && b < 32 && b != 27)) control++;
        }
        return n > 0 && control * 10 > n;
    }

    static String decode(byte[] d) {
        if (d.length >= 3 && (d[0] & 0xff) == 0xEF && (d[1] & 0xff) == 0xBB && (d[2] & 0xff) == 0xBF) {
            return new String(d, 3, d.length - 3, StandardCharsets.UTF_8);
        }
        if (d.length >= 2 && (d[0] & 0xff) == 0xFF && (d[1] & 0xff) == 0xFE) return new String(d, 2, d.length - 2, StandardCharsets.UTF_16LE);
        if (d.length >= 2 && (d[0] & 0xff) == 0xFE && (d[1] & 0xff) == 0xFF) return new String(d, 2, d.length - 2, StandardCharsets.UTF_16BE);
        for (int cut = 0; cut <= 3 && cut < d.length; cut++) {       // the last character may have been cut in half
            String s = strict(d, d.length - cut, StandardCharsets.UTF_8);
            if (s != null) return s;
        }
        String[] guesses = {"GB18030", "Big5", "Shift_JIS", "EUC-KR"};
        for (String g : guesses) {
            if (!Charset.isSupported(g)) continue;
            String s = strict(d, d.length, Charset.forName(g));
            if (s != null) return s;
        }
        return new String(d, StandardCharsets.ISO_8859_1);
    }

    private static String strict(byte[] d, int len, Charset cs) {
        CharsetDecoder dec = cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return dec.decode(ByteBuffer.wrap(d, 0, len)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);");

    static String htmlToText(String html) {
        String s = html;
        s = s.replaceAll("(?is)<(script|style|noscript|template)\\b[^>]*>.*?</\\1\\s*>", " ");
        s = s.replaceAll("(?s)<!--.*?-->", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|li|tr|h[1-6]|section|article|header|footer|table|ul|ol|blockquote|pre)\\s*>", "\n");
        s = s.replaceAll("(?i)<(td|th)\\b[^>]*>", "\t");
        s = s.replaceAll("(?s)<[^>]*>", "");
        s = decodeEntities(s);
        return s;
    }

    static String decodeEntities(String s) {
        Matcher m = ENTITY.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String e = m.group(1);
            String rep;
            if (e.charAt(0) == '#') {
                try {
                    int cp = e.charAt(1) == 'x' || e.charAt(1) == 'X' ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                    rep = Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : m.group();
                } catch (NumberFormatException ex) {
                    rep = m.group();
                }
            } else {
                switch (e) {
                    case "amp": rep = "&"; break;
                    case "lt": rep = "<"; break;
                    case "gt": rep = ">"; break;
                    case "quot": rep = "\""; break;
                    case "apos": rep = "'"; break;
                    case "nbsp": rep = " "; break;
                    case "copy": rep = "(c)"; break;
                    case "reg": rep = "(R)"; break;
                    case "hellip": rep = "..."; break;
                    case "mdash": rep = "\u2014"; break;
                    case "ndash": rep = "\u2013"; break;
                    case "lsquo": rep = "\u2018"; break;
                    case "rsquo": rep = "\u2019"; break;
                    case "ldquo": rep = "\u201c"; break;
                    case "rdquo": rep = "\u201d"; break;
                    case "bull": rep = "\u2022"; break;
                    case "middot": rep = "\u00b7"; break;
                    case "times": rep = "\u00d7"; break;
                    case "divide": rep = "\u00f7"; break;
                    default: rep = m.group();
                }
            }
            m.appendReplacement(out, Matcher.quoteReplacement(rep));
        }
        m.appendTail(out);
        return out.toString();
    }

    static String subtitlesToText(String s) {
        StringBuilder b = new StringBuilder();
        for (String line : s.replace("\r", "").split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.equals("WEBVTT") || t.startsWith("WEBVTT ") || t.startsWith("NOTE ") || t.equals("NOTE") || t.startsWith("STYLE")) continue;
            if (t.matches("\\d+")) continue;
            if (t.contains("-->")) continue;
            t = t.replaceAll("<[^>]+>", "").replaceAll("\\{\\\\an?\\d+\\}", "").trim();
            if (t.isEmpty()) continue;
            b.append(t).append('\n');
        }
        return b.toString();
    }

    /** Normalises line endings and whitespace so the text costs fewer tokens. */
    static String tidy(String text) {
        String s = text.replace("\uFEFF", "").replace("\u0000", "").replace("\r\n", "\n").replace('\r', '\n');
        s = s.replaceAll("[ \\u00a0]+\\n", "\n").replaceAll("\\t+\\n", "\n").replaceAll("\\n{3,}", "\n\n");
        return s.trim();
    }

    private static Result finish(String kind, String text, int maxChars, boolean cutByRead) {
        if (text.isEmpty()) return Result.fail(Status.EMPTY, "empty", "no text");
        int total = text.length();
        boolean truncated = cutByRead;
        if (maxChars > 0 && total > maxChars) {
            int end = maxChars;
            if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            text = text.substring(0, end);
            truncated = true;
        }
        return Result.ok(kind, text, total, truncated, truncated ? "text was cut" : "");
    }

    // ------------------------------------------------------------------ zipped office formats

    private Result office(String ext, byte[] data, int maxChars) throws IOException {
        int build = maxChars > 0 ? Math.max(maxChars * 2, 20000) : 400000;
        String kind;
        String text;
        switch (ext) {
            case "docx": {
                Map<String, byte[]> z = unzip(data, new NameFilter() {
                    @Override public boolean keep(String n) { return n.equals("word/document.xml"); }
                });
                byte[] doc = z.get("word/document.xml");
                if (doc == null) return Result.fail(Status.ERROR, "damaged", "word/document.xml missing");
                StringBuilder out = new StringBuilder();
                parseXml(doc, new DocxHandler(out, build));
                text = out.toString();
                kind = "document";
                break;
            }
            case "xlsx":
                text = xlsx(data, build);
                kind = "table";
                break;
            case "pptx":
                text = pptx(data, build);
                kind = "slides";
                break;
            default: {
                Map<String, byte[]> z = unzip(data, new NameFilter() {
                    @Override public boolean keep(String n) { return n.equals("content.xml"); }
                });
                byte[] doc = z.get("content.xml");
                if (doc == null) return Result.fail(Status.ERROR, "damaged", "content.xml missing");
                StringBuilder out = new StringBuilder();
                parseXml(doc, new OdfHandler(out, build));
                text = out.toString();
                kind = ext.equals("ods") ? "table" : ext.equals("odp") ? "slides" : "document";
            }
        }
        return finish(kind, tidy(text), maxChars, false);
    }

    private interface NameFilter { boolean keep(String name); }

    private static Map<String, byte[]> unzip(byte[] data, NameFilter filter) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        long total = 0;
        int entries = 0;
        byte[] buf = new byte[16384];
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if (++entries > ZIP_ENTRY_CAP) throw new IOException("too many entries in the archive");
                if (e.isDirectory()) continue;
                boolean keep = filter.keep(e.getName());
                ByteArrayOutputStream bos = keep ? new ByteArrayOutputStream() : null;
                int n;
                while ((n = zin.read(buf)) != -1) {
                    total += n;
                    if (total > ZIP_UNCOMPRESSED_CAP) throw new IOException("archive expands to too much data");
                    if (bos != null) bos.write(buf, 0, n);
                }
                if (bos != null) out.put(e.getName(), bos.toByteArray());
            }
        }
        return out;
    }

    private static String xlsx(byte[] data, final int build) throws IOException {
        Map<String, byte[]> z = unzip(data, new NameFilter() {
            @Override public boolean keep(String n) {
                return n.equals("xl/workbook.xml") || n.equals("xl/sharedStrings.xml") || (n.startsWith("xl/worksheets/sheet") && n.endsWith(".xml"));
            }
        });
        List<String> shared = new ArrayList<>();
        if (z.containsKey("xl/sharedStrings.xml")) parseXml(z.get("xl/sharedStrings.xml"), new SharedStringsHandler(shared));
        List<String> names = new ArrayList<>();
        if (z.containsKey("xl/workbook.xml")) parseXml(z.get("xl/workbook.xml"), new SheetNamesHandler(names));
        List<String> sheetFiles = new ArrayList<>();
        for (String k : z.keySet()) if (k.startsWith("xl/worksheets/sheet")) sheetFiles.add(k);
        Collections.sort(sheetFiles, new Comparator<String>() {
            @Override public int compare(String a, String b) { return Integer.compare(numberIn(a), numberIn(b)); }
        });
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < sheetFiles.size() && out.length() < build; i++) {
            out.append("## ").append(i < names.size() ? names.get(i) : "Sheet " + (i + 1)).append('\n');
            parseXml(z.get(sheetFiles.get(i)), new SheetHandler(shared, out, build));
            out.append('\n');
        }
        return out.toString();
    }

    private static String pptx(byte[] data, final int build) throws IOException {
        Map<String, byte[]> z = unzip(data, new NameFilter() {
            @Override public boolean keep(String n) { return n.startsWith("ppt/slides/slide") && n.endsWith(".xml"); }
        });
        List<String> slides = new ArrayList<>(z.keySet());
        Collections.sort(slides, new Comparator<String>() {
            @Override public int compare(String a, String b) { return Integer.compare(numberIn(a), numberIn(b)); }
        });
        StringBuilder out = new StringBuilder();
        for (String s : slides) {
            if (out.length() >= build) break;
            out.append("--- Slide ").append(numberIn(s)).append(" ---\n");
            parseXml(z.get(s), new SlideHandler(out, build));
            out.append('\n');
        }
        return out.toString();
    }

    private static int numberIn(String name) {
        Matcher m = Pattern.compile("(\\d+)(?!.*\\d)").matcher(name);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static String local(String qName) {
        int c = qName.indexOf(':');
        return c < 0 ? qName : qName.substring(c + 1);
    }

    private static final class StopParsing extends SAXException {
        private static final long serialVersionUID = 1L;

        StopParsing() { super("enough text"); }
    }

    private static void parseXml(byte[] xml, DefaultHandler handler) throws IOException {
        try {
            SAXParserFactory f = SAXParserFactory.newInstance();
            f.setNamespaceAware(false);
            try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) { }
            try { f.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) { }
            try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignored) { }
            SAXParser p = f.newSAXParser();
            XMLReader r = p.getXMLReader();
            r.setEntityResolver(new EntityResolver() {
                @Override public InputSource resolveEntity(String publicId, String systemId) {
                    return new InputSource(new StringReader(""));
                }
            });
            r.setContentHandler(handler);
            r.parse(new InputSource(new ByteArrayInputStream(xml)));
        } catch (StopParsing e) {
            // intentional: the text cap was reached
        } catch (SAXException | ParserConfigurationException e) {
            throw new IOException("XML could not be read: " + e.getMessage());
        }
    }

    private static final class DocxHandler extends DefaultHandler {
        private final StringBuilder out;
        private final int cap;
        private boolean inT;
        private int inTabs;

        DocxHandler(StringBuilder out, int cap) { this.out = out; this.cap = cap; }

        @Override public void startElement(String uri, String ln, String qName, Attributes a) throws SAXException {
            String n = local(qName);
            if (n.equals("t")) inT = true;
            else if (n.equals("tabs")) inTabs++;
            else if (n.equals("tab") && inTabs == 0) out.append('\t');
            else if (n.equals("br") || n.equals("cr")) out.append('\n');
        }

        @Override public void endElement(String uri, String ln, String qName) throws SAXException {
            String n = local(qName);
            if (n.equals("t")) inT = false;
            else if (n.equals("tabs")) inTabs--;
            else if (n.equals("p") || n.equals("tr")) out.append('\n');
            else if (n.equals("tc")) out.append('\t');
            if (out.length() >= cap) throw new StopParsing();
        }

        @Override public void characters(char[] ch, int s, int l) { if (inT) out.append(ch, s, l); }
    }

    private static final class SlideHandler extends DefaultHandler {
        private final StringBuilder out;
        private final int cap;
        private boolean inT;

        SlideHandler(StringBuilder out, int cap) { this.out = out; this.cap = cap; }

        @Override public void startElement(String uri, String ln, String qName, Attributes a) {
            if (local(qName).equals("t")) inT = true;
        }

        @Override public void endElement(String uri, String ln, String qName) throws SAXException {
            String n = local(qName);
            if (n.equals("t")) inT = false;
            else if (n.equals("p")) out.append('\n');
            if (out.length() >= cap) throw new StopParsing();
        }

        @Override public void characters(char[] ch, int s, int l) { if (inT) out.append(ch, s, l); }
    }

    private static final class OdfHandler extends DefaultHandler {
        private final StringBuilder out;
        private final int cap;

        OdfHandler(StringBuilder out, int cap) { this.out = out; this.cap = cap; }

        @Override public void startElement(String uri, String ln, String qName, Attributes a) {
            String n = local(qName);
            if (n.equals("tab")) out.append('\t');
            else if (n.equals("line-break")) out.append('\n');
            else if (n.equals("s")) {
                int c = 1;
                try { String v = a.getValue("text:c"); if (v != null) c = Integer.parseInt(v); } catch (NumberFormatException ignored) { }
                for (int i = 0; i < Math.min(c, 50); i++) out.append(' ');
            }
        }

        @Override public void endElement(String uri, String ln, String qName) throws SAXException {
            String n = local(qName);
            if (n.equals("p") || n.equals("h") || n.equals("table-row")) out.append('\n');
            else if (n.equals("table-cell")) out.append('\t');
            if (out.length() >= cap) throw new StopParsing();
        }

        @Override public void characters(char[] ch, int s, int l) { out.append(ch, s, l); }
    }

    private static final class SharedStringsHandler extends DefaultHandler {
        private final List<String> list;
        private StringBuilder cur;
        private boolean inT;
        private int inPhonetic;

        SharedStringsHandler(List<String> list) { this.list = list; }

        @Override public void startElement(String uri, String ln, String qName, Attributes a) {
            String n = local(qName);
            if (n.equals("si")) cur = new StringBuilder();
            else if (n.equals("rPh")) inPhonetic++;
            else if (n.equals("t")) inT = true;
        }

        @Override public void endElement(String uri, String ln, String qName) {
            String n = local(qName);
            if (n.equals("si")) { list.add(cur == null ? "" : cur.toString()); cur = null; }
            else if (n.equals("rPh")) inPhonetic--;
            else if (n.equals("t")) inT = false;
        }

        @Override public void characters(char[] ch, int s, int l) { if (inT && inPhonetic == 0 && cur != null) cur.append(ch, s, l); }
    }

    private static final class SheetNamesHandler extends DefaultHandler {
        private final List<String> names;

        SheetNamesHandler(List<String> names) { this.names = names; }

        @Override public void startElement(String uri, String ln, String qName, Attributes a) {
            if (local(qName).equals("sheet")) {
                String n = a.getValue("name");
                names.add(n == null ? "Sheet " + (names.size() + 1) : n);
            }
        }
    }

    private static final class SheetHandler extends DefaultHandler {
        private final List<String> shared;
        private final StringBuilder out;
        private final int cap;
        private List<String> row = new ArrayList<>();
        private String cellType;
        private int col;
        private StringBuilder val = new StringBuilder();
        private boolean inV, inIs, inT;
        private int rows;

        SheetHandler(List<String> shared, StringBuilder out, int cap) { this.shared = shared; this.out = out; this.cap = cap; }

        @Override public void startElement(String uri, String ln, String qName, Attributes a) {
            String n = local(qName);
            if (n.equals("row")) row = new ArrayList<>();
            else if (n.equals("c")) {
                cellType = a.getValue("t");
                String r = a.getValue("r");
                col = r == null ? row.size() : columnIndex(r);
                val = new StringBuilder();
            } else if (n.equals("v")) inV = true;
            else if (n.equals("is")) inIs = true;
            else if (n.equals("t") && inIs) inT = true;
        }

        @Override public void endElement(String uri, String ln, String qName) throws SAXException {
            String n = local(qName);
            if (n.equals("v")) inV = false;
            else if (n.equals("is")) inIs = false;
            else if (n.equals("t")) inT = false;
            else if (n.equals("c")) {
                String text = resolve();
                while (row.size() < col) row.add("");
                if (row.size() == col) row.add(text); else row.set(col, text);
            } else if (n.equals("row")) {
                int end = row.size();
                while (end > 0 && row.get(end - 1).isEmpty()) end--;
                if (end > 0) {
                    for (int i = 0; i < end; i++) {
                        if (i > 0) out.append('\t');
                        out.append(row.get(i).replace('\t', ' ').replace('\n', ' '));
                    }
                    out.append('\n');
                }
                if (++rows >= XLSX_MAX_ROWS || out.length() >= cap) throw new StopParsing();
            }
        }

        @Override public void characters(char[] ch, int s, int l) { if (inV || (inIs && inT)) val.append(ch, s, l); }

        private String resolve() {
            String v = val.toString();
            if ("s".equals(cellType)) {
                try {
                    int i = Integer.parseInt(v.trim());
                    return i >= 0 && i < shared.size() ? shared.get(i) : "";
                } catch (NumberFormatException e) {
                    return "";
                }
            }
            if ("b".equals(cellType)) return v.trim().equals("1") ? "TRUE" : "FALSE";
            return v;
        }

        private static int columnIndex(String ref) {
            int c = 0;
            for (int i = 0; i < ref.length(); i++) {
                char ch = ref.charAt(i);
                if (ch >= 'A' && ch <= 'Z') c = c * 26 + (ch - 'A' + 1);
                else if (ch >= 'a' && ch <= 'z') c = c * 26 + (ch - 'a' + 1);
                else break;
            }
            return Math.max(0, c - 1);
        }
    }

    // ------------------------------------------------------------------ helpers

    static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        String e = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return e.length() <= 10 && e.indexOf('/') < 0 ? e : "";
    }

    private static Set<String> setOf(String... v) {
        Set<String> s = new HashSet<>();
        Collections.addAll(s, v);
        return s;
    }

    private static byte[] readCapped(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(limit, 65536));
        byte[] buf = new byte[16384];
        int n;
        while (bos.size() < limit && (n = in.read(buf, 0, Math.min(buf.length, limit - bos.size()))) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
