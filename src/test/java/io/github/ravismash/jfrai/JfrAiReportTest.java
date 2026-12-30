package io.github.ravismash.jfrai;

import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

class JfrAiReportTest {

    @TempDir Path dir;

    private final Object lock = new Object();

    @Test
    void pinnedVirtualThreadIsBlamedForTheSlowCall() throws Exception {
        FakeChatModel model = new FakeChatModel(300, new JfrChatModelListener());
        Recording r = Recordings.start();
        Thread vt = Thread.ofVirtual().name("ai-caller").start(() -> {
            synchronized (lock) { // sleeping inside synchronized pins the virtual thread on Java 21
                model.chat("hello");
            }
        });
        vt.join();
        Path file = Recordings.stop(r, dir, "pinned.jfr");

        List<JfrAiReport.SlowCall> calls = JfrAiReport.analyze(file, Duration.ofMillis(200));
        assertEquals(1, calls.size());
        JfrAiReport.SlowCall c = calls.get(0);
        assertEquals("chat", c.type());
        assertTrue(c.pinned().compareTo(Duration.ofMillis(250)) >= 0, "pinned " + c.pinned());
        assertTrue(c.jvmShare() > 0.8, "share " + c.jvmShare());
    }

    @Test
    void gcPauseDuringCallIsCounted() throws Exception {
        FakeChatModel model = new FakeChatModel(400, new JfrChatModelListener());
        Recording r = Recordings.start();
        CountDownLatch started = new CountDownLatch(1);
        Thread caller = new Thread(() -> {
            started.countDown();
            model.chat("hello");
        }, "platform-caller");
        caller.start();
        started.await();
        Thread.sleep(50);
        System.gc();
        caller.join();
        Path file = Recordings.stop(r, dir, "gc.jfr");

        List<JfrAiReport.SlowCall> calls = JfrAiReport.analyze(file, Duration.ofMillis(300));
        assertEquals(1, calls.size());
        assertTrue(calls.get(0).gcPause().toNanos() > 0, "gc " + calls.get(0).gcPause());
        assertEquals(Duration.ZERO, calls.get(0).pinned(), "platform thread is never pinned");
        String text = JfrAiReport.render(calls, Duration.ofMillis(300));
        assertTrue(text.contains("fake-model-1"), text);
    }

    @Test
    void callWaitingWhileOthersHoldAllCarriersIsCountedAsNoFreeCarrier() throws Exception {
        FakeChatModel model = new FakeChatModel(400, new JfrChatModelListener());
        Recording r = Recordings.start();
        CountDownLatch pinnedStarted = new CountDownLatch(1);
        Thread pinner = Thread.ofVirtual().name("legacy-tool").start(() -> {
            synchronized (lock) {
                pinnedStarted.countDown();
                FakeChatModel.sleep(300);
            }
        });
        pinnedStarted.await();
        Thread caller = Thread.ofVirtual().name("ai-caller").start(() -> model.chat("hello"));
        pinner.join();
        caller.join();
        Path file = Recordings.stop(r, dir, "starved.jfr");

        // Pretend there is one carrier: then the other thread's pinning blocks this call.
        JfrAiReport.SlowCall one = JfrAiReport.analyze(file, Duration.ofMillis(300), 1).get(0);
        assertEquals("ai-caller", one.thread());
        assertTrue(one.carrierStarved().compareTo(Duration.ofMillis(200)) >= 0, "starved " + one.carrierStarved());
        assertEquals(Duration.ZERO, one.pinned(), "the caller itself was never pinned");
        // With two carriers one pinned thread leaves a free carrier.
        JfrAiReport.SlowCall two = JfrAiReport.analyze(file, Duration.ofMillis(300), 2).get(0);
        assertEquals(Duration.ZERO, two.carrierStarved());
    }

    @Test
    void fastCallsAreLeftOut() throws Exception {
        FakeChatModel model = new FakeChatModel(5, new JfrChatModelListener());
        Recording r = Recordings.start();
        model.chat("hello");
        Path file = Recordings.stop(r, dir, "fast.jfr");
        assertTrue(JfrAiReport.analyze(file, Duration.ofMillis(200)).isEmpty());
    }

    @Test
    void overlapMath() {
        var t0 = java.time.Instant.ofEpochMilli(1000);
        assertEquals(50_000_000, JfrAiReport.overlap(t0, t0.plusMillis(100), t0.plusMillis(50), t0.plusMillis(500)));
        assertEquals(0, JfrAiReport.overlap(t0, t0.plusMillis(100), t0.plusMillis(100), t0.plusMillis(200)));
        assertEquals(100_000_000, JfrAiReport.overlap(t0, t0.plusMillis(100), t0.minusMillis(10), t0.plusMillis(200)));
    }
}
