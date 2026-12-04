package com.page24.backend.repository;

import com.page24.backend.entity.OrderImport;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface OrderImportRepository extends JpaRepository<OrderImport, Long> {

    @Transactional
    @Modifying
    @Query("update OrderImport i set i.fileContent = null, i.fileDeletedAt = :now "
            + "where i.id = :id and i.fileContent is not null")
    int clearFile(@Param("id") Long id, @Param("now") Instant now);

    @Query("select i.id from OrderImport i where i.fileContent is not null and i.createdAt < :cutoff order by i.id")
    List<Long> findIdsWithFileCreatedBefore(@Param("cutoff") Instant cutoff);

    /** Records who starts a run and forgets why an earlier one stopped. */
    @Transactional
    @Modifying
    @Query("update OrderImport i set i.runBySubject = :subject, i.stoppedAtLine = null, i.stoppedReason = null "
            + "where i.id = :id")
    int startRunBy(@Param("id") Long id, @Param("subject") String subject);

    @Transactional
    @Modifying
    @Query("update OrderImport i set i.stoppedAtLine = :line, i.stoppedReason = :reason where i.id = :id")
    int markStopped(@Param("id") Long id, @Param("line") int line, @Param("reason") String reason);
}
