package com.kerosenelabs.jingle;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.BitSet;

/**
 * Validated 5-field UTC cron expression (minute, hour, day-of-month, month, day-of-week)
 * and interval schedule parser shared by compile-time checking and runtime scheduling.
 */
public final class CronSchedule {
    private final BitSet minutes;
    private final BitSet hours;
    private final BitSet daysOfMonth;
    private final BitSet months;
    private final BitSet daysOfWeek;

    /**
     * Creates a compiled cron schedule from pre-parsed field bitsets.
     *
     * @param minutes     allowed minutes ({@code 0..59})
     * @param hours       allowed hours ({@code 0..23})
     * @param daysOfMonth allowed days of month ({@code 1..31})
     * @param months      allowed months ({@code 1..12})
     * @param daysOfWeek  allowed days of week ({@code 0..7}, where both {@code 0} and {@code 7} denote Sunday)
     */
    private CronSchedule(BitSet minutes, BitSet hours, BitSet daysOfMonth, BitSet months, BitSet daysOfWeek) {
        this.minutes = minutes;
        this.hours = hours;
        this.daysOfMonth = daysOfMonth;
        this.months = months;
        this.daysOfWeek = daysOfWeek;
    }

    /**
     * Parses a 5-field cron expression ({@code min hour dom month dow}).
     *
     * @param expression non-empty 5-field cron expression
     * @return compiled cron schedule
     * @throws IllegalArgumentException if the expression is blank, has the wrong field count, or contains invalid values
     */
    public static CronSchedule parseCron(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("Expected a non-empty 5-field cron expression.");
        }
        String[] fields = expression.strip().split("\\s+");
        if (fields.length != 5) {
            throw new IllegalArgumentException("Expected 5 cron fields (min hour dom month dow): " + expression);
        }
        return new CronSchedule(
                parseField(fields[0], 0, 59),
                parseField(fields[1], 0, 23),
                parseField(fields[2], 1, 31),
                parseField(fields[3], 1, 12),
                parseField(fields[4], 0, 7));
    }

    /**
     * Parses an {@code every N second(s)|minute(s)|hour(s)} interval schedule.
     *
     * @param schedule schedule string to inspect
     * @return parsed interval duration, or {@code null} if {@code schedule} is not an interval expression
     * @throws IllegalArgumentException if the interval syntax, count, or unit is invalid
     */
    public static Duration parseInterval(String schedule) {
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

    /**
     * Parses either {@code every day at HH:MM} or a standard 5-field cron expression.
     *
     * @param schedule schedule string to parse
     * @return compiled cron schedule
     * @throws IllegalArgumentException if the time or cron expression is invalid
     */
    public static CronSchedule parseSchedule(String schedule) {
        String s = schedule.strip();
        if (s.startsWith("every day at ")) {
            String time = s.substring("every day at ".length()).strip();
            String[] hhmm = time.split(":");
            if (hhmm.length != 2) throw new IllegalArgumentException("Invalid time: " + time);
            int hour = Integer.parseInt(hhmm[0]);
            int minute = Integer.parseInt(hhmm[1]);
            return parseCron(minute + " " + hour + " * * *");
        }
        return parseCron(s);
    }

    /**
     * Reports whether the given zoned timestamp satisfies all five cron fields.
     *
     * @param time zoned date-time to test
     * @return {@code true} if the schedule matches {@code time}
     */
    public boolean matches(ZonedDateTime time) {
        int dow = time.getDayOfWeek().getValue() % 7; // Sunday = 0, Monday = 1 ... Saturday = 6
        boolean dowMatch = daysOfWeek.get(dow) || (dow == 0 && daysOfWeek.get(7));
        return minutes.get(time.getMinute())
                && hours.get(time.getHour())
                && daysOfMonth.get(time.getDayOfMonth())
                && months.get(time.getMonthValue())
                && dowMatch;
    }

    /**
     * Parses a single cron field supporting wildcards ({@code *}), comma-separated lists,
     * inclusive ranges ({@code a-b}), and step intervals ({@code /n}).
     *
     * @param raw field text to parse
     * @param min inclusive minimum allowed value
     * @param max inclusive maximum allowed value
     * @return bitset of matching field values
     * @throws IllegalArgumentException on empty segments, reversed ranges, or out-of-range numbers
     */
    private static BitSet parseField(String raw, int min, int max) {
        var bits = new BitSet(max + 1);
        for (String part : raw.split(",", -1)) {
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

    /**
     * Parses an integer cron token and verifies it falls within {@code [min, max]}.
     *
     * @param text numeric text to parse
     * @param min  inclusive minimum value
     * @param max  inclusive maximum value
     * @return parsed integer value
     * @throws IllegalArgumentException if {@code text} is not a valid integer or lies outside {@code [min, max]}
     */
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
