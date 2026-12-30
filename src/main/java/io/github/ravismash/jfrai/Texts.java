package io.github.ravismash.jfrai;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;

import java.util.List;

/** Counts text sizes. Nothing here keeps the text itself. */
final class Texts {
    private Texts() {}

    static long chars(List<ChatMessage> messages) {
        if (messages == null) return 0;
        long total = 0;
        for (ChatMessage m : messages) total += chars(m);
        return total;
    }

    static long chars(ChatMessage m) {
        if (m instanceof SystemMessage s) return len(s.text());
        if (m instanceof AiMessage a) return len(a.text());
        if (m instanceof ToolExecutionResultMessage t) return len(t.text());
        if (m instanceof UserMessage u) {
            long total = 0;
            for (Content c : u.contents()) {
                if (c instanceof TextContent t) total += len(t.text());
            }
            return total;
        }
        return 0;
    }

    static long len(String s) {
        return s == null ? 0 : s.length();
    }

    /** Error type only: provider messages can echo prompt text, so they are left out. */
    static String errorType(Throwable t) {
        return t == null ? null : t.getClass().getName();
    }

    static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
