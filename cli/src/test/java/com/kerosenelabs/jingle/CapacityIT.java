package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Searches for the request rate one packaged Jingle instance sustains over loopback TLS.
 *
 * <p>Opt-in: run with {@code -Djingle.capacity=true}. The search holds each rate for a few seconds, raises it by a
 * fixed step, and stops at the first rate that breaks a limit. The last passing rate is the capacity. Arrivals are
 * scheduled at fixed times and latency is measured from the scheduled arrival, so queueing inside the instance and
 * inside the load generator both count against the limits.
 *
 * <p>The load generator runs on the same machine as the server, so the result is a lower bound for that machine.
 * Each step is written to {@code target/capacity-report.txt}.
 */
class CapacityIT {
    private static final long NANOS = 1_000_000_000L;
    /** Fraction of requests allowed to fail (non-200, timeout or connection error). */
    private static final double ERROR_LIMIT = 0.001;
    /** The generator must send each request within this lag of its scheduled arrival, or the step measured the client. */
    private static final long LAG_LIMIT = 50_000_000L;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    /** The outcome is {@code "200"} for success, otherwise the HTTP status or the kind of transport failure. */
    private record Sample(long latency, long lag, String outcome) {
        /**
         * Returns whether this sample succeeded with HTTP {@code 200}.
         *
         * @return {@code true} if {@link #outcome()} is {@code "200"}
         */
        boolean ok() {
            return outcome.equals("200");
        }
    }

    /** Aggregated latency, error count, throughput, and generator lag metrics for a single constant-rate load step. */
    private record Step(int rate, int scheduled, int failed, double achieved, long p50, long p95, long p99, long lagP99,
                        Map<String, Integer> failures) {
        /**
         * Checks whether this step stayed within error, p99 latency, and client scheduling lag budgets.
         *
         * @param p99Limit maximum allowed p99 latency in nanoseconds
         * @return {@code true} if all limits passed
         */
        boolean within(long p99Limit) {
            return failed <= scheduled * ERROR_LIMIT && p99 <= p99Limit && lagP99 <= LAG_LIMIT;
        }

        /**
         * Formats this step as a report table row with optional failure breakdown lines.
         *
         * @param p99Limit maximum allowed p99 latency in nanoseconds
         * @return formatted report row
         */
        String row(long p99Limit) {
            String row = String.format(Locale.ROOT, "%10d %8d %8d %10.1f %9.1f %9.1f %9.1f %11.1f  %s",
                    rate, scheduled, failed, achieved, millis(p50), millis(p95), millis(p99), millis(lagP99),
                    within(p99Limit) ? "pass" : "fail");
            if (failures.isEmpty()) return row;
            return row + "\n           failures: " + failures.entrySet().stream()
                    .map(entry -> entry.getValue() + " " + entry.getKey()).collect(Collectors.joining(", "));
        }
    }

