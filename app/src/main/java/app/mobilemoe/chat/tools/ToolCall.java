package app.mobilemoe.chat.tools;

import java.util.LinkedHashMap;
import java.util.Map;

/** A tool call found in the model's output. */
public final class ToolCall {
    public final String name;
    public final Map<String, Object> arguments;
    public final String rawJson;
    /** Text the model wrote before the call (may be empty). */
    public final String before;
    /** Non-null when the output looked like a tool call but could not be understood. */
    public final String error;

    ToolCall(String name, Map<String, Object> arguments, String rawJson, String before, String error) {
        this.name = name;
        this.arguments = arguments;
        this.rawJson = rawJson;
        this.before = before;
        this.error = error;
    }

    static ToolCall invalid(String before, String error) {
        return new ToolCall("", new LinkedHashMap<String, Object>(), "", before, error);
    }
}
