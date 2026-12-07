package app.mobilemoe.chat.download;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Chooses which repository files make up one runnable model package. Pure Java. */
public final class ModelFiles {
    private ModelFiles() {}

    public static final class Selection {
        public final List<HfClient.RepoFile> files;
        /** Repository folder the model files came from ("" = repository root); pass it as stripPrefix. */
        public final String folder;
        /** Other folders that also contain .pte files (the choice was ambiguous if this is not empty). */
        public final List<String> otherFolders;

        Selection(List<HfClient.RepoFile> files, String folder, List<String> otherFolders) {
            this.files = files;
            this.folder = folder;
            this.otherFolders = otherFolders;
        }

        public boolean isEmpty() { return files.isEmpty(); }

        public long totalBytes() {
            long t = 0;
            for (HfClient.RepoFile f : files) t += Math.max(0, f.size);
            return t;
        }
    }

    private static boolean isTokenizer(String name) {
        return name.equals("tokenizer.json") || name.equals("tokenizer.model") || name.equals("tokenizer.bin")
                || name.equals("tekken.json") || name.equals("tokenizer_config.json") || name.equals("special_tokens_map.json");
    }

    public static boolean isMainTokenizer(String name) {
        return name.equals("tokenizer.json") || name.equals("tokenizer.model") || name.equals("tokenizer.bin") || name.equals("tekken.json");
    }

    private static boolean wanted(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".pte") || n.endsWith(".ptd") || isTokenizer(n) || n.equals("config.json")
                || n.equals("generation_config.json") || n.equals("chat_template.jinja") || n.equals("chat_template.json")
                || n.startsWith("license") || n.startsWith("notice");
    }

    private static boolean hasName(List<HfClient.RepoFile> files, String name) {
        for (HfClient.RepoFile f : files) if (f.name().equalsIgnoreCase(name)) return true;
        return false;
    }

    private static String dirOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }

    private static String norm(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toLowerCase(Locale.ROOT).toCharArray()) if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) b.append(c);
        return b.toString();
    }

    /**
     * The files needed to run one model: the .pte (and .ptd) files of one folder, the tokenizer and config
     * files next to them (or in the repository root), and license files. If several folders hold a .pte, the
     * one whose name matches the repository name wins.
     */
    public static Selection recommend(List<HfClient.RepoFile> all, String repoName) {
        Map<String, List<HfClient.RepoFile>> byDir = new LinkedHashMap<>();
        for (HfClient.RepoFile f : all) {
            if (!wanted(f.name())) continue;
            String d = dirOf(f.path);
            List<HfClient.RepoFile> l = byDir.get(d);
            if (l == null) {
                l = new ArrayList<>();
                byDir.put(d, l);
            }
            l.add(f);
        }
        List<String> pteDirs = new ArrayList<>();
        for (Map.Entry<String, List<HfClient.RepoFile>> e : byDir.entrySet()) {
            for (HfClient.RepoFile f : e.getValue()) {
                if (f.name().toLowerCase(Locale.ROOT).endsWith(".pte")) {
                    pteDirs.add(e.getKey());
                    break;
                }
            }
        }
        if (pteDirs.isEmpty()) return new Selection(new ArrayList<HfClient.RepoFile>(), "", new ArrayList<String>());

        String chosen = pteDirs.get(0);
        String want = norm(repoName == null ? "" : repoName);
        for (String d : pteDirs) {
            int slash = d.lastIndexOf('/');
            if (norm(slash < 0 ? d : d.substring(slash + 1)).equals(want)) {
                chosen = d;
                break;
            }
        }
        List<HfClient.RepoFile> files = new ArrayList<>(byDir.get(chosen));
        boolean hasTokenizer = false;
        for (HfClient.RepoFile f : files) if (isMainTokenizer(f.name().toLowerCase(Locale.ROOT))) hasTokenizer = true;
        if (!hasTokenizer && byDir.containsKey("") && !chosen.isEmpty()) {
            for (HfClient.RepoFile f : byDir.get("")) {
                String n = f.name().toLowerCase(Locale.ROOT);
                if ((isTokenizer(n) || n.startsWith("license")) && !hasName(files, f.name())) files.add(f);
            }
        }
        List<String> others = new ArrayList<>();
        for (String d : pteDirs) if (!d.equals(chosen)) others.add(d);
        return new Selection(files, chosen, others);
    }

    /** A folder name for the downloaded model: the model folder name, or the repository name for a root-level model. */
    public static String localName(String repoId, String folder) {
        String base = folder == null || folder.isEmpty() ? repoId.substring(repoId.indexOf('/') + 1) : folder.substring(folder.lastIndexOf('/') + 1);
        StringBuilder b = new StringBuilder();
        for (char c : base.toCharArray()) {
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            b.append(ok ? c : '_');
        }
        String r = b.toString();
        while (r.startsWith(".")) r = r.substring(1);
        return r.isEmpty() ? "model" : r;
    }
}