    /**
     * Opt-in integration test that steps up loopback TLS request rates until an error, latency, or lag limit breaks and records the sustained capacity.
     *
     * @param directory temporary directory for server output and event logs
     * @throws Exception if starting the server, running HTTP load, or writing the report fails
     */
    @Test
    void findsTheHighestRateTheInstanceSustainsOverLoopbackTls(@TempDir Path directory) throws Exception {
        assumeTrue(Boolean.getBoolean("jingle.capacity"), "Run with -Djingle.capacity=true to search for capacity");
        int start = Integer.getInteger("jingle.capacity.start", 100);
        int increment = Integer.getInteger("jingle.capacity.step", 100);
        int max = Integer.getInteger("jingle.capacity.max", 2000);
        int seconds = Integer.getInteger("jingle.capacity.seconds", 10);
        int warmup = Integer.getInteger("jingle.capacity.warmup", 3);
        long p99Limit = Integer.getInteger("jingle.capacity.p99Millis", 250) * 1_000_000L;
        int minimum = Integer.getInteger("jingle.capacity.minimum", 100);
        String path = System.getProperty("jingle.capacity.path", "/api/reports/Ada");

        Path source = CliIT.EXAMPLES.resolve("catalog");
        Path log = directory.resolve("server.log");
        Path events = directory.resolve("events.log");
        Process process = CliIT.command("run", source.toString(), "--port", "0", "--log-format", "json")
                .redirectError(events.toFile()).redirectOutput(log.toFile()).start();
        List<String> report = new ArrayList<>();
        try {
            HttpsIT.awaitReady(process, log);
            var lines = Files.readAllLines(log);
            Path certificate = Path.of(lines.getFirst().substring("Certificate: ".length()));
            URI target = URI.create(lines.get(1).substring("Listening on ".length())).resolve(path);
            String header = String.format(Locale.ROOT, "%10s %8s %8s %10s %9s %9s %9s %11s  %s",
                    "target/s", "sent", "failed", "achieved", "p50 ms", "p95 ms", "p99 ms", "lag p99 ms", "verdict");
            report.add("Target " + target + " (limits: errors <= " + ERROR_LIMIT * 100 + "%, p99 <= "
                    + millis(p99Limit) + " ms, generator lag p99 <= " + millis(LAG_LIMIT) + " ms)");
            report.add(header);
            System.out.println(report.get(0));
            System.out.println(header);

            Step sustained = null;
            boolean broke = false;
            try (var client = HttpClient.newBuilder().sslContext(HttpsIT.contextTrusting(certificate))
                    .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(4)).build()) {
                // JIT compilation and connection setup would otherwise penalize the first measured step.
                if (warmup > 0) runStep(client, target, start, warmup);
                for (int rate = start; rate <= max; rate += increment) {
                    Step step = runStep(client, target, rate, seconds);
                    String row = step.row(p99Limit);
                    report.add(row);
                    System.out.println(row);
                    if (!step.within(p99Limit)) {
                        broke = true;
                        break;
                    }
                    sustained = step;
                }
            }
            Files.write(Path.of("target/capacity-report.txt"), report);
            if (!broke) {
                System.out.println("No limit was reached up to " + max + " RPS; raise -Djingle.capacity.max to search higher.");
            }
            assertTrue(process.isAlive(), "the instance stopped during the search: " + Files.readString(events));
            assertNotNull(sustained, "no rate passed; the lowest rate tried was " + start + " RPS");
            System.out.printf(Locale.ROOT, "Sustained capacity: %d RPS (%.1f successful RPS measured)%n",
                    sustained.rate(), sustained.achieved());
            assertTrue(sustained.rate() >= minimum,
                    "sustained " + sustained.rate() + " RPS, below the required " + minimum + " RPS");
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor();
            }
        }
    }

    /** Sends {@code rate} requests per second for {@code seconds}, at fixed scheduled arrival times. */
    private static Step runStep(HttpClient client, URI target, int rate, int seconds) throws InterruptedException {
        int scheduled = rate * seconds;
        var request = HttpRequest.newBuilder(target).timeout(REQUEST_TIMEOUT).build();
        var samples = new ConcurrentLinkedQueue<Sample>();
        long start = System.nanoTime();
        // Closing the executor waits for every in-flight request, so each step starts with an idle instance.
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            int dispatched = 0;
            while (dispatched < scheduled) {
                long due = Math.min(scheduled, (System.nanoTime() - start) * rate / NANOS + 1);
                while (dispatched < due) {
                    long intended = start + dispatched * NANOS / rate;
                    dispatched++;
                    executor.execute(() -> samples.add(send(client, request, intended)));
                }
                LockSupport.parkNanos(200_000);
            }
        }
        return summarize(rate, scheduled, seconds, List.copyOf(samples));
    }

    /**
     * Executes a single HTTP request and records its end-to-end latency from scheduled arrival, dispatch lag, and outcome.
     *
     * @param client HTTP client configured to trust the server certificate
     * @param request immutable GET request to send
     * @param intended scheduled arrival timestamp in nanoseconds from {@link System#nanoTime()}
     * @return recorded {@link Sample}
     */
    private static Sample send(HttpClient client, HttpRequest request, long intended) {
        long lag = System.nanoTime() - intended;
        String outcome;
        try {
            outcome = String.valueOf(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        } catch (HttpTimeoutException e) {
            outcome = "timeout";
        } catch (IOException e) {
            outcome = "connection " + e.getClass().getSimpleName() + ": " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            outcome = "interrupted";
        }
        return new Sample(System.nanoTime() - intended, lag, outcome);
    }

    /**
     * Summarizes all completed samples for a step into percentiles, failure counts, and achieved throughput.
     *
     * @param rate target requests per second
     * @param scheduled total number of scheduled requests
     * @param seconds step duration in seconds
     * @param samples completed request samples
     * @return aggregated {@link Step}
     */
    private static Step summarize(int rate, int scheduled, int seconds, List<Sample> samples) {
        assertEquals(scheduled, samples.size(), "every scheduled request must complete");
        long[] latencies = samples.stream().mapToLong(Sample::latency).sorted().toArray();
        long[] lags = samples.stream().mapToLong(Sample::lag).sorted().toArray();
        var failures = new TreeMap<String, Integer>();
        for (Sample sample : samples) {
            if (!sample.ok()) failures.merge(sample.outcome(), 1, Integer::sum);
        }
        int failed = failures.values().stream().mapToInt(Integer::intValue).sum();
        double achieved = (scheduled - failed) / (double) seconds;
        return new Step(rate, scheduled, failed, achieved, percentile(latencies, 0.50), percentile(latencies, 0.95),
                percentile(latencies, 0.99), percentile(lags, 0.99), failures);
    }

    /** Nearest-rank percentile of a sorted, non-empty array. */
    private static long percentile(long[] sorted, double fraction) {
        int index = (int) Math.ceil(fraction * sorted.length) - 1;
        return sorted[Math.max(0, index)];
    }

    /**
     * Converts a nanosecond duration to milliseconds.
     *
     * @param nanos duration in nanoseconds
     * @return duration in milliseconds
     */
    private static double millis(long nanos) {
        return nanos / 1_000_000.0;
    }
}
