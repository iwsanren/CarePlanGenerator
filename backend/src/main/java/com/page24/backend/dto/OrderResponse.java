package com.page24.backend.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * The API response returned to the frontend after an order request is processed,
 * such as the result of a query or submission.
 */
@Data
public class OrderResponse {
    private Long id;
    private Long patientId;
    private Long providerId;
    private String patientFirstName;
    private String patientLastName;
    private String patientMrn;
    private LocalDate patientDateOfBirth;
    private String providerName;
    private String providerNpi;
    private String medicationName;
    private String status;
    private String carePlanContent;
    // Allergies entered with this order that were not written to the patient record; null when there are none.
    private String reportedAllergies;

    // High-level outcome classification for the request (SUCCESS or WARNING).
    private String resultType;
    private String message;
    private List<Warning> warnings;
    private Boolean requiresConfirm;
}

