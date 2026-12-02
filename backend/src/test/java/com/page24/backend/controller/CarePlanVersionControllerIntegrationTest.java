package com.page24.backend.controller;

import com.page24.backend.dto.CarePlanVersionResponse;
import com.page24.backend.dto.PatientAllergiesResponse;
import com.page24.backend.dto.ReturnVersionRequest;
import com.page24.backend.dto.ReviewResponse;
import com.page24.backend.dto.ReviewState;
import com.page24.backend.entity.CarePlan;
import com.page24.backend.entity.CarePlanVersion;
import com.page24.backend.entity.Order;
import com.page24.backend.entity.Patient;
import com.page24.backend.entity.Provider;
import com.page24.backend.repository.AuditEventRepository;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.CarePlanVersionRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.repository.PatientRepository;
import com.page24.backend.repository.ProviderRepository;
import com.page24.backend.rules.CarePlanRuleChecker;
import com.page24.backend.rules.RuleCheckJson;
import com.page24.backend.rules.RuleCheckResult;
import com.page24.backend.rules.RuleStatus;
import com.page24.backend.service.CarePlanVersionRecorder;
import com.page24.backend.service.DataInitializationService;
import com.page24.backend.service.QueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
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
 * The version endpoints and which requests create a version, through the real services and an in-memory database.
 */
