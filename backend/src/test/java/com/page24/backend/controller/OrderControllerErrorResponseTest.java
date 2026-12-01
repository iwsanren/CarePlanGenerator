package com.page24.backend.controller;

import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.repository.PatientRepository;
import com.page24.backend.repository.ProviderRepository;
import com.page24.backend.service.DataInitializationService;
import com.page24.backend.service.OrderService;
import com.page24.backend.service.QueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@org.springframework.security.test.context.support.WithMockUser(username = "test-pharmacist", roles = "PHARMACIST")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderControllerErrorResponseTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CarePlanRepository carePlanRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PatientRepository patientRepository;

    @Autowired
    private ProviderRepository providerRepository;

    @MockitoBean
    private QueueService queueService;

    @MockitoBean
    private DataInitializationService dataInitializationService;

    @MockitoBean
    private OrderService orderService;

    @BeforeEach
    void cleanDatabase() {
        carePlanRepository.deleteAll();
        orderRepository.deleteAll();
        patientRepository.deleteAll();
        providerRepository.deleteAll();
    }

    @Test
    @DisplayName("Error test: NPI 不是10位 -> 400 validation + 统一错误字段")
    void shouldReturnValidationErrorWhenNpiInvalid() throws Exception {
        String body = """
                {
                  "patientFirstName": "Alice",
                  "patientLastName": "Wong",
                  "patientMrn": "123456",
                  "patientDateOfBirth": "1990-05-10",
                  "providerName": "Dr. Green",
                  "providerNpi": "12345",
                  "medicationName": "IVIG",
                  "primaryDiagnosis": "G70.00",
                  "confirm": false
                }
                """;

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("validation"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.detail.providerNpi").exists())
                .andExpect(jsonPath("$.httpStatus").value(400));
    }

    @Test
    @DisplayName("Error test: MRN 不是6位 -> 400 validation + 统一错误字段")
    void shouldReturnValidationErrorWhenMrnInvalid() throws Exception {
        String body = """
                {
                  "patientFirstName": "Alice",
                  "patientLastName": "Wong",
                  "patientMrn": "1234",
                  "patientDateOfBirth": "1990-05-10",
                  "providerName": "Dr. Green",
                  "providerNpi": "1111111111",
                  "medicationName": "IVIG",
                  "primaryDiagnosis": "G70.00",
                  "confirm": false
                }
                """;

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("validation"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_BODY"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.detail.patientMrn").exists())
                .andExpect(jsonPath("$.httpStatus").value(400));
    }

    @Test
    @DisplayName("Error test: malformed JSON -> 400 validation + 统一错误字段")
    void shouldReturnValidationErrorWhenJsonMalformed() throws Exception {
        String malformedBody = """
                {
                  "patientFirstName": "Alice",
                  "patientLastName": "Wong",
                """;

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(malformedBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("validation"))
                .andExpect(jsonPath("$.code").value("MALFORMED_JSON"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.detail").exists())
                .andExpect(jsonPath("$.httpStatus").value(400));
    }

    /**
     * The parser's own messages quote what was sent ("Text '...' could not be parsed", "Unrecognized token '...'")
     * and name internal classes. Neither may reach the caller or the log: the value can be patient data.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"patientDateOfBirth\": \"Zqvalue\"}",
            "{\"patientWeightKg\": \"Zqvalue\"}",
            "{\"confirm\": \"Zqvalue\"}",
            "{\"additionalDiagnoses\": \"Zqvalue\"}",
            "{\"patientFirstName\": Zqvalue}",
            "{\"patientFirstName\": \"Zqvalue\","
    })
    @DisplayName("Error test: unreadable body -> fixed detail, nothing of the request in the response or the log")
    @ExtendWith(OutputCaptureExtension.class)
    void unreadableBodyIsNotRepeated(String body, CapturedOutput output) throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("validation"))
                .andExpect(jsonPath("$.code").value("MALFORMED_JSON"))
                .andExpect(jsonPath("$.message").value("Malformed or unreadable JSON request body"))
                .andExpect(jsonPath("$.detail").value(
                        "The request body could not be read: check the JSON syntax and the value of each field"))
                .andExpect(content().string(not(containsString("Zqvalue"))))
                .andExpect(content().string(not(containsString("com.page24"))))
                .andExpect(content().string(not(containsString("java."))));

        // The first line shows that the log was captured at all, so the second one means something.
        assertThat(output.getAll()).contains("Rejected request: unreadable body");
        assertThat(output.getAll()).doesNotContain("Zqvalue");
    }

    @Test
    @DisplayName("Error test: 未预期异常 -> 500 + 响应体不暴露异常类名")
    void shouldNotExposeExceptionClassNameOnUnexpectedError() throws Exception {
        when(orderService.getOrderById(anyLong())).thenThrow(new RuntimeException("boom"));

        mockMvc.perform(get("/api/v1/orders/{id}", 999L))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.type").value("error"))
                .andExpect(jsonPath("$.code").value("INTERNAL_SERVER_ERROR"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.detail.exception").doesNotExist())
                .andExpect(content().string(not(containsString("RuntimeException"))))
                .andExpect(content().string(not(containsString("boom"))));
    }
}


