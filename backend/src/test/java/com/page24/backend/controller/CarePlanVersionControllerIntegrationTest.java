package com.page24.backend.controller;

import com.page24.backend.dto.CarePlanVersionResponse;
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
        CarePlanVersionResponse response = new CarePlanVersionResponse(
                1, CarePlanVersion.Source.UPLOADED, Instant.EPOCH, "someone", "patient text");

        assertThat(response.toString()).contains("versionNo=1").doesNotContain("patient text");
    }

    // ----- helpers -----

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
