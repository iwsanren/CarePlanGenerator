package com.page24.backend.batch;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs imports one after the other on one thread of its own: two files processed at the same time would not see each
 * other's orders in the duplicate checks.
 *
 * <p>An import is "held" from the moment it is reserved until its run has ended, so queued and running ones both count.
 * This is knowledge of this process only: the application is expected to run as one instance.
 */
@Slf4j
@Component
@Profile("!lambda")
class OrderImportLauncher {

    private final JobOperator jobOperator;
    private final JobRepository jobRepository;
    private final Job orderImportJob;
    private final Set<Long> held = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "order-import"));

    OrderImportLauncher(JobOperator jobOperator, JobRepository jobRepository, Job orderImportJob) {
        this.jobOperator = jobOperator;
        this.jobRepository = jobRepository;
        this.orderImportJob = orderImportJob;
    }

    /** False if the import is already queued or running here. */
    boolean reserve(long importId) {
        return held.add(importId);
    }

    void release(long importId) {
        held.remove(importId);
    }

    boolean holds(long importId) {
        return held.contains(importId);
    }

    /** Queues a reserved import; the reservation ends with the run. */
    void launch(long importId) {
        try {
            executor.execute(() -> {
                try {
                    run(importId);
                } finally {
                    release(importId);
                }
            });
        } catch (RuntimeException e) {
            release(importId);
            throw e;
        }
    }

    Optional<JobExecution> lastExecution(long importId) {
        JobInstance instance = jobRepository.getJobInstance(OrderImportJobConfig.JOB_NAME, parameters(importId));
        if (instance == null) {
            return Optional.empty();
        }
        // not getLastJobExecution: for an instance without any execution it throws instead of returning nothing
        return jobRepository.getJobExecutions(instance).stream().max(Comparator.comparingLong(JobExecution::getId));
    }

    private void run(long importId) {
        try {
            Optional<JobExecution> last = lastExecution(importId);
            if (last.isEmpty()) {
                start(importId);
            } else {
                restart(last.get());
            }
        } catch (Exception e) {
            // the class name only, see OrderImportStoppedException
            log.error("Order import {} could not be run: {}", importId, e.getClass().getSimpleName());
        }
    }

    private void start(long importId) throws Exception {
        JobParameters parameters = parameters(importId);
        JobInstance leftOver = jobRepository.getJobInstance(OrderImportJobConfig.JOB_NAME, parameters);
        if (leftOver != null) {
            // the process died between creating the instance and its first execution; Batch cannot start such a one
            jobRepository.deleteJobInstance(leftOver);
        }
        jobOperator.start(orderImportJob, parameters);
    }

    private void restart(JobExecution last) throws Exception {
        JobExecution execution = last;
        if (execution.isRunning()) {
            // nothing runs it any more (it is held here and this is the only thread): the process died during a run
            execution = jobOperator.recover(execution);
        }
        jobOperator.restart(execution);
    }

    private static JobParameters parameters(long importId) {
        return new JobParametersBuilder().addLong(OrderImportJobConfig.IMPORT_ID, importId).toJobParameters();
    }

    @PreDestroy
    void shutdown() {
        // queued imports stay without an execution and can be started with a restart
        executor.shutdownNow();
    }
}
