package com.kerosenelabs.jingle;

import java.io.Closeable;
import java.io.PrintStream;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.BitSet;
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
    /** Parsed 5-field UTC cron expression (minute, hour, day-of-month, month, day-of-week). */
    static final class Cron {
        private final BitSet minutes;
        private final BitSet hours;
        private final BitSet daysOfMonth;
        private final BitSet months;
        private final BitSet daysOfWeek;

        private Cron(BitSet minutes, BitSet hours, BitSet daysOfMonth, BitSet months, BitSet daysOfWeek) {
            this.minutes = minutes;
            this.hours = hours;
            this.daysOfMonth = daysOfMonth;
            this.months = months;
            this.daysOfWeek = daysOfWeek;
        }

        static Cron parse(String expression) {
            String[] fields = expression.strip().split("\\s+");
            if (fields.length != 5) {
                throw new IllegalArgumentException("Expected 5 cron fields (min hour dom month dow): " + expression);
            }
            return new Cron(
                    parseField(fields[0], 0, 59),
                    parseField(fields[1], 0, 23),
                    parseField(fields[2], 1, 31),
                    parseField(fields[3], 1, 12),
                    parseField(fields[4], 0, 7));
        }

        boolean matches(ZonedDateTime time) {
            int dow = time.getDayOfWeek().getValue() % 7; // Sunday = 0, Monday = 1 ... Saturday = 6
            boolean dowMatch = daysOfWeek.get(dow) || (dow == 0 && daysOfWeek.get(7));
            return minutes.get(time.getMinute())
                    && hours.get(time.getHour())
                    && daysOfMonth.get(time.getDayOfMonth())
                    && months.get(time.getMonthValue())
                    && dowMatch;
        }

        private static BitSet parseField(String raw, int min, int max) {
            var bits = new BitSet(max + 1);
            for (String part : raw.split(",")) {
                String token = part.strip();
                if (token.isEmpty()) throw new IllegalArgumentException("Empty cron field segment.");
                int step = 1;
                int slash = token.indexOf('/');
                if (slash >= 0) {
                    step = parseInt(token.substring(slash + 1), 1, max - min + 1);
                    token = token.substring(0, slash);
                }
                int start;
                int end;
                if (token.equals("*")) {
                    start = min;
                    end = max;
                } else if (token.contains("-")) {
                    int dash = token.indexOf('-');
                    start = parseInt(token.substring(0, dash), min, max);
                    end = parseInt(token.substring(dash + 1), min, max);
                    if (end < start) throw new IllegalArgumentException("Invalid cron range: " + part);
                } else {
                    start = parseInt(token, min, max);
                    end = start;
                }
                for (int value = start; value <= end; value += step) bits.set(value);
            }
            return bits;
        }

        private static int parseInt(String text, int min, int max) {
            int value;
            try {
                value = Integer.parseInt(text);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("Invalid cron number: " + text);
            }
            if (value < min || value > max) {
                throw new IllegalArgumentException("Cron value " + value + " out of range [" + min + ", " + max + "].");
            }
            return value;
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
        String s = schedule.strip();
        if (!s.startsWith("every ") || s.startsWith("every day at ")) return null;
        String[] parts = s.split("\\s+");
        if (parts.length != 3) throw new IllegalArgumentException("Invalid interval: " + schedule);
        long count = Long.parseLong(parts[1]);
        if (count <= 0) throw new IllegalArgumentException("Interval must be positive: " + schedule);
        return switch (parts[2]) {
            case "second", "seconds" -> Duration.ofSeconds(count);
            case "minute", "minutes" -> Duration.ofMinutes(count);
            case "hour", "hours" -> Duration.ofHours(count);
            default -> throw new IllegalArgumentException("Unsupported interval unit: " + parts[2]);
        };
    }

    static Cron parseCronSchedule(String schedule) {
        String s = schedule.strip();
        if (s.startsWith("every day at ")) {
            String time = s.substring("every day at ".length()).strip();
            String[] hhmm = time.split(":");
            if (hhmm.length != 2) throw new IllegalArgumentException("Invalid time: " + time);
            int hour = Integer.parseInt(hhmm[0]);
            int minute = Integer.parseInt(hhmm[1]);
            return Cron.parse(minute + " " + hour + " * * *");
        }
        return Cron.parse(s);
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
