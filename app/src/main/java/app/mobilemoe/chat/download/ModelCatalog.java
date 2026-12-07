package app.mobilemoe.chat.download;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Published Meta revisions and integrity metadata for the Android PTE packages. */
public final class ModelCatalog {
    private ModelCatalog() {}

    public static final class Entry {
        public final String repoId;
        public final String label;
        public final String note;
        public final String revision;
        public final String folder;
        public final long weightBytes;
        /** Conservative available-RAM estimate. Real peak RSS depends on the device and prompt. */
        public final long recommendedAvailableBytes;
        public final String sha256;

        Entry(String variant, String note, String revision, long weightBytes, long ramMiB, String sha256) {
            this.repoId = "facebook/MobileMoE-" + variant + "-PTE";
            this.label = "MobileMoE " + variant;
            this.folder = "mobilemoe-" + variant.toLowerCase(java.util.Locale.ROOT) + "-pte";
            this.note = note;
            this.revision = revision;
            this.weightBytes = weightBytes;
            this.recommendedAvailableBytes = ramMiB * 1024L * 1024L;
            this.sha256 = sha256;
        }

        public List<HfClient.RepoFile> files() {
            return Arrays.asList(
                new HfClient.RepoFile(folder + "/model.pte", weightBytes, sha256),
                new HfClient.RepoFile(folder + "/tokenizer.json", 4247371, "", "1e7e1e7cc032a53424c2dc09c9569c804be9c9b9"),
                new HfClient.RepoFile(folder + "/tokenizer_config.json", 886, "", "60d3538eb169bcbb7c1b61da7c43c9882920288a"),
                new HfClient.RepoFile(folder + "/special_tokens_map.json", 99, "", "2e0cd347855b12c23ad35afce9a5bdbbe6541004")
            );
        }
    }

    public static final List<Entry> ENTRIES = Collections.unmodifiableList(Arrays.asList(
        new Entry("S", "首次使用优先", "70d2722e7b034f7b30cb6a80bc499a0a7d0dce4a",
            953349776L, 1536, "65bb4ba7986b92baa4d49b04ae69be684a41368f1fde34a0fc5105ed61b534fa"),
        new Entry("M", "更大的模型", "24e958a40f07481797dcb02481254cc6b4f6a481",
            2122066832L, 3072, "eadbf042f9d0afc6f3cc18c6abeffc2b441572e2226b5e7b3c449a8eac841410"),
        new Entry("L", "需要最多内存", "038a6845bbd7b8f7169e6198dfa7e59b9540d44a",
            4005626128L, 5120, "03ebc7d35b48c975fc55f3eece416c0a6a29fa99d12659056721a5a54ae78754")
    ));

    public static Entry find(String repoId) {
        for (Entry entry : ENTRIES) if (entry.repoId.equalsIgnoreCase(repoId)) return entry;
        return null;
    }
}
