package com.page24.backend.controller;

import com.page24.backend.dto.ApproveVersionRequest;
import com.page24.backend.dto.CarePlanVersionResponse;
import com.page24.backend.dto.CarePlanVersionSummaryResponse;
import com.page24.backend.dto.ReturnVersionRequest;
import com.page24.backend.dto.ReviewResponse;
import com.page24.backend.service.CarePlanReviewService;
import com.page24.backend.service.CarePlanVersionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The version history of an order's care plan: reading it, and approving or returning a version. */
@RestController
@RequestMapping("/api/v1/orders/{id}/careplan/versions")
@RequiredArgsConstructor
@Tag(name = "Orders", description = "Create orders and manage their care plans")
public class CarePlanVersionController {

    private final CarePlanVersionService versionService;
    private final CarePlanReviewService reviewService;

    @Operation(summary = "List the versions of a care plan",
            description = "One entry for every successful generation and upload, newest first, without content. "
                    + "Each entry has the status of the rule checks and the latest decision on that version.")
    @GetMapping
    public List<CarePlanVersionSummaryResponse> listVersions(@PathVariable Long id) {
        return versionService.listVersions(id);
    }

    @Operation(summary = "Get one version of a care plan",
            description = "Returns the content of that version, the result of its rule checks and the latest decision "
                    + "on it. 404 if the care plan has no such version.")
    @GetMapping("/{versionNo}")
    public CarePlanVersionResponse getVersion(@PathVariable Long id, @PathVariable int versionNo) {
        return versionService.getVersion(id, versionNo);
    }

    @Operation(summary = "Approve a version of a care plan",
            description = "Pharmacists only. Only the current version (the latest one, while the care plan is "
                    + "COMPLETED) that nobody decided on yet; otherwise 409. The optional body says whether the "
                    + "reviewer saw the check results; it is recorded, and never makes the approval fail.")
    @PostMapping("/{versionNo}/approve")
    public ReviewResponse approve(@PathVariable Long id, @PathVariable int versionNo,
                                  @RequestBody(required = false) ApproveVersionRequest request) {
        boolean acknowledged = request != null && Boolean.TRUE.equals(request.checksAcknowledged());
        return reviewService.approve(id, versionNo, acknowledged);
    }

    @Operation(summary = "Return a version of a care plan with a reason",
            description = "Pharmacists only. The current version, approved or not yet decided on; a returned version "
                    + "stays returned and the way on is a new version. The reason is required (at most 1000 "
                    + "characters), can contain patient data, and is not written to the audit log or the "
                    + "application log.")
    @PostMapping("/{versionNo}/return")
    public ReviewResponse returnVersion(@PathVariable Long id, @PathVariable int versionNo,
                                        @RequestBody ReturnVersionRequest request) {
        return reviewService.returnVersion(id, versionNo, request.reason());
    }
}
