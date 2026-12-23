package com.kerosenelabs.jingle;

import java.io.Closeable;
import java.io.PrintStream;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Lightweight background scheduler for Jingle {@code every ...} and {@code schedule "CRON"} jobs.
 * Runs each job on a virtual thread with per-job overlap protection and failure isolation.
 */
final class JobScheduler implements Closeable {
    /** Parsed 5-field UTC cron expression delegating to {@link CronSchedule}. */
    static final class Cron {
        private final CronSchedule delegate;

        /**
         * Wraps a parsed {@link CronSchedule}.
         *
         * @param delegate underlying cron schedule implementation
         */
        private Cron(CronSchedule delegate) {
            this.delegate = delegate;
        }

        /**
         * Parses a 5-field cron expression.
         *
         * @param expression cron expression string
         * @return parsed cron schedule
         */
        static Cron parse(String expression) {
            return new Cron(CronSchedule.parseCron(expression));
        }

        /**
         * Checks whether {@code time} matches this cron expression.
         *
         * @param time UTC timestamp to test
         * @return {@code true} if the job should trigger at {@code time}
         */
        boolean matches(ZonedDateTime time) {
            return delegate.matches(time);
        }
    }

    /**
     * Runtime bookkeeping entry for a single registered scheduled job.
     *
     * @param job      inspected job declaration
     * @param interval fixed interval duration, or {@code null} for cron jobs
     * @param cron     parsed cron matcher, or {@code null} for interval jobs
     * @param running  overlap-guard flag preventing concurrent executions of the same job
     * @param runs     completed execution counter
     * @param failures failed execution counter
     * @param skipped  overlap-skipped execution counter
     */
    private record Entry(Inspection.Job job, Duration interval, Cron cron, AtomicBoolean running,
                         AtomicLong runs, AtomicLong failures, AtomicLong skipped) {}

    private final Supplier<Program> programSupplier;
    private final PrintStream err;
    private final ScheduledExecutorService timer;
    private final List<Entry> entries = new ArrayList<>();
    private final List<ScheduledFuture<?>> futures = new ArrayList<>();
    private volatile boolean closed;

