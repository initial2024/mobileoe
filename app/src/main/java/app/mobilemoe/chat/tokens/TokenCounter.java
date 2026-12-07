package app.mobilemoe.chat.tokens;

/** Anything that can estimate how many tokens a piece of text will take. */
public interface TokenCounter {
    int count(String text);
}
