package app.mobilemoe.chat.tokens;

/** The template pieces the Java helpers need; mirrors data.TemplateSpec so the helpers stay independent of it. */
public final class PromptFormat {
    public final String bos;
    public final String systemPrefix;
    public final String systemSuffix;
    public final String userPrefix;
    public final String userSuffix;
    public final String assistantPrefix;
    public final String assistantSuffix;
    public final String generationPrefix;

    public PromptFormat(String bos, String systemPrefix, String systemSuffix, String userPrefix, String userSuffix,
                        String assistantPrefix, String assistantSuffix, String generationPrefix) {
        this.bos = nz(bos);
        this.systemPrefix = nz(systemPrefix);
        this.systemSuffix = nz(systemSuffix);
        this.userPrefix = nz(userPrefix);
        this.userSuffix = nz(userSuffix);
        this.assistantPrefix = nz(assistantPrefix);
        this.assistantSuffix = nz(assistantSuffix);
        this.generationPrefix = nz(generationPrefix);
    }

    private static String nz(String s) { return s == null ? "" : s; }

    public String system(String text) { return systemPrefix + text + systemSuffix; }

    public String user(String text) { return userPrefix + text + userSuffix; }

    public String assistant(String text) { return assistantPrefix + text + assistantSuffix; }
}