    /**
     * Creates a scheduler for the declared {@code jobs}, resolving the active {@link Program} per run.
     *
     * @param jobs            inspected scheduled jobs
     * @param programSupplier supplier returning the current {@link Program}
     * @param err             stream for job failure diagnostics
     */
    JobScheduler(List<Inspection.Job> jobs, Supplier<Program> programSupplier, PrintStream err) {
        this.programSupplier = programSupplier;
        this.err = err;
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jingle-scheduler");
            t.setDaemon(true);
            return t;
        });
        for (var job : jobs) {
            Duration interval = parseInterval(job.schedule());
            Cron cron = interval == null ? parseCronSchedule(job.schedule()) : null;
            entries.add(new Entry(job, interval, cron, new AtomicBoolean(false),
                    new AtomicLong(), new AtomicLong(), new AtomicLong()));
        }
    }

    /**
     * Parses a fixed-interval schedule string (for example {@code "every 5m"}), or {@code null} for cron schedules.
     *
     * @param schedule schedule declaration
     * @return interval duration, or {@code null} if not an interval
     */
    static Duration parseInterval(String schedule) {
        return CronSchedule.parseInterval(schedule);
    }

    /**
     * Parses a cron schedule declaration into a {@link Cron} matcher.
     *
     * @param schedule schedule declaration
     * @return parsed cron schedule
     */
    static Cron parseCronSchedule(String schedule) {
        return new Cron(CronSchedule.parseSchedule(schedule));
    }

    /** Starts fixed-rate interval timers and minute-aligned cron ticks unless already closed. */
    void start() {
        if (closed || entries.isEmpty()) return;
        for (var entry : entries) {
            if (entry.interval() != null) {
                long periodMs = entry.interval().toMillis();
                futures.add(timer.scheduleAtFixedRate(() -> dispatch(entry), periodMs, periodMs, TimeUnit.MILLISECONDS));
            }
        }
        boolean hasCron = entries.stream().anyMatch(e -> e.cron() != null);
        if (hasCron) {
            long delayToNextMinute = 60_000L - (Instant.now().toEpochMilli() % 60_000L);
            futures.add(timer.scheduleAtFixedRate(this::tickCron, delayToNextMinute, 60_000L, TimeUnit.MILLISECONDS));
        }
    }

    /** Evaluates all cron-scheduled jobs against the current UTC minute. */
    void tickCron() {
        tickCronAt(ZonedDateTime.now(ZoneOffset.UTC));
    }

    /**
     * Evaluates all cron-scheduled jobs against {@code now} and dispatches matches.
     *
     * @param now timestamp to evaluate
     */
    void tickCronAt(ZonedDateTime now) {
        for (var entry : entries) {
            if (entry.cron() != null && entry.cron().matches(now)) {
                dispatch(entry);
            }
        }
    }

    /**
     * Dispatches a single job run on a virtual thread, skipping if the previous run is still active.
     *
     * @param entry registered job entry to dispatch
     */
    void dispatch(Entry entry) {
        if (closed) return;
        if (!entry.running().compareAndSet(false, true)) {
            entry.skipped().incrementAndGet();
            return;
        }
        Thread.ofVirtual().name("jingle-job-" + entry.job().target()).start(() -> execute(entry));
    }

    /**
     * Runs one job synchronously (used by tests and direct triggers), respecting overlap protection.
     *
     * @param job scheduled job descriptor to execute
     * @throws IllegalArgumentException if {@code job} is not registered with this scheduler
     */
    void runNow(Inspection.Job job) {
        for (var entry : entries) {
            if (entry.job().equals(job)) {
                if (!entry.running().compareAndSet(false, true)) {
                    entry.skipped().incrementAndGet();
                    return;
                }
                execute(entry);
                return;
            }
        }
        throw new IllegalArgumentException("Unknown scheduled job: " + job);
    }

    /**
     * Executes {@code entry} against the current {@link Program}, isolating non-fatal failures and
     * clearing the {@link Entry#running()} overlap flag in a {@code finally} block.
     *
     * @param entry registered job entry to run
     */
    private void execute(Entry entry) {
        try {
            Program program = programSupplier.get();
            if (program == null) return;
            program.runJob(entry.job());
            entry.runs().incrementAndGet();
        } catch (VirtualMachineError fatal) {
            throw fatal;
        } catch (Throwable failure) {
            entry.failures().incrementAndGet();
            err.println("job_failed target=" + entry.job().resource() + "." + entry.job().target()
                    + " error=" + failure.getClass().getSimpleName());
        } finally {
            entry.running().set(false);
        }
    }

    /**
     * Returns the number of completed runs for {@code job}.
     *
     * @param job scheduled job descriptor
     * @return completed run count
     */
    long runs(Inspection.Job job) {
        return entries.stream().filter(e -> e.job().equals(job)).findFirst().orElseThrow().runs().get();
    }

    /**
     * Returns the number of failed runs for {@code job}.
     *
     * @param job scheduled job descriptor
     * @return failed run count
     */
    long failures(Inspection.Job job) {
        return entries.stream().filter(e -> e.job().equals(job)).findFirst().orElseThrow().failures().get();
    }

    /**
     * Returns the number of runs skipped due to overlap for {@code job}.
     *
     * @param job scheduled job descriptor
     * @return skipped run count
     */
    long skipped(Inspection.Job job) {
        return entries.stream().filter(e -> e.job().equals(job)).findFirst().orElseThrow().skipped().get();
    }

    /**
     * Returns the number of registered jobs in this scheduler.
     *
     * @return registered job count
     */
    int size() {
        return entries.size();
    }

    /** Cancels pending scheduled triggers and shuts down the scheduler timer thread. */
    @Override
    public void close() {
        closed = true;
        for (var future : futures) future.cancel(false);
        timer.shutdownNow();
    }
}
