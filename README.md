# jfr-ai

JDK Flight Recorder events for AI calls in Java. Every LLM call, tool call, guardrail decision and
AI service invocation becomes a JFR event. They sit on the same timeline as GC pauses, thread
pinning and lock waits, in the recorder that is already part of every JVM.

No agent, no collector, no SaaS. Prompt, answer, tool argument and tool result **text is never
recorded**, only sizes, token counts, model names and timings.

## Why

An LLM call that takes 1.2 s is usually blamed on the model. Often the model answered in 250 ms and
the rest was the JVM: a GC pause, a virtual thread pinned by old `synchronized` code, or no free
carrier thread because other calls held all of them. Tracing tools see the slow call. They can't see
why. JFR can.

## Use with LangChain4j

```java
ChatModel model = OpenAiChatModel.builder()
        // ...
        .httpClientBuilder(new JfrHttpClientBuilder())   // optional: splits provider vs network vs JVM time
        .listeners(List.of(new JfrChatModelListener()))
        .build();

Assistant assistant = AiServices.builder(Assistant.class)
        .chatModel(model)
        .tools(new MyTools())
        .registerListeners(new JfrAiServiceListeners().all())
        .build();
```

Record as usual:

```
java -XX:StartFlightRecording=filename=app.jfr,settings=profile -jar app.jar
jfr print --events ai.ChatCall app.jfr
```

Or open `app.jfr` in JDK Mission Control. The events are under the **AI** category.

## Use with Quarkus LangChain4j

Add `jfr-ai-quarkus` and the events are recorded with no code changes. See [quarkus/README.md](quarkus/README.md).

## Events

| Event | What | Duration |
|---|---|---|
| `ai.ChatCall` | provider, requested/response model, messages, prompt chars, tools offered, input/output tokens, finish reason, tool calls requested, answer chars, error type | request to response |
| `ai.ToolCall` | tool, call id, argument/result chars, failed, error type | real duration when the tool is wrapped with `JfrToolExecutor`, else instant |
| `ai.Guardrail` | guardrail, input/output, result, failures, guardrail's own duration | instant |
| `ai.HttpExchange` | method, host, path (never the query string), status, request/response chars, provider processing time from `openai-processing-ms`, streaming: events and time to first event | request sent to response done (only with `JfrHttpClientBuilder`) |
| `ai.Invocation` | service, method, outcome (completed/error/cancelled), parent id | whole AI service call |

All events carry the LangChain4j invocation id, so one request can be followed across model calls,
tools and guardrails.

## Explain slow calls

```
java -cp jfr-ai.jar:<langchain4j jars> io.github.ravismash.jfrai.JfrAiReport app.jfr 400
```

For each AI event slower than the threshold it adds up the JVM time that overlapped it:

- **gc-pause**: stop-the-world GC pauses (`jdk.GCPhasePause`). With `JfrHttpClientBuilder`, a pause that falls
  inside the call's HTTP exchange isn't counted: the thread was only waiting for the provider, so the pause
  didn't slow it. A pause that ends after the reply arrived can still delay the call a little; that part shows
  up as network time.
- **own-pinned**: the calling virtual thread was pinned (`jdk.VirtualThreadPinned`). Same rule as gc-pause:
  with `JfrHttpClientBuilder`, pinning while the thread waits for the reply isn't counted. It can still slow
  other calls, and shows up there as no-free-carrier.
- **lock-wait**: the calling thread waited to enter a monitor (`jdk.JavaMonitorEnter`)
- **no-free-carrier**: other virtual threads held every carrier thread, so this one couldn't run.
  With `JfrHttpClientBuilder`, time inside the call's HTTP exchange isn't counted: a thread waiting for a reply
  isn't ready to run, so it can't be starved. A delay right after the reply arrives shows up as network time.
  Without the HTTP wrapper the report can't tell waiting from starving, so this column is an upper bound.

With `JfrHttpClientBuilder`, gc-pause, own-pinned, lock-wait and no-free-carrier all fall outside the HTTP
exchange, so each one is at most outside-http. They can overlap each other (a GC pause while all carriers
are pinned counts in both), so their sum can still be larger than outside-http.

When the model's HTTP client is wrapped with `JfrHttpClientBuilder`, each slow call also gets a second line:

```
chat       gpt-test                  398 ms | gc-pause    1 | own-pinned    0 | lock-wait    0 | no-free-carrier     0 | jvm   0% [main]
                                            | http   350 = provider   220 + network   130 | outside-http    47
```

