package bench;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.DefaultToolExecutor;
import dev.langchain4j.service.tool.ToolExecutor;
import io.github.ravismash.jfrai.JfrAiServiceListeners;
import io.github.ravismash.jfrai.JfrChatModelListener;
import io.github.ravismash.jfrai.JfrHttpClientBuilder;
import io.github.ravismash.jfrai.JfrToolExecutor;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.concurrent.*;

/**
 * A support assistant on virtual threads whose tool looks up an order in PostgreSQL over JDBC.
 * The query takes about 300 ms (pg_sleep stands in for a slow query). A real model (Ollama, OpenAI-compatible
 * API) decides to call the tool. Run it twice: pgjdbc 42.5.x (synchronized around socket I/O, pins
 * virtual threads on JDK 21-23) and 42.7.x (ReentrantLock, doesn't pin).
 *
 * args: requests concurrency
 * -Djdbc=jdbc:postgresql://localhost:5432/postgres -Duser=... -Dpassword=... -Dmodel=llama3.1:8b
 */
public class PinBench {

    interface Assistant {
        String answer(String question);
    }

    public static class Orders {
        static final String URL = System.getProperty("jdbc", "jdbc:postgresql://localhost:5432/postgres");

        @Tool("Look up the shipping status of an order by its id")
        public String orderStatus(@P("order id, like A-1042") String orderId) throws Exception {
            try (Connection c = DriverManager.getConnection(URL, System.getProperty("user", System.getProperty("user.name")), System.getProperty("password", ""));
                 PreparedStatement ps = c.prepareStatement(
                         "select pg_sleep(" + System.getProperty("querySec", "0.3") + "), 'shipped on ' || (current_date - 2) || ', order ' || ?")) {
                ps.setString(1, orderId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getString(2);
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        int requests = Integer.parseInt(args[0]);
        int concurrency = Integer.parseInt(args[1]);
        System.out.println("java " + Runtime.version() + ", pgjdbc " + org.postgresql.Driver.class.getPackage().getImplementationVersion()
                + ", carriers " + System.getProperty("jdk.virtualThreadScheduler.parallelism", "default=" + Runtime.getRuntime().availableProcessors()));

        OpenAiChatModel chat = OpenAiChatModel.builder()
                .baseUrl(System.getProperty("baseUrl", "http://localhost:11434/v1"))
                .apiKey("ollama")
                .modelName(System.getProperty("model", "llama3.1:8b"))
                .maxTokens(60)
                .temperature(0.0)
                .httpClientBuilder(new JfrHttpClientBuilder())
                .listeners(List.of(new JfrChatModelListener()))
                .build();
        Orders orders = new Orders();
        Map<ToolSpecification, ToolExecutor> tools = new LinkedHashMap<>();
        for (var m : Orders.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(Tool.class)) {
                tools.put(ToolSpecifications.toolSpecificationFrom(m), JfrToolExecutor.wrap(new DefaultToolExecutor(orders, m)));
            }
        }
        Assistant assistant = AiServices.builder(Assistant.class)
                .chatModel(chat)
                .tools(tools)
                .registerListeners(new JfrAiServiceListeners().all())
                .build();

        System.out.println("warm-up: " + assistant.answer("What is the status of order A-1000?"));

        List<Long> lat = Collections.synchronizedList(new ArrayList<>());
        Semaphore permits = new Semaphore(concurrency);
        long t0 = System.nanoTime();
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                int q = 1001 + i;
                permits.acquire();
                vt.submit(() -> {
                    try {
                        long s = System.nanoTime();
                        assistant.answer("What is the status of order A-" + q + "?");
                        lat.add((System.nanoTime() - s) / 1_000_000);
                    } catch (Throwable t) {
                        System.out.println("request failed: " + t);
                    } finally { permits.release(); }
                });
            }
        }
        long wall = (System.nanoTime() - t0) / 1_000_000;
        List<Long> s = new ArrayList<>(lat);
        Collections.sort(s);
        System.out.printf("requests=%d ok=%d conc=%d wall=%d ms p50=%d p95=%d max=%d ms%n",
                requests, s.size(), concurrency, wall, pct(s, 50), pct(s, 95), s.isEmpty() ? -1 : s.get(s.size() - 1));
    }

    static long pct(List<Long> s, int p) {
        if (s.isEmpty()) return -1;
        return s.get(Math.min(s.size() - 1, (int) Math.ceil(p / 100.0 * s.size()) - 1));
    }
}
