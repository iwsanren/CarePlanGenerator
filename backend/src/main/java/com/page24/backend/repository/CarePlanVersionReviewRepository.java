package com.page24.backend.repository;

import com.page24.backend.entity.CarePlanVersionReview;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CarePlanVersionReviewRepository extends JpaRepository<CarePlanVersionReview, Long> {

    /** The state of a version is its latest decision; none means it has not been reviewed. */
    @Query("""
            select r from CarePlanVersionReview r
             where r.version.id = :versionId
               and r.id = (select max(x.id) from CarePlanVersionReview x where x.version.id = :versionId)""")
    Optional<CarePlanVersionReview> findLatest(@Param("versionId") long versionId);

    /** The latest decision of every version of a care plan that has one. */
    @Query("""
            select r from CarePlanVersionReview r join fetch r.version v
             where v.carePlan.id = :carePlanId
               and r.id = (select max(x.id) from CarePlanVersionReview x where x.version = v)""")
    List<CarePlanVersionReview> findLatestOfCarePlan(@Param("carePlanId") long carePlanId);
}