- **http**: time inside HTTP exchanges with the provider, on the calling thread
- **provider**: the time the provider says it spent (`openai-processing-ms`; other headers can be set with
  `processingHeaders(...)`). Shown only when the provider sends it
- **network**: http minus provider, so everything the provider didn't count: network, TLS, and queueing in front of the model
- **outside-http**: the rest of the call, spent in the JVM: request building, response parsing, listeners, GC, scheduling

That output is from `OpenAiEndToEndTest`: the real `OpenAiChatModel` and JDK HTTP client against a local server.

Demo output (the fake model always answers in 250 ms; a tool reads a cache under `synchronized`;
a batch job causes GC; 12 requests on virtual threads, 4 carriers, JDK 21):

```
chat       fake-model-1             1243 ms | gc-pause   64 | own-pinned    0 | lock-wait    0 | no-free-carrier   909 | jvm  78% [virtual-36]
invocation SupportBot.answer        1982 ms | gc-pause  100 | own-pinned  120 | lock-wait  480 | no-free-carrier   790 | jvm  75% [virtual-38]
```

Run it yourself: `Demo` in the tests.

## A measured example: an old JDBC driver in a tool

A reproduction, not a production incident. Code: [examples/pinning-jdbc](examples/pinning-jdbc).

A LangChain4j assistant on virtual threads has one tool, `orderStatus`, that queries PostgreSQL over JDBC. The
query takes 300 ms (`pg_sleep` stands in for a slow query). The model is llama3.1:8b on Ollama with 4 parallel
slots (OpenAI-compatible API), and it calls the tool on every request. JDK 21, 24 requests, 8 at a time.
pgjdbc 42.5.x reads the socket inside `synchronized`, so on JDK 21 the tool pins its carrier while it waits for
the database. 42.7.x uses `ReentrantLock` and doesn't pin.

What jfr-ai showed:

- Every tool call on 42.5.6 pinned for about 300 ms (`own-pinned`, 24 `jdk.VirtualThreadPinned` events per run).
  0 on 42.7.4, and 0 on JDK 24 (JEP 491).
- With 2 carrier threads (`-Djdk.virtualThreadScheduler.parallelism=2`, like a 2-vCPU container), 12 of the 24
  requests waited about 300 ms for a free carrier, the same in 3 runs:

```
invocation Assistant.answer         9750 ms | gc-pause    0 | own-pinned  300 | lock-wait    0 | no-free-carrier   301 | jvm   6% [virtual-43]
                                            | http  9139 | outside-http   611
```

  With 42.7.4, or with 42.5.6 on JDK 24, no request waited, and outside-http stayed at about 310-340 ms.
- With the default carriers (10 on this Mac), no request waited and the old driver cost nothing measurable.
  The pinning was there; it just didn't matter.

What jfr-ai can't show: the biggest latency swings in these runs came from Ollama itself. A freshly started
server answered its first batch about 2 s slower, and each later run got faster as its prompt cache warmed up
(prompt tokens evaluated per request fell from 44 to 9). That time is inside the HTTP wait. A first comparison
that always ran the old driver first made the old driver look about 1 s slower per call; running the drivers in
alternating order removed that gap. So alternate the order, and warm the server, before you compare runs.

## Limits (prototype)

- LangChain4j only (1.25.1). Spring AI and Quarkus LangChain4j adapters are next.
- Tool calls have a duration only when wrapped with `JfrToolExecutor`; LangChain4j's `ToolExecutedEvent` has no start time.
- JDK 24+ (JEP 491) no longer pins virtual threads in `synchronized`. Pinning still happens in native
  frames and class initializers, and the report counts those on every JDK. It reads the JDK version from
  the recording: before 24 a virtual thread waiting to enter a monitor also counts as holding a carrier,
  from 24 on it doesn't. The demo's no-free-carrier number comes from `synchronized`, so it shows on JDK 21-23 only.
  GC pause and lock-wait apply on every JDK.
- Streaming models use the same listener, but that path isn't tested yet. `ai.HttpExchange` records streaming
  exchanges with time to first event, but the report only attributes HTTP time on the calling thread, which
  fits blocking calls; a stream finished on another thread isn't counted in the breakdown yet.
- Only `openai-processing-ms` is read by default. Providers that send no processing-time header get http and
  outside-http, but no provider/network split.
- Recording needs the AI events enabled. They are on by default, and `jfr configure` or a custom `.jfc` file can turn them off.

## Build

```
mvn test
```

Java 21+. Apache 2.0.
