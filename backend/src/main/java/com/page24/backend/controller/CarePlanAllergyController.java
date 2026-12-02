package com.page24.backend.controller;

import com.page24.backend.dto.PatientAllergiesResponse;
import com.page24.backend.service.CarePlanAllergyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The allergies the rule checks of an order's care plan read, read only. */
@RestController
@RequestMapping("/api/v1/orders/{id}/careplan/allergies")
@RequiredArgsConstructor
@Tag(name = "Orders", description = "Create orders and manage their care plans")
public class CarePlanAllergyController {

    private final CarePlanAllergyService allergyService;

    @Operation(summary = "Get the allergies of the patient of this care plan",
            description = "The patient record, what the patient's orders reported that is not in it, and the two "
                    + "together: the text the rule checks of new versions run against.")
    @GetMapping
    public PatientAllergiesResponse getAllergies(@PathVariable Long id) {
        return allergyService.allergiesOf(id);
    }
}
