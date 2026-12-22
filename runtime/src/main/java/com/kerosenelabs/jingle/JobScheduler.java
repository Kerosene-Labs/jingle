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

        private Cron(CronSchedule delegate) {
            this.delegate = delegate;
        }

        static Cron parse(String expression) {
            return new Cron(CronSchedule.parseCron(expression));
        }

        boolean matches(ZonedDateTime time) {
            return delegate.matches(time);
        }
    }

    private record Entry(Inspection.Job job, Duration interval, Cron cron, AtomicBoolean running,
                         AtomicLong runs, AtomicLong failures, AtomicLong skipped) {}

    private final Supplier<Program> programSupplier;
    private final PrintStream err;
    private final ScheduledExecutorService timer;
    private final List<Entry> entries = new ArrayList<>();
    private final List<ScheduledFuture<?>> futures = new ArrayList<>();
    private volatile boolean closed;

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

    static Duration parseInterval(String schedule) {
        return CronSchedule.parseInterval(schedule);
    }

    static Cron parseCronSchedule(String schedule) {
        return new Cron(CronSchedule.parseSchedule(schedule));
    }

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

    void tickCron() {
        tickCronAt(ZonedDateTime.now(ZoneOffset.UTC));
    }

    void tickCronAt(ZonedDateTime now) {
        for (var entry : entries) {
            if (entry.cron() != null && entry.cron().matches(now)) {
                dispatch(entry);
            }
        }
    }

    /** Dispatches a single job run on a virtual thread, skipping if the previous run is still active. */
    void dispatch(Entry entry) {
        if (closed) return;
        if (!entry.running().compareAndSet(false, true)) {
            entry.skipped().incrementAndGet();
            return;
        }
        Thread.ofVirtual().name("jingle-job-" + entry.job().target()).start(() -> execute(entry));
    }

    /** Runs one job synchronously (used by the virtual thread dispatcher and tests). */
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

    long runs(Inspection.Job job) {
        return entries.stream().filter(e -> e.job().equals(job)).findFirst().orElseThrow().runs().get();
    }

    long failures(Inspection.Job job) {
        return entries.stream().filter(e -> e.job().equals(job)).findFirst().orElseThrow().failures().get();
    }

    long skipped(Inspection.Job job) {
        return entries.stream().filter(e -> e.job().equals(job)).findFirst().orElseThrow().skipped().get();
    }

    int size() {
        return entries.size();
    }

    @Override
    public void close() {
        closed = true;
        for (var future : futures) future.cancel(false);
        timer.shutdownNow();
    }
}
