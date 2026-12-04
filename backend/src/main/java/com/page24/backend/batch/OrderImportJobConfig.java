package com.page24.backend.batch;

import com.page24.backend.repository.OrderImportRepository;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.support.transaction.ResourcelessTransactionManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.time.Clock;

/**
 * The bulk order import job: one step that handles one row per chunk. The job parameter is the import id only; names,
 * MRNs and file contents never reach the BATCH_* tables.
 *
 * <p>The step has no database transaction of its own (ResourcelessTransactionManager): OrderImportRowProcessor opens
 * one per row. What is already done is read from order_import_rows, not from the batch metadata, so a restart is right
 * even if the process died between a commit and the update of that metadata.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!lambda")
class OrderImportJobConfig {

    static final String JOB_NAME = "orderImportJob";
    static final String IMPORT_ID = "importId";

    @Bean
    Job orderImportJob(JobRepository jobRepository, Step orderImportStep, OrderImportRepository imports, Clock clock) {
        return new JobBuilder(JOB_NAME, jobRepository)
                .listener(deleteFileOnCompletion(imports, clock))
                .start(orderImportStep)
                .build();
    }

    @Bean
    Step orderImportStep(JobRepository jobRepository, OrderImportReader orderImportReader,
                         OrderImportRowProcessor processor) {
        ItemWriter<OrderImportItem> writer = chunk -> chunk.getItems()
                .forEach(item -> processor.process(item.importId(), item.runBySubject(), item.row()));
        return new StepBuilder("orderImportStep", jobRepository)
                .<OrderImportItem, OrderImportItem>chunk(1)
                .transactionManager(new ResourcelessTransactionManager())
                .reader(orderImportReader)
                .writer(writer)
                .build();
    }

    @Bean
    @StepScope
    OrderImportReader orderImportReader(@Value("#{jobParameters['" + IMPORT_ID + "']}") Long importId,
                                        OrderImportRepository imports) {
        return new OrderImportReader(importId, imports);
    }

    private static JobExecutionListener deleteFileOnCompletion(OrderImportRepository imports, Clock clock) {
        return new JobExecutionListener() {
            @Override
            public void afterJob(JobExecution execution) {
                Long importId = execution.getJobParameters().getLong(IMPORT_ID);
                if (execution.getStatus() == BatchStatus.COMPLETED && importId != null) {
                    imports.clearFile(importId, clock.instant());
                }
            }
        };
    }
}
