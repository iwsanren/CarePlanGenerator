package com.page24.backend.repository;

import com.page24.backend.entity.Patient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface PatientRepository extends JpaRepository<Patient, Long> {
    Optional<Patient> findByMrn(String mrn);
    Optional<Patient> findFirstByFirstNameIgnoreCaseAndLastNameIgnoreCaseAndDateOfBirth(
            String firstName,
            String lastName,
            java.time.LocalDate dateOfBirth
    );
    List<Patient> findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(String firstName, String lastName);
    Page<Patient> findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(
            String firstName,
            String lastName,
            Pageable pageable
    );

    List<Patient> findByFirstNameIgnoreCaseAndLastNameIgnoreCase(String firstName, String lastName);

    /** Same lookup as above, but ignoring one patient: used when updating, so a patient is not its own duplicate. */
    Optional<Patient> findFirstByFirstNameIgnoreCaseAndLastNameIgnoreCaseAndDateOfBirthAndIdNot(
            String firstName,
            String lastName,
            java.time.LocalDate dateOfBirth,
            Long id
    );

    /**
     * Fills an empty allergy record, only while it still holds what the caller read (or nothing).
     *
     * @return 0 if another request has written the record in the meantime
     */
    @Modifying
    @Query("update Patient p set p.allergies = :allergies, p.updatedAt = :now "
            + "where p.id = :id and (p.allergies is null or p.allergies = :seen)")
    int fillAllergies(@Param("id") Long id, @Param("seen") String seen,
                      @Param("allergies") String allergies, @Param("now") LocalDateTime now);

    /** The value in the database, not the one of an entity already loaded. */
    @Query("select p.allergies from Patient p where p.id = :id")
    String findAllergiesById(@Param("id") Long id);
}

