package com.page24.backend.repository;

import com.page24.backend.entity.CarePlan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.List;
import java.util.Collection;

@Repository
public interface CarePlanRepository extends JpaRepository<CarePlan, Long> {
    Optional<CarePlan> findByOrderId(Long orderId);
    List<CarePlan> findByOrderIn(List<com.page24.backend.entity.Order> orders);

    @Query("""
            select cp.order.id
            from CarePlan cp
            where cp.order.patient.id = :patientId
              and cp.status in :statuses
            order by cp.order.id
            """)
    List<Long> findOrderIdsByPatientIdAndStatusIn(
            @Param("patientId") Long patientId,
            @Param("statuses") Collection<CarePlan.Status> statuses
    );

    /** The order medication and the allergy record of the care plan's patient, for the rule checks. */
    @Query("""
            select new com.page24.backend.repository.CarePlanPatientContext(p.id, p.allergies, o.medicationName)
            from CarePlan cp join cp.order o join o.patient p
            where cp.id = :carePlanId
            """)
    Optional<CarePlanPatientContext> findPatientContext(@Param("carePlanId") long carePlanId);

    @Query("select cp.id from CarePlan cp where cp.order.id = :orderId")
    Optional<Long> findIdByOrderId(@Param("orderId") Long orderId);

    /** Read with a statement of its own: unlike findById it never answers from the persistence context. */
    @Query("select cp.status from CarePlan cp where cp.id = :carePlanId")
    Optional<CarePlan.Status> findStatusById(@Param("carePlanId") long carePlanId);
}

