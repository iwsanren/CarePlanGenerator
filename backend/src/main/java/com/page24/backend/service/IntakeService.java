package com.page24.backend.service;

import com.page24.backend.dto.CreateOrderRequest;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.exception.ValidationError;
import com.page24.backend.intake.ClinicBAdapter;
import com.page24.backend.intake.HospitalDAdapter;
import com.page24.backend.intake.IntakeAdapterFactory;
import com.page24.backend.intake.InternalOrder;
import com.page24.backend.intake.PharmaCorp;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Day9 intake service: keep source-specific parse/mapping here,
 * then reuse the existing OrderService business pipeline.
 */
@Service
@PreAuthorize("hasAnyRole('ASSISTANT', 'PHARMACIST')")
@RequiredArgsConstructor
public class IntakeService {

    private final Validator validator;
    private final OrderService orderService;
    private final IntakeAdapterFactory intakeAdapterFactory;

    private final PharmaCorp pharmaCorp = new PharmaCorp();

    public OrderResponse createFromClinicBJson(String rawJson, Boolean confirm) {
        ClinicBAdapter clinicBAdapter = intakeAdapterFactory.getAdapter("clinic-b", ClinicBAdapter.class);
        ClinicBAdapter.ClinicBPayload payload = clinicBAdapter.parse(rawJson);

        InternalOrder internalOrder = clinicBAdapter.transform(payload);
        clinicBAdapter.validate(internalOrder);

        CreateOrderRequest mappedRequest = toCreateOrderRequest(internalOrder, payload, confirm);
        validateMappedRequest(mappedRequest);
        return orderService.createOrder(mappedRequest);
    }

    //TODO:
    // Parse Hospital D CSV input and return the resulting order response to the controller.
    public OrderResponse createFromHospitalDCsv(String rawCsv, boolean confirm){
        HospitalDAdapter hospitalDAdapter = intakeAdapterFactory.getAdapter("hospital-d", HospitalDAdapter.class);
        HospitalDAdapter.HospitalDPayload payload = hospitalDAdapter.parse(rawCsv);

        InternalOrder internalOrder = hospitalDAdapter.transform(payload);
        hospitalDAdapter.validate(internalOrder);

        CreateOrderRequest mappedRequest = toCreateOrderRequest(
                internalOrder,
                payload.getMedicationHistory(),
                payload.getClinicalNotes(),
                confirm
        );
        validateMappedRequest(mappedRequest);
        return orderService.createOrder(mappedRequest);
    }

    /**
     * One row of a bulk import: Hospital D values by column name, plus the allergies column that only the import
     * has. Never confirmed: nobody has seen the warnings of a row, so a row that needs confirmation is refused.
     */
    public OrderResponse createFromHospitalDRow(Map<String, String> columns, String allergies) {
        HospitalDAdapter hospitalDAdapter = intakeAdapterFactory.getAdapter("hospital-d", HospitalDAdapter.class);
        HospitalDAdapter.HospitalDPayload payload = hospitalDAdapter.fromColumns(columns);

        InternalOrder internalOrder = hospitalDAdapter.transform(payload);
        internalOrder.getPatient().setAllergies(allergies == null || allergies.isBlank() ? null : allergies.trim());
        hospitalDAdapter.validate(internalOrder);

        CreateOrderRequest mappedRequest = toCreateOrderRequest(
                internalOrder, payload.getMedicationHistory(), payload.getClinicalNotes(), false);
        validateMappedRequest(mappedRequest);
        return orderService.createOrder(mappedRequest);
    }

    public OrderResponse createFromPharmaCorpXml(String rawXml, Boolean confirm) {
        PharmaCorp.PharmaCorpPayload payload = parsePharmaCorpXml(rawXml);
        validatePharmaPayload(payload);

        CreateOrderRequest mappedRequest = pharmaCorp.toCreateOrderRequest(payload, confirm);
        validateMappedRequest(mappedRequest);
        return orderService.createOrder(mappedRequest);
    }

    // Only the parsing step is guarded: that is where an IllegalArgumentException means "this XML cannot be read".
    // If the same exception came out of the order pipeline it is a server-side failure, and calling it an invalid XML
    // would send the caller (and whoever reads the logs) in the wrong direction.
    private PharmaCorp.PharmaCorpPayload parsePharmaCorpXml(String rawXml) {
        try {
            return pharmaCorp.parseInput(rawXml);
        } catch (IllegalArgumentException e) {
            throw new ValidationError("INVALID_PHARMA_XML", "PharmaCorp XML payload is invalid");
        }
    }

    private CreateOrderRequest toCreateOrderRequest(
            InternalOrder internalOrder,
            ClinicBAdapter.ClinicBPayload payload,
            Boolean confirm
    ) {
        return toCreateOrderRequest(internalOrder, payload.getMedHx(), payload.getClinicalNotes(), confirm);
    }

    private CreateOrderRequest toCreateOrderRequest(
            InternalOrder internalOrder,
            List<String> medicationHistory,
            String clinicalNotes,
            Boolean confirm
    ) {
        CreateOrderRequest request = new CreateOrderRequest();

        request.setPatientFirstName(internalOrder.getPatient().getFirstName());
        request.setPatientLastName(internalOrder.getPatient().getLastName());
        request.setPatientMrn(internalOrder.getPatient().getMrn());
        request.setPatientDateOfBirth(internalOrder.getPatient().getDateOfBirth());
        request.setPatientAllergies(internalOrder.getPatient().getAllergies());

        request.setProviderName(internalOrder.getProvider().getName());
        request.setProviderNpi(internalOrder.getProvider().getNpi());

        request.setMedicationName(internalOrder.getMedication().getName());
        request.setPrimaryDiagnosis(internalOrder.getDiagnosis().getPrimaryDiagnosis());
        request.setAdditionalDiagnoses(internalOrder.getDiagnosis().getAdditionalDiagnoses());
        request.setMedicationHistory(medicationHistory);
        request.setPatientRecords(clinicalNotes);
        request.setConfirm(Boolean.TRUE.equals(confirm));

        return request;
    }

    private void validateMappedRequest(CreateOrderRequest request) {
        Set<ConstraintViolation<CreateOrderRequest>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
    }

    private void validatePharmaPayload(PharmaCorp.PharmaCorpPayload payload) {
        if (payload == null) {
            throw new ValidationError("INVALID_PHARMA_XML", "PharmaCorp XML payload is invalid");
        }
    }
}
