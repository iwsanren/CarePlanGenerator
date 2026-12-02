package com.page24.backend.controller;

import com.page24.backend.entity.AuditEvent;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.Order;
import com.page24.backend.entity.Patient;
import com.page24.backend.entity.Provider;
import com.page24.backend.repository.AuditEventRepository;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.CarePlanVersionRepository;
import com.page24.backend.repository.CarePlanVersionReviewRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.repository.PatientRepository;
import com.page24.backend.repository.ProviderRepository;
import com.page24.backend.service.DataInitializationService;
import com.page24.backend.service.QueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Approving and returning versions through the real services and an in-memory database: the rules of which decision is
 * possible, who may decide, what is audited, and that the reason of a return stays out of the audit log, the
 * application log and every response except the detail of the version.
 */
@ExtendWith(OutputCaptureExtension.class)
@WithMockUser(username = "test-pharmacist", roles = "PHARMACIST")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CarePlanReviewIntegrationTest {

    private static final String VERSIONS = "/api/v1/orders/{id}/careplan/versions";
    private static final String ONE_VERSION = VERSIONS + "/{versionNo}";
    private static final String APPROVE = ONE_VERSION + "/approve";
    private static final String RETURN = ONE_VERSION + "/return";
    private static final String UPLOAD = "/api/v1/orders/{id}/careplan/upload";
    private static final String ALLERGIES = "/api/v1/orders/{id}/careplan/allergies";
    private static final String NOT_CURRENT = "CAREPLAN_VERSION_NOT_CURRENT";
    private static final String STATE_INVALID = "CAREPLAN_VERSION_STATE_INVALID";

    @Autowired private MockMvc mockMvc;
    @Autowired private CarePlanRepository carePlanRepository;
    @Autowired private CarePlanVersionRepository versionRepository;
    @Autowired private CarePlanVersionReviewRepository reviewRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private ProviderRepository providerRepository;
    @Autowired private AuditEventRepository auditEventRepository;

    @MockitoBean private QueueService queueService;
    @MockitoBean private DataInitializationService dataInitializationService;

    private Provider provider;

    @BeforeEach
    void cleanDatabaseAndCreateProvider() {
        auditEventRepository.deleteAll();
        carePlanRepository.deleteAll();
        orderRepository.deleteAll();
        patientRepository.deleteAll();
        providerRepository.deleteAll();

        Provider newProvider = new Provider();
        newProvider.setName("Dr. Green");
        newProvider.setNpi("1111111111");
        provider = providerRepository.save(newProvider);
    }

    // ----- approving -----

    @Test
    @DisplayName("The current version is approved: who, when, and whether the checks were acknowledged are kept")
    void approvesTheCurrentVersion() throws Exception {
        Order order = orderWithUpload("100001", "first text");

        approve(order, 1, "{\"checksAcknowledged\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("APPROVED"))
                .andExpect(jsonPath("$.reviewedBy").value("test-pharmacist"))
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty())
                .andExpect(jsonPath("$.returnReason").doesNotExist());

        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.review.state").value("APPROVED"))
                .andExpect(jsonPath("$.review.reviewedBy").value("test-pharmacist"))
                .andExpect(jsonPath("$.review.checksAcknowledged").value(true))
                .andExpect(jsonPath("$.canApprove").value(false))
                .andExpect(jsonPath("$.canReturn").value(true));
        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(jsonPath("$[0].review.state").value("APPROVED"))
                .andExpect(jsonPath("$[0].review.checksAcknowledged").doesNotExist());
    }

    @Test
    @DisplayName("Without a body, or with the box not ticked, the acknowledgement is recorded as false")
    void theAcknowledgementIsOnlyRecorded() throws Exception {
        Order first = orderWithUpload("100001", "text");
        Order second = orderWithUpload("100002", "text");

        mockMvc.perform(post(APPROVE, first.getId(), 1)).andExpect(status().isOk());
        approve(second, 1, "{\"checksAcknowledged\":false}").andExpect(status().isOk());

        mockMvc.perform(get(ONE_VERSION, first.getId(), 1)).andExpect(jsonPath("$.review.checksAcknowledged")
                .value(false));
        mockMvc.perform(get(ONE_VERSION, second.getId(), 1)).andExpect(jsonPath("$.review.checksAcknowledged")
                .value(false));
    }

    @Test
    @DisplayName("A version nobody decided on yet says so, and offers both decisions when it is the current one")
    void anUndecidedVersionOffersBoth() throws Exception {
        Order order = orderWithUpload("100001", "text");

        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.review.state").value("UNREVIEWED"))
                .andExpect(jsonPath("$.review.reviewedBy").doesNotExist())
                .andExpect(jsonPath("$.canApprove").value(true))
                .andExpect(jsonPath("$.canReturn").value(true));
    }

    @Test
    @DisplayName("The person who uploaded a version may approve it")
    void selfApprovalIsAllowed() throws Exception {
        Order order = orderWithUpload("100001", "my own upload");

        approve(order, 1, null).andExpect(status().isOk());

        assertThat(versionRepository.findAll()).singleElement()
                .satisfies(version -> assertThat(version.getCreatedBySubject()).isEqualTo("test-pharmacist"));
        assertThat(reviewRepository.findAll()).singleElement()
                .satisfies(review -> assertThat(review.getReviewerSubject()).isEqualTo("test-pharmacist"));
    }

    // ----- which decisions are possible -----

    @Test
    @DisplayName("An older version cannot be decided on; its own decision stays what it was")
    void anOlderVersionCannotBeDecidedOn() throws Exception {
        Order order = orderWithUpload("100001", "first text");
        approve(order, 1, null).andExpect(status().isOk());
        upload(order, "second text");

        approve(order, 1, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(NOT_CURRENT));
        returnIt(order, 1, "a reason").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(NOT_CURRENT));

        // the new version starts undecided, the approval stays with the old one and is no longer offered again
        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(jsonPath("$[0].versionNo").value(2))
                .andExpect(jsonPath("$[0].review.state").value("UNREVIEWED"))
                .andExpect(jsonPath("$[1].review.state").value("APPROVED"));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.canApprove").value(false))
                .andExpect(jsonPath("$.canReturn").value(false));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 2))
                .andExpect(jsonPath("$.canApprove").value(true));
    }

    @Test
    @DisplayName("While the care plan is regenerated there is nothing to decide on: 409, and nothing is offered")
    void nothingToDecideOnWhileRegenerating() throws Exception {
        Order order = orderWithUpload("100001", "text");
        mockMvc.perform(post("/api/v1/orders/{id}/regenerate", order.getId())).andExpect(status().isOk());

        approve(order, 1, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(NOT_CURRENT));
        returnIt(order, 1, "a reason").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(NOT_CURRENT));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.canApprove").value(false))
                .andExpect(jsonPath("$.canReturn").value(false));
        assertThat(reviewRepository.count()).isZero();
    }

    @Test
    @DisplayName("Approving twice: the second answer is 409 and nothing is written")
    void approvingTwiceIsRefused() throws Exception {
        Order order = orderWithUpload("100001", "text");
        approve(order, 1, null).andExpect(status().isOk());

        approve(order, 1, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(STATE_INVALID))
                .andExpect(jsonPath("$.message").value("This version cannot be decided on in its current state"));

        assertThat(reviewRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("An approved version can be returned, the way back; then it is final")
    void anApprovedVersionCanBeReturnedOnce() throws Exception {
        Order order = orderWithUpload("100001", "text");
        approve(order, 1, null).andExpect(status().isOk());

        returnIt(order, 1, "Dose is wrong").andExpect(status().isOk()).andExpect(jsonPath("$.state").value("RETURNED"));

        returnIt(order, 1, "again").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(STATE_INVALID));
        approve(order, 1, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(STATE_INVALID));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.review.state").value("RETURNED"))
                .andExpect(jsonPath("$.canApprove").value(false))
                .andExpect(jsonPath("$.canReturn").value(false));
        assertThat(reviewRepository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("A version that was never decided on can be returned directly")
    void anUndecidedVersionCanBeReturned() throws Exception {
        Order order = orderWithUpload("100001", "text");

        returnIt(order, 1, "Not for this patient").andExpect(status().isOk());

        mockMvc.perform(get(ONE_VERSION, order.getId(), 1)).andExpect(jsonPath("$.review.state").value("RETURNED"));
    }

    @Test
    @DisplayName("Unknown order, version without a number match and order without a care plan: fixed errors")
    void rejectsWhatDoesNotExist() throws Exception {
        Order order = orderWithUpload("100001", "text");
        Order withoutPlan = order("100002");

        approve(order, 9, null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CAREPLAN_VERSION_NOT_FOUND"));
        returnIt(order, 9, "reason").andExpect(status().isNotFound());
        mockMvc.perform(post(APPROVE, 987654, 1)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        mockMvc.perform(post(APPROVE, withoutPlan.getId(), 1)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CAREPLAN_NOT_FOUND"));
        mockMvc.perform(post(APPROVE, order.getId(), "latest")).andExpect(status().isBadRequest());
    }

    // ----- the reason of a return -----

    @Test
    @DisplayName("The reason is kept with the decision, and only the detail of the version returns it")
    void theReasonIsOnlyInTheDetail() throws Exception {
        Order order = orderWithUpload("100001", "text");

        String answer = returnIt(order, 1, "  Patient Zqreason has a new allergy  ")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(answer).doesNotContain("Zqreason");
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.review.returnReason").value("Patient Zqreason has a new allergy"));
        assertThat(mockMvc.perform(get(VERSIONS, order.getId())).andReturn().getResponse().getContentAsString())
                .doesNotContain("Zqreason");
    }

    @Test
    @DisplayName("A reason is required, at most 1000 characters; the answer never repeats it")
    void theReasonIsChecked() throws Exception {
        Order order = orderWithUpload("100001", "text");

        for (String body : new String[] {"{}", "{\"reason\":null}", "{\"reason\":\"\"}", "{\"reason\":\"   \"}"}) {
            mockMvc.perform(post(RETURN, order.getId(), 1).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("RETURN_REASON_REQUIRED"));
        }
        String tooLong = "Zqlong" + "x".repeat(995);
        String answer = returnIt(order, 1, tooLong).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("RETURN_REASON_TOO_LONG"))
                .andReturn().getResponse().getContentAsString();
        assertThat(answer).doesNotContain("Zqlong");
        mockMvc.perform(post(RETURN, order.getId(), 1)).andExpect(status().isBadRequest());
        assertThat(reviewRepository.count()).isZero();

        returnIt(order, 1, "x".repeat(1000)).andExpect(status().isOk());
    }

    // ----- audit and log -----

    @Test
    @DisplayName("Each decision writes one audit event: who, which order, when; a refused one writes none")
    void decisionsAreAudited() throws Exception {
        Order order = orderWithUpload("100001", "text");
        long before = auditEventRepository.count();

        approve(order, 1, null).andExpect(status().isOk());
        approve(order, 1, null).andExpect(status().isConflict());
        returnIt(order, 1, "Zqreason").andExpect(status().isOk());
        returnIt(order, 1, "").andExpect(status().isBadRequest());

        List<AuditEvent> events = auditEventRepository.findAll().stream().skip(before).toList();
        assertThat(events).extracting(AuditEvent::getAction)
                .containsExactly("CAREPLAN_VERSION_APPROVED", "CAREPLAN_VERSION_RETURNED");
        assertThat(events).allSatisfy(event -> {
            assertThat(event.getActorSubject()).isEqualTo("test-pharmacist");
            assertThat(event.getTargetId()).isEqualTo(order.getId());
            assertThat(event.getOccurredAt()).isNotNull();
        });
        assertThat(auditEventRepository.findAll().toString()).doesNotContain("Zqreason");
    }

    @Test
    @DisplayName("The reason is in no log line: not when it works, not when it is refused")
    void theReasonIsNotLogged(CapturedOutput output) throws Exception {
        Order order = orderWithUpload("100001", "text");

        returnIt(order, 1, "Zqreasonone").andExpect(status().isOk());
        returnIt(order, 1, "Zqreasontwo").andExpect(status().isConflict());
        returnIt(order, 9, "Zqreasonthree").andExpect(status().isNotFound());
        returnIt(order, 1, "Zqreasonfour" + "x".repeat(1000)).andExpect(status().isBadRequest());
        mockMvc.perform(post(RETURN, order.getId(), 1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\": Zqreasonfive")).andExpect(status().isBadRequest());

        assertThat(output.getAll()).doesNotContain("Zqreason");
    }

    // ----- who may decide -----

    @Test
    @WithMockUser(roles = "ASSISTANT")
    @DisplayName("An assistant may read versions and their decisions, but not decide")
    void assistantsCannotDecide() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.COMPLETED, "text");
        versionRepository.save(new com.page24.backend.entity.CarePlanVersion(
                carePlanRepository.findByOrderId(order.getId()).orElseThrow(),
                1, com.page24.backend.entity.CarePlanVersion.Source.GENERATED, "text", "system", null, null, null));

        approve(order, 1, null).andExpect(status().isForbidden());
        returnIt(order, 1, "reason").andExpect(status().isForbidden());

        mockMvc.perform(get(VERSIONS, order.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].review.state").value("UNREVIEWED"));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1)).andExpect(status().isOk());
        assertThat(reviewRepository.count()).isZero();
    }

    @Test
    @WithAnonymousUser
    @DisplayName("Without a token both decisions return 401")
    void anonymousCallersAreRefused() throws Exception {
        mockMvc.perform(post(APPROVE, 1, 1)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(RETURN, 1, 1).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "VISITOR")
    @DisplayName("A signed-in account without an application role gets 403")
    void otherRolesAreRefused() throws Exception {
        mockMvc.perform(post(APPROVE, 1, 1)).andExpect(status().isForbidden());
        mockMvc.perform(post(RETURN, 1, 1).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    // ----- decisions go with their patient -----

    @Test
    @DisplayName("Deleting a patient deletes the decisions on the versions of their care plans")
    void deletingAPatientDeletesTheDecisions() throws Exception {
        Order order = orderWithUpload("100001", "text");
        approve(order, 1, null).andExpect(status().isOk());
        returnIt(order, 1, "reason").andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/patients/{id}", order.getPatient().getId()))
                .andExpect(status().is2xxSuccessful());

        assertThat(reviewRepository.count()).isZero();
        assertThat(versionRepository.count()).isZero();
    }

    // ----- the allergies of the patient -----

    @Test
    @DisplayName("The allergy endpoint returns the record, what orders reported, and the two together")
    void returnsTheAllergies() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.PENDING, null);
        Patient patient = order.getPatient();
        patient.setAllergies("Sulfa");
        patientRepository.save(patient);
        order.setReportedAllergies("Penicillin; sulfa");
        orderRepository.save(order);

        mockMvc.perform(get(ALLERGIES, order.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.patientRecord").value("Sulfa"))
                .andExpect(jsonPath("$.reportedByOrders.length()").value(1))
                .andExpect(jsonPath("$.reportedByOrders[0]").value("Penicillin; sulfa"))
                .andExpect(jsonPath("$.combined").value("Sulfa; Penicillin"));
    }

    @Test
    @DisplayName("Nothing recorded: null and an empty list, not blank text")
    void returnsNoAllergies() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.PENDING, null);
        Patient patient = order.getPatient();
        patient.setAllergies("   ");
        patientRepository.save(patient);

        mockMvc.perform(get(ALLERGIES, order.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.patientRecord").doesNotExist())
                .andExpect(jsonPath("$.reportedByOrders.length()").value(0))
                .andExpect(jsonPath("$.combined").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "ASSISTANT")
    @DisplayName("An assistant may read the allergies; unknown orders and orders without a care plan are fixed errors")
    void allergiesAccessAndErrors() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.PENDING, null);
        Order withoutPlan = order("100002");

        mockMvc.perform(get(ALLERGIES, order.getId())).andExpect(status().isOk());
        mockMvc.perform(get(ALLERGIES, 987654)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        mockMvc.perform(get(ALLERGIES, withoutPlan.getId())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CAREPLAN_NOT_FOUND"));
    }

    @Test
    @WithAnonymousUser
    @DisplayName("Without a token the allergy endpoint returns 401")
    void allergiesNeedAToken() throws Exception {
        mockMvc.perform(get(ALLERGIES, 1)).andExpect(status().isUnauthorized());
    }

    // ----- helpers -----

    private ResultActions approve(Order order, int versionNo, String body) throws Exception {
        if (body == null) {
            return mockMvc.perform(post(APPROVE, order.getId(), versionNo));
        }
        return mockMvc.perform(post(APPROVE, order.getId(), versionNo)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions returnIt(Order order, int versionNo, String reason) throws Exception {
        String json = "{\"reason\":\"" + reason.replace("\"", "\\\"") + "\"}";
        return mockMvc.perform(post(RETURN, order.getId(), versionNo)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private void upload(Order order, String content) throws Exception {
        mockMvc.perform(multipart(UPLOAD, order.getId()).param("content", content)).andExpect(status().isOk());
    }

    private Order orderWithUpload(String mrn, String content) throws Exception {
        Order order = orderWithCarePlan(mrn, CarePlan.Status.FAILED, null);
        upload(order, content);
        return order;
    }

    private Order order(String mrn) {
        Patient patient = new Patient();
        patient.setFirstName("Alice");
        patient.setLastName("Wong");
        patient.setMrn(mrn);
        patient.setDateOfBirth(LocalDate.of(1990, 1, 1));
        Order order = new Order();
        order.setPatient(patientRepository.save(patient));
        order.setProvider(provider);
        order.setMedicationName("IVIG");
        order.setPrimaryDiagnosis("G70.00");
        return orderRepository.save(order);
    }

    private Order orderWithCarePlan(String mrn, CarePlan.Status status, String content) {
        Order order = order(mrn);
        CarePlan carePlan = new CarePlan();
        carePlan.setOrder(order);
        carePlan.setStatus(status);
        carePlan.setContent(content);
        carePlanRepository.save(carePlan);
        return order;
    }
}
