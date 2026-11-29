package com.example.rtp.shared;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.Task;
import org.springframework.scheduling.config.TaskExecutionOutcome;
import org.springframework.stereotype.Component;

/**
 * Pauses and resumes the {@code @Scheduled} jobs at runtime, for the workbench's Control tab. A paused job is
 * cancelled (a run in progress finishes); resuming schedules it again with its configured interval or cron expression. The state
 * lives in memory: a restart brings every job back as configured. Empty when scheduling is off (tests).
 */
@Component
public class ScheduleControl {

    private static final Logger log = LoggerFactory.getLogger(ScheduleControl.class);
    private static final Pattern METHOD = Pattern.compile("([A-Za-z0-9_$]+)\\.([A-Za-z0-9_]+)$");

    /** interval is set for fixed-delay jobs, cron for cron jobs (e.g. "0 30 2 * * *", UTC). */
    public record Job(String id, Duration interval, String cron, boolean enabled, Instant lastRun, String lastStatus,
                      String lastError, Instant nextRun) {
    }

    private static final class Entry {
        final Task task;
        final Duration interval;
        final String cron;
        final Trigger trigger;
        ScheduledTask original;
        ScheduledFuture<?> resumed;
        boolean enabled = true;

        Entry(ScheduledTask original, Duration interval, String cron, Trigger trigger) {
            this.original = original;
            this.task = original.getTask();
            this.interval = interval;
            this.cron = cron;
            this.trigger = trigger;
        }
    }

    private final ObjectProvider<ScheduledTaskHolder> holders;
    private final ObjectProvider<TaskScheduler> schedulers;
    private Map<String, Entry> entries;

    ScheduleControl(ObjectProvider<ScheduledTaskHolder> holders, ObjectProvider<TaskScheduler> schedulers) {
        this.holders = holders;
        this.schedulers = schedulers;
    }

    public synchronized List<Job> list() {
        List<Job> jobs = new ArrayList<>();
        entries().forEach((id, e) -> jobs.add(view(id, e)));
        jobs.sort(Comparator.comparing(Job::id));
        return jobs;
    }

    public synchronized Optional<Job> setEnabled(String id, boolean enabled) {
        Entry e = entries().get(id);
        if (e == null) {
            return Optional.empty();
        }
        if (e.enabled != enabled) {
            if (enabled) {
                TaskScheduler scheduler = schedulers.getIfAvailable();
                if (scheduler == null) {
                    throw new IllegalStateException("No TaskScheduler to resume " + id);
                }
                e.resumed = e.trigger != null ? scheduler.schedule(e.task.getRunnable(), e.trigger)
                        : scheduler.scheduleWithFixedDelay(e.task.getRunnable(), Instant.now().plus(e.interval), e.interval);
            } else {
                if (e.original != null) {
                    e.original.cancel(false);
                    e.original = null;
                }
                if (e.resumed != null) {
                    e.resumed.cancel(false);
                    e.resumed = null;
                }
            }
            e.enabled = enabled;
            log.warn("Scheduled job {} {}", id, enabled ? "resumed" : "paused");
        }
        return Optional.of(view(id, e));
    }

    /** Pauses every job; returns the ids that were running so {@link #resume} can restore exactly those. */
    public synchronized List<String> pauseAll() {
        List<String> wereOn = entries().entrySet().stream().filter(x -> x.getValue().enabled).map(Map.Entry::getKey).toList();
        wereOn.forEach(id -> setEnabled(id, false));
        return wereOn;
    }

    public synchronized void resume(List<String> ids) {
        ids.forEach(id -> setEnabled(id, true));
    }

    private Map<String, Entry> entries() {
        if (entries == null) {
            entries = new LinkedHashMap<>();
            ScheduledTaskHolder holder = holders.getIfAvailable();
            if (holder != null) {
                for (ScheduledTask st : holder.getScheduledTasks()) {
                    if (st.getTask() instanceof IntervalTask interval) {
                        entries.put(idOf(st.getTask()), new Entry(st, interval.getIntervalDuration(), null, null));
                    } else if (st.getTask() instanceof CronTask cron) {
                        entries.put(idOf(st.getTask()), new Entry(st, null, cron.getExpression(), cron.getTrigger()));
                    }
                }
            }
        }
        return entries;
    }

    /** "FileActPoller.poll" from the scheduled method's runnable. */
    static String idOf(Task task) {
        String s = String.valueOf(task.getRunnable());
        Matcher m = METHOD.matcher(s);
        return m.find() ? m.group(1) + "." + m.group(2) : s;
    }

    private static Job view(String id, Entry e) {
        TaskExecutionOutcome last = e.task.getLastExecutionOutcome();
        Instant next = null;
        if (e.enabled && e.original != null) {
            next = e.original.nextExecution();
        } else if (e.enabled && e.resumed != null) {
            next = Instant.now().plusMillis(e.resumed.getDelay(TimeUnit.MILLISECONDS));
        }
        Throwable error = last == null ? null : last.throwable();
        return new Job(id, e.interval, e.cron, e.enabled, last == null ? null : last.executionTime(),
                last == null || last.status() == null ? null : last.status().name(),
                error == null ? null : error.getClass().getSimpleName() + ": " + error.getMessage(), next);
    }
}
