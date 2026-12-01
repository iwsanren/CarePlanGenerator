package com.page24.backend.repository;

import com.page24.backend.dto.CarePlanVersionSummaryResponse;
import com.page24.backend.entity.CarePlanVersion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CarePlanVersionRepository extends JpaRepository<CarePlanVersion, Long> {

    /**
     * Locks the care plan row until the transaction ends, so that two writers of the same plan number their versions
     * one after the other. It has to be a statement of its own, before the highest number is read: a statement that
     * waits for a lock still sees the data as it was when the statement started.
     */
    @Query(value = "SELECT id FROM care_plans WHERE id = :carePlanId FOR UPDATE", nativeQuery = true)
    Optional<Long> lockCarePlan(@Param("carePlanId") long carePlanId);

    @Query("select coalesce(max(v.versionNo), 0) from CarePlanVersion v where v.carePlan.id = :carePlanId")
    int highestVersionNo(@Param("carePlanId") long carePlanId);

    /** Newest first, without the content: the list does not read it from the database. */
    @Query("""
            select new com.page24.backend.dto.CarePlanVersionSummaryResponse(
                       v.versionNo, v.source, v.createdAt, v.createdBySubject, v.sectionStatus, v.allergyStatus)
              from CarePlanVersion v
             where v.carePlan.id = :carePlanId
             order by v.versionNo desc""")
    List<CarePlanVersionSummaryResponse> findSummaries(@Param("carePlanId") long carePlanId);

    Optional<CarePlanVersion> findByCarePlanIdAndVersionNo(Long carePlanId, int versionNo);
}
