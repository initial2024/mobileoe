package app.mobilemoe.chat.tools;

import java.util.Map;

/** A tool the model may call. Implementations must be safe to run on a background thread. */
public interface Tool {
    /** Identifier the model writes in the call, for example "calculator". */
    String name();

    /** One English sentence: what the tool does. */
    String description();

    /** The expected arguments as a short JSON-like hint, for example {"expression": "string"}. */
    String parameters();

    /** @throws Exception any failure; its message is handed back to the model as the tool result */
    String run(Map<String, Object> args) throws Exception;
}
