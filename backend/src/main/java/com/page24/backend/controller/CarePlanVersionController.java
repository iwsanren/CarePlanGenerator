package com.page24.backend.controller;

import com.page24.backend.dto.CarePlanVersionResponse;
import com.page24.backend.dto.CarePlanVersionSummaryResponse;
import com.page24.backend.service.CarePlanVersionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The version history of an order's care plan, read only. */
@RestController
@RequestMapping("/api/v1/orders/{id}/careplan/versions")
@RequiredArgsConstructor
@Tag(name = "Orders", description = "Create orders and manage their care plans")
public class CarePlanVersionController {

    private final CarePlanVersionService versionService;

    @Operation(summary = "List the versions of a care plan",
            description = "One entry for every successful generation and upload, newest first, without content.")
    @GetMapping
    public List<CarePlanVersionSummaryResponse> listVersions(@PathVariable Long id) {
        return versionService.listVersions(id);
    }

    @Operation(summary = "Get one version of a care plan",
            description = "Returns the content of that version. 404 if the care plan has no such version.")
    @GetMapping("/{versionNo}")
    public CarePlanVersionResponse getVersion(@PathVariable Long id, @PathVariable int versionNo) {
        return versionService.getVersion(id, versionNo);
    }
}
