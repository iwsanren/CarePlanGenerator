package com.page24.backend.controller;

import com.page24.backend.batch.OrderImportService;
import com.page24.backend.dto.OrderImportAccepted;
import com.page24.backend.dto.OrderImportResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/order-imports")
@Profile("!lambda")
@RequiredArgsConstructor
@Tag(name = "Order imports", description = "Bulk order creation from a CSV file (pharmacist only)")
public class OrderImportController {

    private final OrderImportService orderImportService;

    @Operation(summary = "Upload a CSV file of orders",
            description = "Hospital D columns with a header row, optionally an allergies column. "
                    + "The rows are processed in the background. A row that would need confirmation is not created.")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<OrderImportAccepted> upload(@RequestPart("file") MultipartFile file) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(orderImportService.submit(file));
    }

    @Operation(summary = "State of an import and the result of each row")
    @GetMapping("/{id}")
    public OrderImportResponse get(@PathVariable Long id) {
        return orderImportService.get(id);
    }

    @Operation(summary = "Run an import again that did not complete",
            description = "Rows that already have a result are not processed again.")
    @PostMapping("/{id}/restart")
    public ResponseEntity<OrderImportAccepted> restart(@PathVariable Long id) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(orderImportService.restart(id));
    }
}
