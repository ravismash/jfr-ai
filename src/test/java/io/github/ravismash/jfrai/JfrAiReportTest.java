package io.github.ravismash.jfrai;

import jdk.jfr.Recording;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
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
    @EnabledForJreRange(max = JRE.JAVA_23) // JEP 491: synchronized no longer pins from JDK 24
    void synchronizedPinsTheCallerBeforeJdk24() throws Exception {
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
    void blockingClassInitializerPinsTheCallerOnEveryJdk() throws Exception {
        FakeChatModel model = new FakeChatModel(50, new JfrChatModelListener());
        Recording r = Recordings.start();
        Thread vt = Thread.ofVirtual().name("ai-caller").start(() -> {
            model.chat("hello");          // a model call that lazily loads a slow static client
            Pinning.InitA.touch();
        });
        vt.join();
        Path file = Recordings.stop(r, dir, "clinit.jfr");
        // the chat call itself is fast; check the pinning is seen on the caller thread
        assertTrue(Recordings.read(file, JfrAiReport.PINNED).stream()
                .anyMatch(e -> e.getDuration().compareTo(Duration.ofMillis(250)) >= 0), "pinned event expected");
    }

    @Test
    void callWaitingWhileOthersHoldAllCarriersIsCountedAsNoFreeCarrier() throws Exception {
        FakeChatModel model = new FakeChatModel(400, new JfrChatModelListener());
        Recording r = Recordings.start();
        CountDownLatch pinnedStarted = new CountDownLatch(1);
        Thread pinner = Thread.ofVirtual().name("legacy-tool").start(() -> {
            pinnedStarted.countDown();
            Pinning.InitB.touch(); // blocks 300 ms in a class initializer: pinned on every JDK
        });
        pinnedStarted.await();
        Thread.sleep(20);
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
    void jdkFeatureParsing() {
        assertEquals(21, JfrAiReport.feature("OpenJDK 64-Bit Server VM (21.0.13.1+2-1-24.04.1-Ubuntu) for linux-amd64 JRE (21.0.13.1+2-1-24.04.1-Ubuntu)"));
        assertEquals(24, JfrAiReport.feature("OpenJDK 64-Bit Server VM (24.0.1+9-30) for bsd-aarch64 JRE (24.0.1+9-30)"));
        assertEquals(25, JfrAiReport.feature("25+36"));
        assertEquals(0, JfrAiReport.feature(null));
    }

    @Test
    void monitorWaitHoldsACarrierOnlyBeforeJdk24() throws Exception {
        FakeChatModel model = new FakeChatModel(400, new JfrChatModelListener());
        Recording r = Recordings.start();
        CountDownLatch locked = new CountDownLatch(1);
        Thread holder = new Thread(() -> {          // platform thread: holds the lock, never a carrier
            synchronized (lock) {
                locked.countDown();
                FakeChatModel.sleep(350);
            }
        }, "lock-holder");
        holder.start();
        locked.await();
        Thread waiter = Thread.ofVirtual().name("waiter").start(() -> { synchronized (lock) { } });
        Thread caller = Thread.ofVirtual().name("ai-caller").start(() -> model.chat("hello"));
        holder.join();
        waiter.join();
        caller.join();
        Path file = Recordings.stop(r, dir, "monitor.jfr");

        JfrAiReport.SlowCall c = JfrAiReport.analyze(file, Duration.ofMillis(300), 1).get(0);
        if (Runtime.version().feature() < 24) {
            assertTrue(c.carrierStarved().compareTo(Duration.ofMillis(200)) >= 0, "JDK < 24: waiter holds the carrier, got " + c.carrierStarved());
        } else {
            assertEquals(Duration.ZERO, c.carrierStarved(), "JDK 24+: waiter unmounts");
        }
    }

    @Test
    void overlapMath() {
        var t0 = java.time.Instant.ofEpochMilli(1000);
        assertEquals(50_000_000, JfrAiReport.overlap(t0, t0.plusMillis(100), t0.plusMillis(50), t0.plusMillis(500)));
        assertEquals(0, JfrAiReport.overlap(t0, t0.plusMillis(100), t0.plusMillis(100), t0.plusMillis(200)));
        assertEquals(100_000_000, JfrAiReport.overlap(t0, t0.plusMillis(100), t0.minusMillis(10), t0.plusMillis(200)));
    }
}
