package io.github.ravismash.jfrai;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Reads a .jfr file and explains slow AI calls with what the JVM was doing at the same time:
 * stop-the-world GC pauses, virtual thread pinning and lock waits on the calling thread. When the
 * model's HTTP client is wrapped with {@link JfrHttpClientBuilder}, it also splits the call into
 * time waiting on the provider (and, where the provider reports it, model time versus network time)
 * and time spent outside HTTP in the JVM.
 *
 * <pre>java -cp jfr-ai.jar io.github.ravismash.jfrai.JfrAiReport recording.jfr [slowMillis]</pre>
 */
public final class JfrAiReport {

    static final String GC_PAUSE = "jdk.GCPhasePause";
    static final String PINNED = "jdk.VirtualThreadPinned";
    static final String MONITOR = "jdk.JavaMonitorEnter";
    static final String CPU = "jdk.CPUInformation";
    static final String SYS_PROP = "jdk.InitialSystemProperty";
    static final String JVM_INFO = "jdk.JVMInformation";

    /** One AI event that took at least the slow threshold, with JVM time that overlapped it. */
    public record SlowCall(String type, String name, String thread, Instant start, Duration duration,
                           Duration gcPause, Duration pinned, Duration lockWait, Duration carrierStarved,
                           Duration http, Duration providerProcessing) {

        /** True when an HTTP exchange was recorded inside this call. */
        public boolean hasHttp() {
            return !http.isZero();
        }

        /** True when the provider reported its own processing time for the exchanges in this call. */
        public boolean hasProviderProcessing() {
            return providerProcessing.toNanos() >= 0;
        }

        /** HTTP time the provider did not account for: network, TLS, queueing at the provider's edge. Zero if unknown. */
        public Duration network() {
            if (!hasHttp() || !hasProviderProcessing()) return Duration.ZERO;
            Duration n = http.minus(providerProcessing);
            return n.isNegative() ? Duration.ZERO : n;
        }

        /** Time in the call outside any HTTP exchange: client-side work, listeners, parsing, GC, scheduling. */
        public Duration outsideHttp() {
            if (!hasHttp()) return Duration.ZERO;
            Duration o = duration.minus(http);
            return o.isNegative() ? Duration.ZERO : o;
        }

        /** Share of the call explained by GC, pinning and lock waits, capped at 100%. */
        public double jvmShare() {
            long total = duration.toNanos();
            if (total == 0) return 0;
            long jvm = gcPause.toNanos() + pinned.toNanos() + lockWait.toNanos() + carrierStarved.toNanos();
            return Math.min(1.0, (double) jvm / total);
        }
    }

    private JfrAiReport() {}

    public static List<SlowCall> analyze(Path recording, Duration slow) throws IOException {
        return analyze(recording, slow, 0);
    }

