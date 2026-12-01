package com.page24.backend.aws.lambda;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.page24.backend.dto.CreateOrderRequest;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.exception.ApiErrorResponse;
import com.page24.backend.exception.BaseAppException;
import com.page24.backend.service.OrderService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * API Gateway Lambda handler for:
 *   POST /orders
 *
 * Handler setting in AWS Lambda:
 *   com.page24.backend.aws.lambda.CreateOrderHandler::handleRequest
 */
@Slf4j
public class CreateOrderHandler {

    private final ObjectMapper objectMapper;
    private final OrderService orderService;
    private final Validator validator;

    public CreateOrderHandler() {
        this(LambdaSpringContext.getContext());
    }

    private CreateOrderHandler(ConfigurableApplicationContext context) {
        this(context.getBean(ObjectMapper.class),
                context.getBean(OrderService.class),
                context.getBean(Validator.class));
    }

    CreateOrderHandler(ObjectMapper objectMapper, OrderService orderService, Validator validator) {
        this.objectMapper = objectMapper;
        this.orderService = orderService;
        this.validator = validator;
    }

    public Map<String, Object> handleRequest(Map<String, Object> event) {
        try {
            CreateOrderRequest request = readRequest(event);
            validate(request);
            OrderResponse response = orderService.createOrder(request);
            return jsonResponse(HttpStatus.CREATED.value(), response);
        } catch (BaseAppException ex) {
            ApiErrorResponse body = new ApiErrorResponse(
                    ex.getType(),
                    ex.getCode(),
                    ex.getMessage(),
                    ex.getDetail(),
                    ex.getHttpStatus().value()
            );
            return jsonResponse(ex.getHttpStatus().value(), body);
        } catch (Exception ex) {
            log.error("Unexpected error while creating order in Lambda", ex);
            ApiErrorResponse body = new ApiErrorResponse(
                    "error",
                    "INTERNAL_SERVER_ERROR",
                    "Unexpected server error",
                    Map.of("exception", ex.getClass().getSimpleName()),
                    HttpStatus.INTERNAL_SERVER_ERROR.value()
            );
            return jsonResponse(HttpStatus.INTERNAL_SERVER_ERROR.value(), body);
        }
    }

    // Only reading the body is guarded: the IllegalArgumentExceptions raised here are this handler's own messages about
    // the request, so they are the caller's mistake (400). One thrown later, inside the order service, is a server-side
    // failure; it must not be shown to the caller as a bad request with the exception's text as the message.
    private CreateOrderRequest readRequest(Map<String, Object> event) {
        try {
            return parseBody(event);
        } catch (IllegalArgumentException ex) {
            throw new com.page24.backend.exception.ValidationError("INVALID_REQUEST_BODY", ex.getMessage());
        }
    }

    private CreateOrderRequest parseBody(Map<String, Object> event) {
        Object bodyObject = event.get("body");
        if (bodyObject == null || bodyObject.toString().isBlank()) {
            throw new IllegalArgumentException("Request body is required");
        }

        String body = bodyObject.toString();
        if (Boolean.TRUE.equals(event.get("isBase64Encoded"))) {
            body = new String(Base64.getDecoder().decode(body), StandardCharsets.UTF_8);
        }

        try {
            JsonNode root = objectMapper.readTree(body);
            return toCreateOrderRequest(root);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Malformed or unreadable JSON request body");
        }
    }

    private CreateOrderRequest toCreateOrderRequest(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Request body must be a JSON object");
        }

        CreateOrderRequest request = new CreateOrderRequest();
        request.setPatientFirstName(text(root, "patientFirstName"));
        request.setPatientLastName(text(root, "patientLastName"));
        request.setPatientMrn(text(root, "patientMrn"));
        request.setPatientDateOfBirth(localDate(root, "patientDateOfBirth"));
        request.setPatientAllergies(text(root, "patientAllergies"));
        request.setProviderName(text(root, "providerName"));
        request.setProviderNpi(text(root, "providerNpi"));
        request.setMedicationName(text(root, "medicationName"));
        request.setPrimaryDiagnosis(text(root, "primaryDiagnosis"));
        request.setAdditionalDiagnoses(stringList(root, "additionalDiagnoses"));
        request.setMedicationHistory(stringList(root, "medicationHistory"));
        request.setPatientRecords(text(root, "patientRecords"));
        request.setConfirm(booleanValue(root, "confirm"));
        return request;
    }

    private List<String> stringList(JsonNode root, String fieldName) {
        JsonNode value = root.get(fieldName);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isArray()) {
            throw new IllegalArgumentException(fieldName + " must be an array of strings");
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isTextual()) {
                throw new IllegalArgumentException(fieldName + " must contain only strings");
            }
            result.add(item.asText());
        }
        return result;
    }

    private String text(JsonNode root, String fieldName) {
        JsonNode value = root.get(fieldName);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException(fieldName + " must be a string");
        }
        return value.asText();
    }

    private LocalDate localDate(JsonNode root, String fieldName) {
        String value = text(root, fieldName);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(fieldName + " must use yyyy-MM-dd format");
        }
    }

    private Boolean booleanValue(JsonNode root, String fieldName) {
        JsonNode value = root.get(fieldName);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(fieldName + " must be a boolean");
        }
        return value.asBoolean();
    }

    private void validate(CreateOrderRequest request) {
        Set<ConstraintViolation<CreateOrderRequest>> violations = validator.validate(request);
        if (violations.isEmpty()) {
            return;
        }

        Map<String, String> detail = new LinkedHashMap<>();
        for (ConstraintViolation<CreateOrderRequest> violation : violations) {
            detail.put(violation.getPropertyPath().toString(), violation.getMessage());
        }

        throw new com.page24.backend.exception.ValidationError(
                "INVALID_REQUEST_BODY",
                "Request body validation failed",
                detail
        );
    }

    private Map<String, Object> jsonResponse(int statusCode, Object body) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Access-Control-Allow-Origin", "*");

        Map<String, Object> response = new LinkedHashMap<>();
        // The body is written first: if it cannot be, the response is a 500 in its status code as well as in its body,
        // not a 201 whose body says 500.
        String json;
        int status = statusCode;
        try {
            json = objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            status = 500;
            json = "{\"type\":\"error\",\"code\":\"JSON_SERIALIZATION_FAILED\","
                    + "\"message\":\"Failed to serialize response\",\"httpStatus\":500}";
        }

        response.put("statusCode", status);
        response.put("headers", headers);
        response.put("body", json);
        return response;
    }
}
