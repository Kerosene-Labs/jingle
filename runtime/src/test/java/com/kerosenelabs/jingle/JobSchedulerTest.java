package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests {@link JobScheduler} cron parsing, single-flight overlap prevention, failure
 * isolation, scheduled interval execution, and clean shutdown.
 */
class JobSchedulerTest {
    /**
     * Verifies parsing and matching of complex 5-field cron expressions (including Sunday
     * as both {@code 0} and {@code 7}) and rejection of malformed or out-of-range fields.
     */
    @Test
    void cronParserHandlesComplexExpressionsAndRejectsInvalidOnes() {
        var cron = JobScheduler.Cron.parse("*/15 9-17 1,15 * 1-5");
        assertTrue(cron.matches(ZonedDateTime.of(2026, 1, 15, 9, 0, 0, 0, ZoneOffset.UTC)));
        assertTrue(cron.matches(ZonedDateTime.of(2026, 1, 15, 17, 45, 0, 0, ZoneOffset.UTC)));
        assertFalse(cron.matches(ZonedDateTime.of(2026, 1, 15, 8, 0, 0, 0, ZoneOffset.UTC)));
        assertFalse(cron.matches(ZonedDateTime.of(2026, 1, 15, 9, 10, 0, 0, ZoneOffset.UTC)));

        // Sunday matches both 0 and 7
        var sunday0 = JobScheduler.Cron.parse("0 0 * * 0");
        var sunday7 = JobScheduler.Cron.parse("0 0 * * 7");
        var actualSunday = ZonedDateTime.of(2026, 12, 20, 0, 0, 0, 0, ZoneOffset.UTC);
        assertTrue(sunday0.matches(actualSunday));
        assertTrue(sunday7.matches(actualSunday));

        for (String bad : List.of(
                "",
                "* * *",
                "* * * * * *",
                "60 * * * *",
                "* 24 * * *",
                "* * 0 * *",
                "* * * 13 *",
                "* * * * 8",
                "*/0 * * * *",
                "10-5 * * * *",
                "abc * * * *")) {
            assertThrows(IllegalArgumentException.class, () -> JobScheduler.Cron.parse(bad), bad);
        }
    }

    /**
     * Verifies that overlapping triggers for the same job are skipped rather than run
     * concurrently, and that exceptions thrown by the program supplier are logged and
     * counted without stopping subsequent invocations.
     *
     * @throws Exception if awaiting the test synchronization latches is interrupted
     */
    @Test
    void preventsConcurrentOverlapAndIsolatesFailures() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var active = new AtomicInteger();
        var maxActive = new AtomicInteger();

        var slowChecker = new ResourceChecker();
        slowChecker.newScope().definition("resources/jobs/job.jgl", """
                web resource Job
                    function slow returns Number
                        return 1 plus 1

                    every 1 seconds
                        run slow

                    endpoint GET "/"
                        allow public
                        return {"ok": true} with 200
                """);
        var slowProgram = slowChecker.check();
        var slowJob = slowProgram.jobs().getFirst();

        var errOut = new ByteArrayOutputStream();
        try (var scheduler = new JobScheduler(List.of(slowJob), () -> {
            int now = active.incrementAndGet();
            maxActive.accumulateAndGet(now, Math::max);
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
            }
            return slowProgram;
        }, new PrintStream(errOut))) {
            // Fire 20 overlapping runs simultaneously
            for (int i = 0; i < 20; i++) {
                Thread.ofVirtual().start(() -> scheduler.runNow(slowJob));
            }
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Thread.sleep(150);
            release.countDown();
            Thread.sleep(150);
            assertEquals(1, maxActive.get(), "Job must never run concurrently with itself");
            assertEquals(1, scheduler.runs(slowJob));
            assertEquals(19, scheduler.skipped(slowJob));
        }

        // Failure isolation: crashing supplier never stops scheduler from recording & continuing
        var crashErr = new ByteArrayOutputStream();
        try (var crashScheduler = new JobScheduler(List.of(slowJob), () -> {
            throw new IllegalStateException("boom");
        }, new PrintStream(crashErr))) {
            crashScheduler.runNow(slowJob);
            crashScheduler.runNow(slowJob);
            assertEquals(2, crashScheduler.failures(slowJob));
            assertEquals(0, crashScheduler.runs(slowJob));
            assertTrue(crashErr.toString().contains("job_failed"));
        }
    }

    /**
     * Verifies that a 1-second interval job executes automatically while running and
     * shuts down cleanly without escaping exceptions when closed.
     *
     * @throws Exception if sleeping during the scheduler observation window is interrupted
     */
    @Test
    void runsFastIntervalAndStopsCleanlyOnClose() throws Exception {
        var checker = new ResourceChecker();
        checker.newScope().definition("resources/ticks/tick.jgl", """
                web resource Tick
                    function ping returns Text
                        return "pong"

                    every 1 seconds
                        run ping

                    endpoint GET "/"
                        allow public
                        return {"ok": true} with 200
                """);
        var program = checker.check();
        var job = program.jobs().getFirst();
        long runsAtClose;
        try (var scheduler = new JobScheduler(List.of(job), () -> program, new PrintStream(new ByteArrayOutputStream()))) {
            scheduler.start();
            Thread.sleep(1_350);
            runsAtClose = scheduler.runs(job);
            assertTrue(runsAtClose >= 1, "Expected at least 1 scheduled run, got " + runsAtClose);
        }
        Thread.sleep(1_100);
        // After close, scheduler is stopped and no exceptions escaped.
    }
}
