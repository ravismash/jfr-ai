package io.github.ravismash.jfrai;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** One tool call. Arguments and results are recorded as sizes only. */
@Name(AiToolCallEvent.NAME)
@Label("AI Tool Call")
@Category({"AI", "Tool"})
@Description("A tool call requested by the model. Has a duration when the tool is wrapped with JfrToolExecutor, else it is an instant event.")
@StackTrace(false)
public class AiToolCallEvent extends Event {
    public static final String NAME = "ai.ToolCall";

    @Label("Tool") public String tool;
    @Label("Tool Call Id") public String toolCallId;
    @Label("Invocation Id") public String invocationId;
    @Label("Argument Characters") public long argumentChars;
    @Label("Result Characters") public long resultChars;
    @Label("Failed") public boolean failed;
    @Label("Error") public String error;
}