    /**
     * @param carriers number of carrier threads for virtual threads; 0 reads it from the recording
     *                 (jdk.virtualThreadScheduler.parallelism, else the CPU count).
     */
    public static List<SlowCall> analyze(Path recording, Duration slow, int carriers) throws IOException {
        int hwThreads = 0;
        int parallelismProp = 0;
        int jdkFeature = 0;
        List<RecordedEvent> ai = new ArrayList<>();
        List<RecordedEvent> gc = new ArrayList<>();
        List<RecordedEvent> perThread = new ArrayList<>();
        List<RecordedEvent> http = new ArrayList<>();
        // Read one event at a time and keep only the few kinds the report needs: a production
        // recording with the profile settings holds millions of events and does not fit in a small heap.
        try (RecordingFile file = new RecordingFile(recording)) {
          while (file.hasMoreEvents()) {
            RecordedEvent e = file.readEvent();
            String n = e.getEventType().getName();
            if (n.equals(AiChatEvent.NAME) || n.equals(AiToolCallEvent.NAME) || n.equals(AiInvocationEvent.NAME)) {
                if (e.getDuration().compareTo(slow) >= 0) ai.add(e);
            } else if (n.equals(AiHttpEvent.NAME)) {
                http.add(e);
            } else if (n.equals(GC_PAUSE)) {
                gc.add(e);
            } else if (n.equals(PINNED) || n.equals(MONITOR)) {
                perThread.add(e);
            } else if (n.equals(JVM_INFO)) {
                jdkFeature = feature(e.getString("jvmVersion"));
            } else if (n.equals(CPU)) {
                hwThreads = e.getInt("hwThreads");
            } else if (n.equals(SYS_PROP) && "jdk.virtualThreadScheduler.parallelism".equals(e.getString("key"))) {
                try { parallelismProp = Integer.parseInt(e.getString("value").trim()); } catch (NumberFormatException ignored) { }
            }
          }
        }
        if (jdkFeature == 0) jdkFeature = Runtime.version().feature();
        // JDK 24+ (JEP 491): a virtual thread waiting to enter a monitor unmounts, so only real pinning holds a carrier.
        boolean monitorWaitHoldsCarrier = jdkFeature < 24;
        int carrierCount = carriers > 0 ? carriers : parallelismProp > 0 ? parallelismProp : hwThreads > 0 ? hwThreads : Runtime.getRuntime().availableProcessors();
        List<SlowCall> out = new ArrayList<>();
        for (RecordedEvent call : ai) {
            Instant s = call.getStartTime();
            Instant end = call.getEndTime();
            List<Instant[]> httpWaits = new ArrayList<>();
            long httpNanos = 0;
            long providerNanos = 0;
            boolean providerKnown = false;
            for (RecordedEvent h : http) {
                if (!sameThread(call.getThread(), h.getThread())) continue;
                long o = overlap(s, end, h.getStartTime(), h.getEndTime());
                if (o == 0) continue;
                httpNanos += o;
                httpWaits.add(new Instant[] {later(s, h.getStartTime()), earlier(end, h.getEndTime())});
                long processingMs = h.getLong("providerProcessing");
                long total = h.getDuration().toNanos();
                if (processingMs >= 0 && total > 0) {
                    providerKnown = true;
                    // Count only the share of the provider's time that falls inside this call.
                    long processing = Math.min(total, processingMs * 1_000_000L);
                    providerNanos += (long) ((double) processing * o / total);
                }
            }
            // A GC pause while the thread only waits for the provider's reply does not slow the call,
            // so count only the part of each pause that falls outside the call's HTTP exchanges.
            // The same holds for the caller's own pinning and for carrier starvation: a thread waiting
            // for a reply is not runnable, so neither can delay it until the reply has arrived.
            long gcNanos = 0;
            for (RecordedEvent p : gc) gcNanos += outsideWaits(s, end, p.getStartTime(), p.getEndTime(), httpWaits);
            long pinnedNanos = 0;
            long lockNanos = 0;
            for (RecordedEvent t : perThread) {
                if (!sameThread(call.getThread(), t.getThread())) continue;
                if (t.getEventType().getName().equals(PINNED)) {
                    pinnedNanos += outsideWaits(s, end, t.getStartTime(), t.getEndTime(), httpWaits);
                } else {
                    lockNanos += overlap(s, end, t.getStartTime(), t.getEndTime());
                }
            }
            long starved = 0;
            if (call.getThread() != null && call.getThread().isVirtual()) {
                starved = allCarriersPinned(call, perThread, carrierCount, monitorWaitHoldsCarrier, httpWaits);
            }
            out.add(new SlowCall(type(call), name(call), threadName(call.getThread()), s, call.getDuration(),
                    Duration.ofNanos(gcNanos), Duration.ofNanos(pinnedNanos), Duration.ofNanos(lockNanos),
                    Duration.ofNanos(starved), Duration.ofNanos(httpNanos),
                    providerKnown ? Duration.ofNanos(providerNanos) : Duration.ofNanos(-1)));
        }
        out.sort(Comparator.comparing(SlowCall::start));
        return out;
    }

