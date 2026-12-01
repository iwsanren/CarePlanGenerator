package com.page24.backend.dto;

import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.Order;
import com.page24.backend.repository.OrderListRow;
import org.springframework.stereotype.Component;

import java.time.ZoneOffset;
import java.util.Locale;

/**
 * OrderMapper - maps persistence entities to API response DTOs.
 *
 * Converts the Order and CarePlan entities into the OrderResponse shape expected by the frontend.
 * This follows the view-object assembly pattern: copy common properties and populate derived fields.
 *
 * Keeping this mapping separate preserves clear boundaries:
 * - Controllers do not need to know how a response is assembled.
 * - Services do not need to know the frontend response format.
 * - Mappers transform data only; they do not apply business rules.
 */
@Component
public class OrderMapper {

    /**
     * Converts an Order and its CarePlan into the response returned to the frontend.
     *
     * This logic previously lived in OrderController's toResponse() method.
     */
    public OrderResponse toResponse(Order order, CarePlan carePlan) {
        OrderResponse response = new OrderResponse();
        response.setId(order.getId());
        response.setPatientId(order.getPatient().getId());
        response.setProviderId(order.getProvider().getId());
        response.setPatientFirstName(order.getPatient().getFirstName());
        response.setPatientLastName(order.getPatient().getLastName());
        response.setPatientMrn(order.getPatient().getMrn());
        response.setPatientDateOfBirth(order.getPatient().getDateOfBirth());
        response.setProviderName(order.getProvider().getName());
        response.setProviderNpi(order.getProvider().getNpi());
        response.setMedicationName(order.getMedicationName());
        response.setReportedAllergies(order.getReportedAllergies());
        response.setResultType("SUCCESS");
        response.setRequiresConfirm(false);

        if (carePlan != null) {
            response.setStatus(carePlan.getStatus().name());
            // Expose the generated plan only after generation has completed.
            if (carePlan.getStatus() == CarePlan.Status.COMPLETED) {
                response.setCarePlanContent(carePlan.getContent());
            }
        } else {
            response.setStatus("PENDING");
        }

        return response;
    }

    /** Maps an order to the smaller shape required by GET /api/orders. */
    public OrderListItemResponse toListItemResponse(OrderListRow row) {
        String patientName = String.format("%s %s", row.patientFirstName(), row.patientLastName()).trim();

        return new OrderListItemResponse(
                row.id(),
                patientName,
                row.patientMrn(),
                row.medicationName(),
                row.status().name().toLowerCase(Locale.ROOT),
                row.createdAt().atOffset(ZoneOffset.UTC).toInstant(),
                row.providerName(),
                row.providerNpi()
        );
    }
}