@WithMockUser(username = "test-pharmacist", roles = "PHARMACIST")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CarePlanVersionControllerIntegrationTest {

    private static final String VERSIONS = "/api/v1/orders/{id}/careplan/versions";
    private static final String ONE_VERSION = VERSIONS + "/{versionNo}";
    private static final String UPLOAD = "/api/v1/orders/{id}/careplan/upload";

    @Autowired private MockMvc mockMvc;
    @Autowired private CarePlanRepository carePlanRepository;
    @Autowired private CarePlanVersionRepository versionRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private ProviderRepository providerRepository;
    @Autowired private AuditEventRepository auditEventRepository;
    @Autowired private CarePlanVersionRecorder versionRecorder;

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

    @Test
    @DisplayName("Two uploads: the list is newest first, says who, how and when, and has no content")
    void listsVersionsNewestFirstWithoutContent() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        upload(order, "first text");
        upload(order, "second text");

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].versionNo").value(2))
                .andExpect(jsonPath("$[1].versionNo").value(1))
                .andExpect(jsonPath("$[0].source").value("UPLOADED"))
                .andExpect(jsonPath("$[0].createdBy").value("test-pharmacist"))
                .andExpect(jsonPath("$[0].createdAt").isNotEmpty())
                .andExpect(jsonPath("$[0].content").doesNotExist());
    }

    @Test
    @DisplayName("One version returns its own content, also after later uploads replaced the care plan")
    void returnsTheContentOfOneVersion() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        upload(order, "first text");
        upload(order, "second text");

        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.source").value("UPLOADED"))
                .andExpect(jsonPath("$.createdBy").value("test-pharmacist"))
                .andExpect(jsonPath("$.content").value("first text"));
    }

    @Test
    @DisplayName("A care plan that never had content has an empty list")
    void listsNothingBeforeTheFirstContent() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.PENDING, null);

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    @DisplayName("Rejected uploads (busy, or no content) create no version")
    void rejectedUploadsCreateNoVersion() throws Exception {
        Order busy = orderWithCarePlan("100001", CarePlan.Status.PROCESSING, null);
        Order idle = orderWithCarePlan("100002", CarePlan.Status.FAILED, null);

        mockMvc.perform(multipart(UPLOAD, busy.getId()).param("content", "late"))
                .andExpect(status().isConflict());
        mockMvc.perform(multipart(UPLOAD, idle.getId()))
                .andExpect(status().isBadRequest());

        assertThat(versionRepository.count()).isZero();
    }

    @Test
    @DisplayName("Regenerate clears the care plan but keeps its versions and adds none")
    void regenerateKeepsTheVersions() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        upload(order, "kept text");

        mockMvc.perform(post("/api/v1/orders/{id}/regenerate", order.getId())).andExpect(status().isOk());

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.content").value("kept text"));
    }

    @Test
    @DisplayName("Unknown order, unknown version and a number that is not a number: fixed errors")
    void rejectsWhatDoesNotExist() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        upload(order, "text");

        mockMvc.perform(get(VERSIONS, 987654))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        mockMvc.perform(get(ONE_VERSION, 987654, 1))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 99))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CAREPLAN_VERSION_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Care plan version not found"));
        mockMvc.perform(get(ONE_VERSION, order.getId(), "latest"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_PARAM"));
    }

    @Test
    @DisplayName("A version number never reaches another order's content")
    void versionNumbersBelongToTheirOrder() throws Exception {
        Order first = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        Order second = orderWithCarePlan("100002", CarePlan.Status.FAILED, null);
        upload(first, "one");
        upload(second, "two");
        upload(second, "three");

        mockMvc.perform(get(ONE_VERSION, first.getId(), 2)).andExpect(status().isNotFound());
        mockMvc.perform(get(ONE_VERSION, first.getId(), 1)).andExpect(jsonPath("$.content").value("one"));
    }

    @Test
    @DisplayName("An order without a care plan returns CAREPLAN_NOT_FOUND, like the order itself")
    void reportsAnOrderWithoutACarePlan() throws Exception {
        Order order = order("100001");

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CAREPLAN_NOT_FOUND"));
    }

    @Test
    @WithMockUser(roles = "ASSISTANT")
    @DisplayName("An assistant may read versions, as they may read the care plan")
    void assistantsMayReadVersions() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.PENDING, null);

        mockMvc.perform(get(VERSIONS, order.getId())).andExpect(status().isOk());
    }

    @Test
    @WithAnonymousUser
    @DisplayName("Without a token both endpoints return 401")
    void anonymousCallersAreRefused() throws Exception {
        mockMvc.perform(get(VERSIONS, 1)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(ONE_VERSION, 1, 1)).andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "VISITOR")
    @DisplayName("A signed-in account without an application role gets 403")
    void otherRolesAreRefused() throws Exception {
        mockMvc.perform(get(VERSIONS, 1)).andExpect(status().isForbidden());
        mockMvc.perform(get(ONE_VERSION, 1, 1)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Deleting a patient deletes the versions of their care plans")
    void deletingAPatientDeletesTheVersions() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        upload(order, "text");

        mockMvc.perform(delete("/api/v1/patients/{id}", order.getPatient().getId()))
                .andExpect(status().is2xxSuccessful());

        assertThat(versionRepository.count()).isZero();
    }

    @Test
    @DisplayName("Reading versions writes no audit event, like reading the order")
    void readingIsNotAudited() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        upload(order, "text");
        long afterUpload = auditEventRepository.count();

        mockMvc.perform(get(VERSIONS, order.getId())).andExpect(status().isOk());
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1)).andExpect(status().isOk());

        assertThat(auditEventRepository.count()).isEqualTo(afterUpload);
    }

    @Test
    @DisplayName("The sample data of a new installation has a version for every care plan with content, and no other")
    void sampleDataHasVersions() {
        new DataInitializationService(patientRepository, providerRepository, orderRepository, carePlanRepository,
                versionRecorder).run();

        long withContent = carePlanRepository.findAll().stream().filter(plan -> plan.getContent() != null).count();
        assertThat(withContent).isPositive();
        assertThat(versionRepository.findAll())
                .hasSize((int) withContent)
                .allSatisfy(version -> {
                    assertThat(version.getVersionNo()).isEqualTo(1);
                    assertThat(version.getSource()).isEqualTo(CarePlanVersion.Source.GENERATED);
                    assertThat(version.getCreatedBySubject()).isEqualTo("system");
                });
    }

    @Test
    @DisplayName("The text form of a version response leaves the content out, so a log cannot pick it up")
    void toStringHasNoContent() {
        RuleCheckResult ruleCheck = new CarePlanRuleChecker().check("patient text Zqallergy", "Zqdrug", "Zqallergy");
        CarePlanVersionResponse response = new CarePlanVersionResponse(
                1, CarePlanVersion.Source.UPLOADED, Instant.EPOCH, "someone", "patient text",
                RuleStatus.REVIEW_NEEDED, RuleStatus.REVIEW_NEEDED, ruleCheck, false,
                new ReviewResponse(ReviewState.RETURNED, "someone", Instant.EPOCH, "Zqreason", null), false, false);

        assertThat(response.toString()).contains("versionNo=1").doesNotContain("patient text", "Zqallergy");
        assertThat(response.review().toString()).doesNotContain("Zqreason");
        assertThat(new ReturnVersionRequest("Zqreason").toString()).doesNotContain("Zqreason");
        assertThat(new PatientAllergiesResponse("Zqallergy", List.of("Zqother"), "Zqallergy").toString())
                .doesNotContain("Zqallergy", "Zqother");
        // the pieces of a result are safe in a log on their own, too
        assertThat(ruleCheck.toString()).doesNotContain("Zqallergy", "Zqdrug");
        assertThat(ruleCheck.allergy().findings()).isNotEmpty();
        assertThat(ruleCheck.allergy().findings().toString()).doesNotContain("Zqallergy", "Zqdrug");
    }

    // ----- the result of the rule checks -----

    @Test
    @DisplayName("An upload is checked: statuses in the list, the findings and the allergy text in the detail")
    void anUploadComesWithItsRuleCheck() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        setAllergies(order, "Penicillin (hives)");
        upload(order, "Goals:\n- Improve symptom control\nPharmacist interventions:\n- Start amoxicillin 500 mg");

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(jsonPath("$[0].sectionStatus").value("REVIEW_NEEDED"))
                .andExpect(jsonPath("$[0].allergyStatus").value("REVIEW_NEEDED"))
                .andExpect(jsonPath("$[0].ruleCheck").doesNotExist());
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.sectionStatus").value("REVIEW_NEEDED"))
                .andExpect(jsonPath("$.allergyStatus").value("REVIEW_NEEDED"))
                .andExpect(jsonPath("$.ruleCheck.rulesVersion").value(1))
                .andExpect(jsonPath("$.ruleCheck.sections.items[0].section").value("PROBLEM_LIST"))
                .andExpect(jsonPath("$.ruleCheck.sections.items[0].result").value("MISSING"))
                .andExpect(jsonPath("$.ruleCheck.sections.items[1].result").value("FOUND"))
                .andExpect(jsonPath("$.ruleCheck.allergy.checkedRecord").value("Penicillin (hives)"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings.length()").value(1))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].kind").value("CONFLICT"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].term").value("amoxicillin"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].location").value("PLAN"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].line").value(4))
                .andExpect(jsonPath("$.allergyRecordChanged").value(false));
    }

    @Test
    @DisplayName("The medication of the order is checked too, and the result keeps no piece of the plan")
    void theOrderMedicationIsChecked() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        setAllergies(order, "Privigen");
        upload(order, "a plan with nothing in it, Zqsecret");

        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.allergyStatus").value("REVIEW_NEEDED"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].location").value("ORDER_MEDICATION"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].term").value("ivig"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].line").value(0));
        assertThat(versionRepository.findAll()).singleElement()
                .satisfies(version -> assertThat(version.getRuleCheck()).doesNotContain("Zqsecret"));
    }

    @Test
    @DisplayName("Allergies the orders reported are checked together with the record")
    void reportedAllergiesAreChecked() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        setAllergies(order, "Sulfa");
        order.setReportedAllergies("Penicillin");
        orderRepository.save(order);
        upload(order, "Start amoxicillin");

        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.ruleCheck.allergy.checkedRecord").value("Sulfa; Penicillin"))
                .andExpect(jsonPath("$.ruleCheck.allergy.findings[0].allergy").value("Penicillin"));
    }

    @Test
    @DisplayName("After the patient's allergies change, the detail says the result may be out of date")
    void saysWhenTheAllergyRecordChanged() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        setAllergies(order, "Penicillin");
        upload(order, "Start amoxicillin");

        setAllergies(order, "penicillin; Sulfa");
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.allergyRecordChanged").value(true))
                .andExpect(jsonPath("$.ruleCheck.allergy.checkedRecord").value("Penicillin"));

        setAllergies(order, " PENICILLIN ");
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.allergyRecordChanged").value(false));
    }

    @Test
    @DisplayName("No allergy record: not checked, with the reason; the sections are checked anyway")
    void noAllergyRecord() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.FAILED, null);
        upload(order, "Start amoxicillin");

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(jsonPath("$[0].allergyStatus").value("NOT_CHECKED"))
                .andExpect(jsonPath("$[0].sectionStatus").value("REVIEW_NEEDED"));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.ruleCheck.allergy.reason").value("NO_ALLERGY_RECORD"))
                .andExpect(jsonPath("$.allergyRecordChanged").value(false));
    }

    @Test
    @DisplayName("A version written before the checks existed is NOT_CHECKED, never \"nothing found\"")
    void anOldVersionWasNeverChecked() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.COMPLETED, "old text");
        CarePlan carePlan = carePlanRepository.findByOrderId(order.getId()).orElseThrow();
        versionRepository.save(new CarePlanVersion(
                carePlan, 1, CarePlanVersion.Source.GENERATED, "old text", "system", null, null, null));

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(jsonPath("$[0].sectionStatus").value("NOT_CHECKED"))
                .andExpect(jsonPath("$[0].allergyStatus").value("NOT_CHECKED"));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(jsonPath("$.sectionStatus").value("NOT_CHECKED"))
                .andExpect(jsonPath("$.allergyStatus").value("NOT_CHECKED"))
                .andExpect(jsonPath("$.ruleCheck.rulesVersion").value(0))
                .andExpect(jsonPath("$.ruleCheck.sections.status").value("NOT_CHECKED"))
                .andExpect(jsonPath("$.ruleCheck.sections.items.length()").value(0))
                .andExpect(jsonPath("$.ruleCheck.allergy.status").value("NOT_CHECKED"))
                .andExpect(jsonPath("$.ruleCheck.allergy.reason").value("CHECK_NOT_RUN"))
                .andExpect(jsonPath("$.allergyRecordChanged").doesNotExist());
    }

    @Test
    @DisplayName("A stored result that cannot be read, or a status nobody knows, is not turned into good news")
    void aDamagedResultIsNotGuessed() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.COMPLETED, "text");
        CarePlan carePlan = carePlanRepository.findByOrderId(order.getId()).orElseThrow();
        versionRepository.save(new CarePlanVersion(carePlan, 1, CarePlanVersion.Source.GENERATED, "text", "system",
                "NO_ISSUE_FOUND", "SOME_FUTURE_STATUS", "{not json"));

        mockMvc.perform(get(VERSIONS, order.getId()))
                .andExpect(jsonPath("$[0].sectionStatus").value("NO_ISSUE_FOUND"))
                .andExpect(jsonPath("$[0].allergyStatus").value("ERROR"));
        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("text"))
                .andExpect(jsonPath("$.ruleCheck").doesNotExist())
                .andExpect(jsonPath("$.allergyRecordChanged").doesNotExist());
    }

    @Test
    @WithMockUser(roles = "ASSISTANT")
    @DisplayName("An assistant sees the result as well")
    void assistantsSeeTheResult() throws Exception {
        Order order = orderWithCarePlan("100001", CarePlan.Status.COMPLETED, "text");
        CarePlan carePlan = carePlanRepository.findByOrderId(order.getId()).orElseThrow();
        RuleCheckResult result = new CarePlanRuleChecker().check("text", null, null);
        versionRepository.save(new CarePlanVersion(carePlan, 1, CarePlanVersion.Source.GENERATED, "text", "system",
                result.sections().status().name(), result.allergy().status().name(),
                RuleCheckJson.toJson(result)));

        mockMvc.perform(get(ONE_VERSION, order.getId(), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ruleCheck.rulesVersion").value(1));
    }

    // ----- helpers -----

    private void setAllergies(Order order, String allergies) {
        Patient patient = order.getPatient();
        patient.setAllergies(allergies);
        patientRepository.save(patient);
    }

    private void upload(Order order, String content) throws Exception {
        mockMvc.perform(multipart(UPLOAD, order.getId()).param("content", content))
                .andExpect(status().isOk());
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
