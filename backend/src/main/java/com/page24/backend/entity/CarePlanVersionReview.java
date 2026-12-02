package com.page24.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * A decision on a care plan version, written once and never changed (V9__care_plan_version_reviews.sql). The reason of
 * a return can contain patient data: there is deliberately no toString, so the object cannot carry it into a log.
 * The names of the constraints are repeated here because on an empty database Hibernate looks at them after V9.
 */
@Entity
@Table(name = "care_plan_version_reviews")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CarePlanVersionReview {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Deleting the version (with its care plan) deletes its decisions, in the database. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "care_plan_version_id", nullable = false,
            foreignKey = @ForeignKey(name = "fk_care_plan_version_reviews_version"))
    @OnDelete(action = OnDeleteAction.CASCADE)
    private CarePlanVersion version;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false, length = 20)
    private Decision decision;

    @Column(name = "reviewer_subject", nullable = false)
    private String reviewerSubject;

    @Column(name = "decided_at", nullable = false)
    private Instant decidedAt;

    /** Why the version was returned; null for an approval. */
    @Column(name = "reason", columnDefinition = "TEXT")
    private String reason;

    /** Whether the reviewer confirmed to have seen the check results; only filled for an approval. */
    @Column(name = "checks_acknowledged")
    private Boolean checksAcknowledged;

    private CarePlanVersionReview(CarePlanVersion version, Decision decision, String reviewerSubject, String reason,
                                  Boolean checksAcknowledged) {
        this.version = version;
        this.decision = decision;
        this.reviewerSubject = reviewerSubject;
        // microseconds, like the column, so that what is returned equals what is read back
        this.decidedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        this.reason = reason;
        this.checksAcknowledged = checksAcknowledged;
    }

    public static CarePlanVersionReview approval(CarePlanVersion version, String reviewerSubject,
                                                 boolean checksAcknowledged) {
        return new CarePlanVersionReview(version, Decision.APPROVED, reviewerSubject, null, checksAcknowledged);
    }

    public static CarePlanVersionReview returned(CarePlanVersion version, String reviewerSubject, String reason) {
        return new CarePlanVersionReview(version, Decision.RETURNED, reviewerSubject, reason, null);
    }

    public enum Decision {
        APPROVED,
        RETURNED
    }
}
