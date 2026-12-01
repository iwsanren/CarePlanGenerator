package com.page24.backend.service;

import com.page24.backend.dto.CreateOrderRequest;
import com.page24.backend.dto.OrderResponse;
import com.page24.backend.entity.Order;
import com.page24.backend.exception.WarningException;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.repository.PatientRepository;
import com.page24.backend.repository.ProviderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * What an order does with the allergies entered on it: a new patient gets them; the record of an existing patient is
 * only filled when empty and the identity is confirmed; anything else stays on the order and is read with the record.
 */
@WithMockUser(username = "test-pharmacist", roles = "PHARMACIST")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderAllergyIntegrationTest {

    private static final LocalDate BIRTH_DATE = LocalDate.of(1970, 2, 3);
    private static final String MRN = "446688";

    @Autowired private OrderService orderService;
    @Autowired private CarePlanGenerationService generationService;
    @Autowired private OrderRepository orders;
    @Autowired private CarePlanRepository carePlans;
    @Autowired private PatientRepository patients;
    @Autowired private ProviderRepository providers;
    @Autowired private MockMvc mockMvc;

    @MockitoSpyBean private LocalLLM llm;
    @MockitoBean private QueueService queueService;
    @MockitoBean private DataInitializationService dataInitializationService;

    private int medication;

    @BeforeEach
    void cleanDatabase() {
        carePlans.deleteAll();
        orders.deleteAll();
        patients.deleteAll();
        providers.deleteAll();
    }

    @Test
    @DisplayName("a new patient gets the entered allergies; nothing is kept on the order")
    void newPatient() {
        OrderResponse response = order(r -> r.setPatientAllergies("Penicillin"));

        assertThat(record()).isEqualTo("Penicillin");
        assertThat(response.getReportedAllergies()).isNull();
        assertThat(response.getWarnings()).isNullOrEmpty();
    }

    @Test
    @DisplayName("empty record, name and date of birth confirmed: the record is filled and the response says so")
    void fillsAnEmptyRecord() {
        order(r -> { });

        OrderResponse response = order(r -> r.setPatientAllergies(" Penicillin "));

        assertThat(record()).isEqualTo("Penicillin");
        assertThat(response.getReportedAllergies()).isNull();
        assertThat(response.getWarnings()).singleElement()
                .satisfies(warning -> {
                    assertThat(warning.code()).isEqualTo("PATIENT_ALLERGY_SAVED");
                    assertThat(warning.actionRequired()).isFalse();
                });
        assertThat(saved(response).isConfirmedNotDuplicate()).isFalse();
    }

    @Test
    @DisplayName("empty record, no date of birth on the request: not written; confirm, then kept on the order")
    void doesNotFillWithoutADateOfBirth() {
        order(r -> { });
        Consumer<CreateOrderRequest> withoutDate = r -> {
            r.setPatientDateOfBirth(null);
            r.setPatientAllergies("Penicillin");
        };

        assertNeedsConfirmation(withoutDate, "PATIENT_ALLERGY_NOT_SAVED");
        assertThat(orders.count()).isEqualTo(1);

        OrderResponse response = order(withoutDate.andThen(r -> r.setConfirm(true)));

        assertThat(record()).isNull();
        assertThat(response.getReportedAllergies()).isEqualTo("Penicillin");
        // confirming an allergy warning says nothing about duplicates
        assertThat(saved(response).isConfirmedNotDuplicate()).isFalse();
    }

    @Test
    @DisplayName("empty record, patient without a date of birth: the identity is not confirmed")
    void doesNotFillARecordWithoutADateOfBirth() {
        order(r -> r.setPatientDateOfBirth(null));

        assertNeedsConfirmation(r -> r.setPatientAllergies("Penicillin"),
                "PATIENT_MRN_CONFLICT", "PATIENT_ALLERGY_NOT_SAVED");
    }

    @Test
    @DisplayName("empty record, another name under the same MRN: not written, and the duplicate flag is the MRN's")
    void doesNotFillForAnotherName() {
        order(r -> { });
        Consumer<CreateOrderRequest> otherName = r -> {
            r.setPatientFirstName("Somebody");
            r.setPatientAllergies("Penicillin");
        };
        assertNeedsConfirmation(otherName, "PATIENT_MRN_CONFLICT", "PATIENT_ALLERGY_NOT_SAVED");

        OrderResponse response = order(otherName.andThen(r -> r.setConfirm(true)));

        assertThat(record()).isNull();
        assertThat(response.getReportedAllergies()).isEqualTo("Penicillin");
        assertThat(saved(response).isConfirmedNotDuplicate()).isTrue();
    }

    @Test
    @DisplayName("the same entries, or nothing entered: nothing happens")
    void sameOrNothing() {
        order(r -> r.setPatientAllergies("Penicillin, Sulfa"));

        OrderResponse same = order(r -> r.setPatientAllergies("sulfa; PENICILLIN"));
        OrderResponse nothing = order(r -> r.setPatientAllergies("  "));

        assertThat(same.getWarnings()).isNullOrEmpty();
        assertThat(same.getReportedAllergies()).isNull();
        assertThat(nothing.getReportedAllergies()).isNull();
        assertThat(record()).isEqualTo("Penicillin, Sulfa");
    }

    @Test
    @DisplayName("a differing entry stays on its order and still reaches the prompt of a later order")
    void differingEntryIsNotLostForLaterOrders() {
        order(r -> r.setPatientAllergies("Sulfa"));
        Consumer<CreateOrderRequest> differs = r -> r.setPatientAllergies("Penicillin");
        assertNeedsConfirmation(differs, "PATIENT_ALLERGY_MISMATCH");

        OrderResponse reported = order(differs.andThen(r -> r.setConfirm(true)));
        OrderResponse later = order(r -> { });

        assertThat(record()).isEqualTo("Sulfa");
        assertThat(reported.getReportedAllergies()).isEqualTo("Penicillin");
        assertThat(later.getReportedAllergies()).isNull();
        assertThat(promptOf(later)).contains("Allergies: Sulfa; Penicillin\n");
    }

    @Test
    @DisplayName("\"none known\" kept on an order does not make a patient without a record \"none known\"")
    void noneKnownOnAnOrderEstablishesNothing() {
        order(r -> { });
        OrderResponse response = order(r -> {
            r.setPatientDateOfBirth(null);
            r.setPatientAllergies("No known allergies");
            r.setConfirm(true);
        });

        assertThat(response.getReportedAllergies()).isEqualTo("No known allergies");
        assertThat(promptOf(response)).contains("Allergies: Not documented\n");
    }

    @Test
    @DisplayName("neither the confirmation response nor the log repeats the allergies")
    @ExtendWith(OutputCaptureExtension.class)
    void saysNothingAboutTheAllergies(CapturedOutput output) throws Exception {
        order(r -> r.setPatientAllergies("Zqrecorded"));
        CreateOrderRequest differs = request(r -> r.setPatientAllergies("Zqentered"));

        String body = postOrder(differs);

        assertThat(body).contains("PATIENT_ALLERGY_MISMATCH", "Review these warnings before continuing")
                .doesNotContain("Zqrecorded", "Zqentered");

        differs.setConfirm(true);
        // the created order does return what was kept on it; its warnings do not repeat anything
        assertThat(postOrder(differs)).contains("\"reportedAllergies\":\"Zqentered\"")
                .doesNotContain("Zqrecorded");
        assertThat(output.getAll()).doesNotContain("Zqrecorded", "Zqentered");
    }

    // ----- helpers -----

    /** An order for the same patient; each one has its own medication, so it is no duplicate order. */
    private CreateOrderRequest request(Consumer<CreateOrderRequest> change) {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setPatientFirstName("Ada");
        request.setPatientLastName("Example");
        request.setPatientMrn(MRN);
        request.setPatientDateOfBirth(BIRTH_DATE);
        request.setProviderName("Dr Allergy");
        request.setProviderNpi("1112223334");
        request.setMedicationName("Medication " + ++medication);
        request.setPrimaryDiagnosis("G70.00");
        change.accept(request);
        return request;
    }

    private OrderResponse order(Consumer<CreateOrderRequest> change) {
        return orderService.createOrder(request(change));
    }

    private String postOrder(CreateOrderRequest request) throws Exception {
        return mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonMapper.builder().build().writeValueAsString(request)))
                .andReturn().getResponse().getContentAsString();
    }

    private void assertNeedsConfirmation(Consumer<CreateOrderRequest> change, String... codes) {
        WarningException thrown = catchThrowableOfType(WarningException.class, () -> order(change));
        assertThat(thrown).isNotNull();
        assertThat(thrown.getDetail().toString()).contains(codes);
    }

    private String record() {
        return patients.findByMrn(MRN).orElseThrow().getAllergies();
    }

    private Order saved(OrderResponse response) {
        return orders.findById(response.getId()).orElseThrow();
    }

    /** The prompt the redis path sends to the LLM for this order. */
    private String promptOf(OrderResponse response) {
        generationService.generateWithRetry(carePlans.findByOrderId(response.getId()).orElseThrow().getId());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llm).generateCarePlan(prompt.capture());
        return prompt.getValue();
    }
}
