package com.kerosenelabs.jingle;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests parsing, schedule normalization, execution, and static validation of scheduled
 * background jobs inside resource definitions.
 */
class JobsTest {
    /**
     * Verifies parsing and execution of {@code every N minutes}, {@code every hour},
     * {@code every day at "HH:mm"}, and raw cron {@code schedule} jobs via {@link Program#runJob}.
     */
    @Test
    void parsesAndRunsScheduledJobsInsideAResource() {
        var checker = new ResourceChecker();
        checker.newScope().definition("resources/tasks/task.jgl", """
                web resource Task
                    function compute returns Number
                        return 21 times 2

                    function heartbeat returns Text
                        return "ok"

                    every 15 minutes
                        run compute

                    every hour
                        run heartbeat

                    every day at "09:30"
                        run heartbeat

                    schedule "*/5 * * * *"
                        run compute

                    endpoint GET "/"
                        allow public
                        return {"status": "up"} with 200
                """);
        var program = checker.check();
        var jobs = program.jobs();
        assertEquals(4, jobs.size());
        assertEquals("every 15 minutes", jobs.get(0).schedule());
        assertEquals("every 1 hours", jobs.get(1).schedule());
        assertEquals("every day at 09:30", jobs.get(2).schedule());
        assertEquals("*/5 * * * *", jobs.get(3).schedule());
        assertEquals(42L, program.runJob(jobs.get(0)));
        assertEquals("ok", program.runJob(jobs.get(1)));
    }

    /**
     * Verifies that zero intervals, unsupported units, invalid times of day, unknown
     * target functions, and functions requiring arguments are rejected with {@link SourceError}.
     */
    @Test
    void rejectsInvalidIntervalsTimesAndTargets() {
        for (String bad : List.of(
                "web resource Task\n    function ping returns Text\n        return \"ok\"\n    every 0 minutes\n        run ping\n    endpoint GET \"/\"\n        allow public\n        return {\"ok\": true} with 200\n",
                "web resource Task\n    function ping returns Text\n        return \"ok\"\n    every 5 weeks\n        run ping\n    endpoint GET \"/\"\n        allow public\n        return {\"ok\": true} with 200\n",
                "web resource Task\n    function ping returns Text\n        return \"ok\"\n    every day at \"25:99\"\n        run ping\n    endpoint GET \"/\"\n        allow public\n        return {\"ok\": true} with 200\n",
                "web resource Task\n    every 5 minutes\n        run missing\n    endpoint GET \"/\"\n        allow public\n        return {\"ok\": true} with 200\n",
                "web resource Task\n    function needsArg returns Number\n        accepts x as Number\n        return x\n    every 5 minutes\n        run needsArg\n    endpoint GET \"/\"\n        allow public\n        return {\"ok\": true} with 200\n")) {
            assertThrows(SourceError.class, () -> {
                var checker = new ResourceChecker();
                checker.newScope().definition("resources/tasks/task.jgl", bad);
                checker.check();
            }, bad);
        }
    }
}
