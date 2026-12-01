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
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.hibernate.annotations.SourceType;

import java.time.Instant;

/**
 * One content a care plan has had. Written once by CarePlanVersionRecorder and never changed. The content is patient
 * data: there is deliberately no toString, so the object cannot carry it into a log.
 *
 * The result of the rule checks that ran when the version was written is part of the row (V8): two statuses and the
 * detail as JSON. All three are NULL for a version written before the checks existed. The detail is patient data too.
 *
 * The table is created by V6__care_plan_versions.sql. The mapping repeats the names of its constraints because on an
 * empty database Hibernate adds the foreign key from here, after V6 has run.
 */
@Entity
@Table(name = "care_plan_versions",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_care_plan_versions_number", columnNames = {"care_plan_id", "version_no"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CarePlanVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Deleting the care plan (a patient is deleted) deletes its versions, in the database. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "care_plan_id", nullable = false,
            foreignKey = @ForeignKey(name = "fk_care_plan_versions_care_plan"))
    @OnDelete(action = OnDeleteAction.CASCADE)
    private CarePlan carePlan;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 20)
    private Source source;

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(name = "created_by_subject", nullable = false)
    private String createdBySubject;

    /** By the database clock, like the other times the Kafka path writes. */
    @CreationTimestamp(source = SourceType.DB)
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** The names of RuleStatus, as text: the database has no say in what a check may report. */
    @Column(name = "section_status", length = 30)
    private String sectionStatus;

    @Column(name = "allergy_status", length = 30)
    private String allergyStatus;

    /** A RuleCheckResult as JSON. */
    @Column(name = "rule_check", columnDefinition = "TEXT")
    private String ruleCheck;

    public CarePlanVersion(CarePlan carePlan, int versionNo, Source source, String content, String createdBySubject,
                           String sectionStatus, String allergyStatus, String ruleCheck) {
        this.carePlan = carePlan;
        this.versionNo = versionNo;
        this.source = source;
        this.content = content;
        this.createdBySubject = createdBySubject;
        this.sectionStatus = sectionStatus;
        this.allergyStatus = allergyStatus;
        this.ruleCheck = ruleCheck;
    }

    public enum Source {
        GENERATED,
        UPLOADED
    }
}
