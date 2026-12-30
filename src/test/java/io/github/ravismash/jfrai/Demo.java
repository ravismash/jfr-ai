package io.github.ravismash.jfrai;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.service.AiServices;
import jdk.jfr.Recording;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A small "support bot" on virtual threads. One tool reads a legacy cache guarded by synchronized,
 * which pins virtual threads; a batch job allocates hard enough to cause GC pauses.
 * Writes demo.jfr and prints which slow AI calls the JVM, not the model, made slow.
 */
public class Demo {

    interface SupportBot {
        String answer(String question);
    }

    static class OrderTools {
        private final Object legacyCacheLock = new Object();

        @Tool("Order status")
        String orderStatus(String orderId) {
            synchronized (legacyCacheLock) {   // old code: blocking I/O under a monitor
                FakeChatModel.sleep(120);
                return "shipped";
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "demo.jfr");
        JfrAiServiceListeners services = new JfrAiServiceListeners();
        SupportBot bot = AiServices.builder(SupportBot.class)
                .chatModel(new FakeChatModel(250, new JfrChatModelListener()))
                .tools(new OrderTools())
                .registerListeners(services.all())
                .build();

        Recording r = Recordings.start();
        Thread batch = new Thread(Demo::allocate, "batch-job");
        batch.setDaemon(true);
        batch.start();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 12; i++) {
                int n = i;
                pool.submit(() -> bot.answer("Where is order " + n + "?"));
            }
        }
        Recordings.stop(r, Path.of("."), out.toString());

        Duration slow = Duration.ofMillis(400);
        System.out.print(JfrAiReport.render(JfrAiReport.analyze(out, slow), slow));
        System.out.println("Recording: " + out.toAbsolutePath());
    }

    private static void allocate() {
        List<byte[]> keep = new ArrayList<>();
        while (true) {
            keep.add(new byte[1 << 20]);
            if (keep.size() > 64) keep.clear();
            if (keep.size() % 16 == 0) System.gc();
            FakeChatModel.sleep(15);
        }
    }
}
