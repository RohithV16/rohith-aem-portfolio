package com.rohithaem.portfolio.core.jobs;

import io.github.rohithv16.aem.jobmanager.api.PhaseLog;
import org.apache.sling.event.jobs.Job;
import org.apache.sling.event.jobs.consumer.JobExecutionContext;
import org.apache.sling.event.jobs.consumer.JobExecutionResult;
import org.apache.sling.event.jobs.consumer.JobExecutor;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * Minimal, parameter-tweakable Sling {@link JobExecutor} for testing AEM Job Manager features.
 *
 * <p>Registered on topic {@value #TOPIC} and uses {@link PhaseLog} from {@code aem-job-manager.core}
 * to emit structured phase cards in the Job Detail view.</p>
 *
 * <h2>Supported job properties</h2>
 * <ul>
 *   <li>{@code outcome} — {@code OK} (default), {@code FAILED} (retryable failure),
 *       {@code CANCEL} (permanent cancellation), or {@code THROW} (throws IllegalStateException).</li>
 *   <li>{@code durationMs} — total sleep duration in ms (0–600000, default 0).</li>
 *   <li>{@code steps} — number of progress steps / phase cards (1–40, default 1).</li>
 *   <li>{@code failAtStep} — 1-based step to trigger a non-OK outcome at (default: last step).</li>
 *   <li>{@code message} — custom result/failure message (default based on outcome).</li>
 *   <li>{@code logLines} — extra progress log lines to emit (0–50, default 0).</li>
 *   <li>{@code ignoreStop} — when {@code true}, ignores cooperative stop requests to test
 *       {@code 202 STOP_REQUESTED} polling (default {@code false}).</li>
 * </ul>
 *
 * <p>Any extra job properties (for example {@code apiToken}, {@code password}, {@code safeKey})
 * remain on the Sling job untouched so property redaction, search, and trigger templates can be
 * exercised directly from the Trigger job dashboard.</p>
 */
@Component(
        service = JobExecutor.class,
        property = {
                JobExecutor.PROPERTY_TOPICS + "=" + DemoJobExecutor.TOPIC,
                "service.description=Portfolio tweakable demo job executor for AEM Job Manager testing"
        }
)
public class DemoJobExecutor implements JobExecutor {

    public static final String TOPIC = "com/rohithaem/portfolio/jobs/demo";

    private static final Logger LOG = LoggerFactory.getLogger(DemoJobExecutor.class);

    private static final long MAX_DURATION_MS = 600_000L;
    private static final long SLEEP_SLICE_MS = 100L;
    private static final int MAX_STEPS = 40;
    private static final int MAX_LOG_LINES = 50;

    @Override
    public JobExecutionResult process(final Job job, final JobExecutionContext context) {
        final String outcome = normalizeOutcome(stringProp(job, "outcome", "OK"));
        final long durationMs = clampLong(longProp(job, "durationMs", 0L), 0L, MAX_DURATION_MS);
        final int steps = clampInt(intProp(job, "steps", 1), 1, MAX_STEPS);
        final int failAtStep = clampInt(intProp(job, "failAtStep", steps), 1, steps);
        final int logLines = clampInt(intProp(job, "logLines", 0), 0, MAX_LOG_LINES);
        final boolean ignoreStop = booleanProp(job, "ignoreStop", false);
        final String message = stringProp(job, "message", defaultMessage(outcome));

        final long perStepMs = durationMs / steps;
        context.initProgress(steps, -1);

        LOG.info("Demo job started: id={}, topic={}, outcome={}, steps={}, durationMs={}, ignoreStop={}",
                job.getId(), job.getTopic(), outcome, steps, durationMs, ignoreStop);

        for (int step = 1; step <= steps; step++) {
            if (!ignoreStop && context.isStopped()) {
                context.log(PhaseLog.line(step, "STOPPED — cancelled cooperatively at step " + step));
                return context.result().message("Stopped at step " + step + ".").cancelled();
            }

            context.log(PhaseLog.line(step, "Step " + step + " of " + steps + " (" + outcome + ")"));

            if (perStepMs > 0 && !sleep(perStepMs, context, ignoreStop)) {
                context.log(PhaseLog.line(step, "STOPPED — interrupted during step " + step));
                return context.result().message("Stopped during step " + step + ".").cancelled();
            }

            if (!"OK".equals(outcome) && step == failAtStep) {
                emitExtraLogs(context, logLines);
                context.log(PhaseLog.line(step, outcome + " — " + message));
                return applyOutcome(context, outcome, message);
            }

            context.incrementProgressCount(1);
        }

        emitExtraLogs(context, logLines);
        return context.result().message(message).succeeded();
    }

    private static JobExecutionResult applyOutcome(final JobExecutionContext context,
                                                   final String outcome,
                                                   final String message) {
        return switch (outcome) {
            case "FAILED" -> context.result().message(message).failed();
            case "CANCEL" -> context.result().message(message).cancelled();
            case "THROW" -> throw new IllegalStateException(message);
            default -> context.result().message(message).succeeded();
        };
    }

    private static void emitExtraLogs(final JobExecutionContext context, final int count) {
        for (int i = 1; i <= count; i++) {
            context.log("demo-log-" + i + ": diagnostic line for testing");
        }
    }

    private static boolean sleep(final long millis, final JobExecutionContext context, final boolean ignoreStop) {
        long remaining = millis;
        while (remaining > 0) {
            if (!ignoreStop && context.isStopped()) {
                return false;
            }
            final long chunk = Math.min(remaining, SLEEP_SLICE_MS);
            try {
                Thread.sleep(chunk);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
            remaining -= chunk;
        }
        return true;
    }

    private static String normalizeOutcome(final String raw) {
        if (raw == null || raw.isBlank()) {
            return "OK";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "FAIL", "FAILED", "ERROR" -> "FAILED";
            case "CANCEL", "CANCELLED", "CANCELED", "DROP", "DROPPED" -> "CANCEL";
            case "THROW", "EXCEPTION" -> "THROW";
            default -> "OK";
        };
    }

    private static String defaultMessage(final String outcome) {
        return switch (outcome) {
            case "FAILED" -> "Demo job failed (retryable).";
            case "CANCEL" -> "Demo job cancelled permanently.";
            case "THROW" -> "Demo job threw an exception.";
            default -> "Demo job completed.";
        };
    }

    private static String stringProp(final Job job, final String key, final String fallback) {
        final Object value = job.getProperty(key);
        if (value == null) {
            return fallback;
        }
        final String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private static int intProp(final Job job, final String key, final int fallback) {
        final Object value = job.getProperty(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static long longProp(final Job job, final String key, final long fallback) {
        final Object value = job.getProperty(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static boolean booleanProp(final Job job, final String key, final boolean fallback) {
        final Object value = job.getProperty(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text.trim());
        }
        return fallback;
    }

    private static int clampInt(final int value, final int min, final int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long clampLong(final long value, final long min, final long max) {
        return Math.max(min, Math.min(max, value));
    }
}
