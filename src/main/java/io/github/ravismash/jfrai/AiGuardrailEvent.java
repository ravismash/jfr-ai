package io.github.ravismash.jfrai;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/** One guardrail decision. LangChain4j reports the guardrail's own duration, kept in guardrailDuration. */
@Name(AiGuardrailEvent.NAME)
@Label("AI Guardrail")
@Category({"AI", "Guardrail"})
@Description("An input or output guardrail decision.")
@StackTrace(false)
public class AiGuardrailEvent extends Event {
    public static final String NAME = "ai.Guardrail";

    @Label("Guardrail") public String guardrail;
    @Label("Kind") public String kind;
    @Label("Result") public String result;
    @Label("Failures") public int failures;
    @Label("Invocation Id") public String invocationId;
    @Label("Guardrail Duration") @Timespan(Timespan.NANOSECONDS) public long guardrailDuration;
}
