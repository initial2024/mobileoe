package app.mobilemoe.chat.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.mobilemoe.chat.util.MiniJson;

/**
 * Prompt-based tool calling for models without a native tool format. The model is told to answer
 * with one {@code <tool_call>{...}</tool_call>} block; the app runs the tool and sends the result
 * back as the next user message. Small models follow this only unreliably, so keep it optional.
 * Pure Java.
 */
public final class ToolRegistry {
    public static final String OPEN = "<tool_call>";
    public static final String CLOSE = "</tool_call>";

    private final Map<String, Tool> tools = new LinkedHashMap<>();

    public ToolRegistry register(Tool t) {
        tools.put(t.name(), t);
        return this;
    }

    public Tool get(String name) { return name == null ? null : tools.get(name.trim()); }

    public List<Tool> all() { return new ArrayList<>(tools.values()); }

    public List<String> names() { return new ArrayList<>(tools.keySet()); }

    public boolean isEmpty() { return tools.isEmpty(); }

    /** Instructions to append to the system prompt while tools are enabled. */
    public String systemSection() {
        StringBuilder b = new StringBuilder();
        b.append("You can call tools when they help. To call a tool, reply with exactly one tool call and nothing after it, in this format:\n");
        b.append(OPEN).append("{\"name\": \"TOOL_NAME\", \"arguments\": {\"ARGUMENT\": \"VALUE\"}}").append(CLOSE).append('\n');
        b.append("The tool result will be given to you in the next message; then answer the user using it. ");
        b.append("If no tool is needed, just answer normally. Never invent tool results.\n\nAvailable tools:\n");
        for (Tool t : tools.values()) {
            b.append("- ").append(t.name()).append(": ").append(t.description())
                    .append(" Arguments: ").append(t.parameters()).append('\n');
        }
        return b.toString().trim();
    }

    /** Stop strings to add to the runner request so generation ends right after the call. */
    public static String[] stops() { return new String[]{CLOSE}; }

    /**
     * Finds a tool call in the model output (the last one if there are several).
     * @return null if the output contains no tool call at all
     */
    public static ToolCall parseCall(String output) {
        if (output == null) return null;
        int open = output.lastIndexOf(OPEN);
        String before;
        String json;
        if (open >= 0) {
            before = output.substring(0, open);
            String rest = output.substring(open + OPEN.length());
            int close = rest.indexOf(CLOSE);
            if (close >= 0) rest = rest.substring(0, close);
            json = firstJsonObject(rest);
            if (json == null) return ToolCall.invalid(before, "the tool call is not valid JSON");
        } else {
            // models sometimes drop the tags: accept a bare object that has a name and arguments
            String trimmed = output.trim();
            int brace = trimmed.indexOf('{');
            if (brace < 0 || !trimmed.contains("\"name\"")
                    || !(trimmed.contains("\"arguments\"") || trimmed.contains("\"parameters\""))) {
                return null;
            }
            json = firstJsonObject(trimmed.substring(brace));
            if (json == null) return null;
            before = trimmed.substring(0, brace);
        }
        Object parsed;
        try {
            parsed = MiniJson.parse(json);
        } catch (IllegalArgumentException e) {
            return ToolCall.invalid(before, "the tool call is not valid JSON (" + e.getMessage() + ")");
        }
        if (!(parsed instanceof Map)) return ToolCall.invalid(before, "the tool call must be a JSON object");
        Map<?, ?> m = (Map<?, ?>) parsed;
        Object name = m.get("name");
        if (name == null) name = m.get("tool");
        if (!(name instanceof String) || ((String) name).trim().isEmpty()) {
            return ToolCall.invalid(before, "the tool call has no \"name\"");
        }
        Object args = m.get("arguments");
        if (args == null) args = m.get("parameters");
        if (args == null) args = m.get("args");
        Map<String, Object> argMap = new LinkedHashMap<>();
        if (args instanceof String) {
            try {
                args = MiniJson.parse((String) args);
            } catch (IllegalArgumentException e) {
                return ToolCall.invalid(before, "\"arguments\" must be a JSON object");
            }
        }
        if (args instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) args).entrySet()) argMap.put(String.valueOf(e.getKey()), e.getValue());
        } else if (args != null) {
            return ToolCall.invalid(before, "\"arguments\" must be a JSON object");
        }
        return new ToolCall(((String) name).trim(), argMap, json, before, null);
    }

    /** The visible answer text without the tool call, for display. */
    public static String textBeforeCall(String output) {
        if (output == null) return "";
        int open = output.lastIndexOf(OPEN);
        return (open >= 0 ? output.substring(0, open) : output).trim();
    }

    /** First balanced {...} in s (strings and escapes respected); missing closing braces are added. */
    static String firstJsonObject(String s) {
        int start = s.indexOf('{');
        if (start < 0) return null;
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (escape) escape = false;
                else if (c == '\\') escape = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return s.substring(start, i + 1);
            }
        }
        if (inString || depth <= 0) return null;
        StringBuilder b = new StringBuilder(s.substring(start).trim());
        for (int i = 0; i < depth; i++) b.append('}');
        return b.toString();
    }
}