    public static String render(List<SlowCall> calls, Duration slow) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT, "Slow AI calls (>= %d ms): %d   (times in ms)%n", slow.toMillis(), calls.size()));
        for (SlowCall c : calls) {
            sb.append(String.format(Locale.ROOT,
                    "%-10s %-22s %6d ms | gc-pause %4d | own-pinned %4d | lock-wait %4d | no-free-carrier %5d | jvm %3.0f%% [%s]%n",
                    c.type(), shorten(c.name(), 22), c.duration().toMillis(), c.gcPause().toMillis(), c.pinned().toMillis(),
                    c.lockWait().toMillis(), c.carrierStarved().toMillis(), c.jvmShare() * 100, c.thread()));
            if (c.hasHttp()) {
                sb.append(String.format(Locale.ROOT, "%-10s %-22s %6s    | http %5d", "", "", "", c.http().toMillis()));
                if (c.hasProviderProcessing()) {
                    sb.append(String.format(Locale.ROOT, " = provider %5d + network %5d",
                            c.providerProcessing().toMillis(), c.network().toMillis()));
                }
                sb.append(String.format(Locale.ROOT, " | outside-http %5d%n", c.outsideHttp().toMillis()));
            }
        }
        return sb.toString();
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("usage: JfrAiReport <recording.jfr> [slowMillis]");
            System.exit(2);
        }
        Duration slow = Duration.ofMillis(args.length > 1 ? Long.parseLong(args[1]) : 500);
        System.out.print(render(analyze(Path.of(args[0]), slow), slow));
    }

    /**
     * Time inside the call when other virtual threads held every carrier (pinned, or blocked
     * entering a monitor, which also holds the carrier before JDK 24), so this
     * virtual thread could not be scheduled even when its model answer had arrived. Time inside the
     * call's HTTP exchanges is left out: the thread was waiting for the reply, not ready to run.
     */
    static long allCarriersPinned(RecordedEvent call, List<RecordedEvent> perThread, int carriers,
                                  boolean monitorWaitHoldsCarrier, List<Instant[]> httpWaits) {
        List<long[]> edges = new ArrayList<>();
        long s = nanos(call.getStartTime());
        long e = nanos(call.getEndTime());
        for (RecordedEvent t : perThread) {
            // A pinned virtual thread holds its carrier. Before JDK 24 so does one waiting to enter a monitor.
            if (sameThread(call.getThread(), t.getThread())) continue;
            boolean holdsCarrier = t.getEventType().getName().equals(PINNED)
                    || (monitorWaitHoldsCarrier && t.getThread() != null && t.getThread().isVirtual());
            if (!holdsCarrier) continue;
            long ps = Math.max(s, nanos(t.getStartTime()));
            long pe = Math.min(e, nanos(t.getEndTime()));
            if (pe > ps) {
                edges.add(new long[] {ps, 1});
                edges.add(new long[] {pe, -1});
            }
        }
        edges.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
        long total = 0;
        int active = 0;
        long since = 0;
        for (long[] edge : edges) {
            if (active >= carriers && edge[0] > since) {
                Instant from = instant(since);
                Instant to = instant(edge[0]);
                total += outsideWaits(from, to, from, to, httpWaits);
            }
            active += (int) edge[1];
            since = edge[0];
        }
        return total;
    }

    /** "OpenJDK 64-Bit Server VM (21.0.13+2) for linux..." or "25+36" to the feature number, 0 if unknown. */
    static int feature(String jvmVersion) {
        if (jvmVersion == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\((\\d+)[.+-]").matcher(jvmVersion);
        if (m.find()) return Integer.parseInt(m.group(1));
        m = java.util.regex.Pattern.compile("^(\\d+)(?:[.+-]|$)").matcher(jvmVersion.trim());
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private static long nanos(Instant i) {
        return i.getEpochSecond() * 1_000_000_000L + i.getNano();
    }

    private static String shorten(String s, int max) {
        if (s.length() <= max) return s;
        int dot = s.lastIndexOf('$');
        String tail = dot >= 0 ? s.substring(dot + 1) : s;
        return tail.length() <= max ? tail : tail.substring(tail.length() - max);
    }

    /** Overlap of [bStart, bEnd] with the call [aStart, aEnd], minus the parts inside the given waits. */
    static long outsideWaits(Instant aStart, Instant aEnd, Instant bStart, Instant bEnd, List<Instant[]> waits) {
        long o = overlap(aStart, aEnd, bStart, bEnd);
        if (o == 0) return 0;
        Instant from = later(aStart, bStart);
        Instant to = earlier(aEnd, bEnd);
        for (Instant[] w : waits) o -= overlap(from, to, w[0], w[1]);
        return Math.max(0, o);
    }

    private static Instant instant(long nanos) {
        return Instant.ofEpochSecond(Math.floorDiv(nanos, 1_000_000_000L), Math.floorMod(nanos, 1_000_000_000L));
    }

    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static Instant earlier(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    static long overlap(Instant aStart, Instant aEnd, Instant bStart, Instant bEnd) {
        Instant from = aStart.isAfter(bStart) ? aStart : bStart;
        Instant to = aEnd.isBefore(bEnd) ? aEnd : bEnd;
        return to.isAfter(from) ? Duration.between(from, to).toNanos() : 0;
    }

    private static boolean sameThread(RecordedThread a, RecordedThread b) {
        return a != null && b != null && a.getJavaThreadId() == b.getJavaThreadId();
    }

    private static String threadName(RecordedThread t) {
        if (t == null) return "?";
        String n = t.getJavaName();
        return (n == null || n.isEmpty()) ? (t.isVirtual() ? "virtual-" + t.getJavaThreadId() : "thread-" + t.getJavaThreadId()) : n;
    }

    private static String type(RecordedEvent e) {
        return switch (e.getEventType().getName()) {
            case AiChatEvent.NAME -> "chat";
            case AiToolCallEvent.NAME -> "tool";
            default -> "invocation";
        };
    }

    private static String name(RecordedEvent e) {
        return switch (e.getEventType().getName()) {
            case AiChatEvent.NAME -> orDash(e.getString("responseModel"), e.getString("requestedModel"));
            case AiToolCallEvent.NAME -> orDash(e.getString("tool"), null);
            default -> orDash(e.getString("service"), null) + "." + orDash(e.getString("method"), null);
        };
    }

    private static String orDash(String a, String b) {
        if (a != null) return a;
        return b != null ? b : "-";
    }
}
