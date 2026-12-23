package io.orcher.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(120)
class CoreTest {
    private static final byte[] X = {'x'};

    private final Core core = TestCore.core();

    @Test
    void anAnswerIsWhatWasSent() throws Exception {
        for (int size : new int[] {0, 1, 1024, 8 << 20}) {
            byte[] sent = filled(size, 7);
            assertArrayEquals(sent, TestCore.echo(core, sent, Duration.ZERO));
        }
    }

    @Test
    void aPullThatEnded() throws Exception {
        assertTrue(core.call(id -> TestCore.ended(core.runtime(), id)).ended());
    }

    @Test
    void aCallTheLibraryDoesNotStart() {
        // No runtime, so nothing is queued and no answer will come.
        assertThrows(IllegalStateException.class, () -> core.call(id -> TestCore.ended(0, id)));
        assertEquals(0, core.waiting());
    }

    @Test
    void aPanicInTheLibraryIsAnException() {
        CoreException refused =
                assertThrows(
                        CoreException.class,
                        () -> core.call(id -> TestCore.panic(core.runtime(), id)));
        assertTrue(refused.status() < 0);
        assertTrue(refused.encoded().length > 0);
    }

    /** The real core's gRPC and TLS stack runs inside the Java process. */
    @Test
    void theCoreReportsAConnectionItCannotMake() throws Exception {
        int port;
        try (ServerSocket closed = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = closed.getLocalPort();
        }
        for (String scheme : List.of("http", "https")) {
            byte[] url = (scheme + "://127.0.0.1:" + port).getBytes(StandardCharsets.UTF_8);
            CoreException refused =
                    assertThrows(
                            CoreException.class,
                            () -> core.call(id -> TestCore.connect(core.runtime(), id, url)));
            String message = new String(refused.encoded(), StandardCharsets.UTF_8);
            assertTrue(message.toLowerCase(Locale.ROOT).contains("connect"), message);
        }
    }

    @Test
    void anInterruptedCallReturnsAtOnce() throws Exception {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread caller =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        TestCore.echo(core, X, Duration.ofMinutes(10));
                                    } catch (Throwable e) {
                                        thrown.set(e);
                                    }
                                });
        Thread.sleep(50);
        caller.interrupt();
        assertTrue(caller.join(Duration.ofSeconds(10)));
        assertEquals(InterruptedException.class, thrown.get().getClass());
        assertEquals(0, core.waiting());
    }

    /** A call interrupted as it is answered has the answer or the interruption, and never hangs. */
    @Test
    void interruptingRacesAnswers() throws Exception {
        AtomicLong wrong = new AtomicLong();
        List<Thread> callers = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            callers.add(
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try {
                                            byte[] got =
                                                    TestCore.echo(core, X, Duration.ofMillis(1));
                                            if (!Arrays.equals(X, got)) {
                                                wrong.incrementAndGet();
                                            }
                                        } catch (InterruptedException e) {
                                            // The interruption won.
                                        } catch (Throwable e) {
                                            wrong.incrementAndGet();
                                        }
                                    }));
        }
        Thread.sleep(1);
        callers.forEach(Thread::interrupt);
        for (Thread caller : callers) {
            assertTrue(caller.join(Duration.ofSeconds(30)));
        }
        assertEquals(0, wrong.get());
        assertEquals(0, core.waiting());
    }

    /** Two thousand waiting calls hold no system thread each. */
    @Test
    void waitingCallsRunTogether() throws Exception {
        long start = System.nanoTime();
        List<Callable<byte[]>> calls = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            calls.add(() -> TestCore.echo(core, X, Duration.ofMillis(500)));
        }
        runAll(calls);
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(took.compareTo(Duration.ofSeconds(20)) < 0, took.toString());
    }

    /**
     * Garbage collection and null dereferences, which Java catches as signals, go on while calls
     * do. Run it longer with -PsoakSeconds.
     */
    @Test
    @Timeout(
            threadMode = Timeout.ThreadMode.SEPARATE_THREAD,
            value = 3,
            unit = java.util.concurrent.TimeUnit.HOURS)
    void underLoad() throws Exception {
        long seconds = Long.getLong("orcher.test.soakSeconds", 2);
        long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        AtomicLong made = new AtomicLong();
        List<Callable<byte[]>> work = new ArrayList<>();
        work.add(
                () -> {
                    while (System.nanoTime() < end) {
                        System.gc();
                        Thread.sleep(10);
                    }
                    return null;
                });
        work.add(
                () -> {
                    while (System.nanoTime() < end) {
                        assertThrows(NullPointerException.class, () -> length(null));
                        Thread.sleep(1);
                    }
                    return null;
                });
        for (int i = 0; i < 64; i++) {
            byte[] sent = filled(1024, i);
            work.add(
                    () -> {
                        while (System.nanoTime() < end) {
                            assertArrayEquals(sent, TestCore.echo(core, sent, Duration.ZERO));
                            made.incrementAndGet();
                        }
                        return null;
                    });
        }
        runAll(work);
        System.out.println(
                made + " calls in " + seconds + "s on Java " + Runtime.version().feature());
        assertEquals(0, core.waiting());
    }

    private static int length(byte[] data) {
        return data.length;
    }

    private static byte[] filled(int size, int value) {
        byte[] data = new byte[size];
        Arrays.fill(data, (byte) value);
        return data;
    }

    private static void runAll(List<Callable<byte[]>> work) throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<byte[]> done : executor.invokeAll(work)) {
                done.get();
            }
        }
    }
}
