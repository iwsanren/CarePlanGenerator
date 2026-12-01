package com.page24.backend.controller;

import com.page24.backend.entity.Order;
import com.page24.backend.repository.CarePlanRepository;
import com.page24.backend.repository.OrderRepository;
import com.page24.backend.repository.PatientRepository;
import com.page24.backend.repository.ProviderRepository;
import com.page24.backend.service.DataInitializationService;
import com.page24.backend.service.QueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@org.springframework.security.test.context.support.WithMockUser(username = "test-pharmacist", roles = "PHARMACIST")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IntakeControllerIntegrationTest {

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

    @BeforeEach
    void cleanDatabase() {
        carePlanRepository.deleteAll();
        orderRepository.deleteAll();
        patientRepository.deleteAll();
        providerRepository.deleteAll();
    }

    @Test
    @DisplayName("POST /api/v1/intake/clinic-b - success + pending + enqueue")
    void shouldCreateOrderFromClinicB() throws Exception {
        mockMvc.perform(post("/api/v1/intake/clinic-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clinicJson("IVIG", "1111111111", "123456", "G70.00")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.resultType").value("SUCCESS"))
                .andExpect(jsonPath("$.status").value("PENDING"));

        verify(queueService, atLeastOnce()).enqueue(anyLong());
    }

    @Test
    @DisplayName("POST /api/v1/intake/clinic-b - a field the API does not know does not make the order fail")
    void shouldIgnoreAnUnknownFieldFromClinicB() throws Exception {
        String json = clinicJson("IVIG", "1111111111", "123456", "G70.00")
                .replaceFirst("\\{", "{\"field_added_by_the_clinic\": {\"a\": 1},");

        mockMvc.perform(post("/api/v1/intake/clinic-b").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"));

        verify(queueService, atLeastOnce()).enqueue(anyLong());
    }

    @Test
    @DisplayName("POST /api/v1/intake/clinic-b - the 400 for a wrong type names the field, not an internal class")
    void clinicBWrongTypeErrorDoesNotLeakClassNames() throws Exception {
        String json = clinicJson("IVIG", "1111111111", "123456", "G70.00")
                .replaceFirst("\\}\\s*$", ", \"med_hx\": {\"a\": 1}}");

        mockMvc.perform(post("/api/v1/intake/clinic-b").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CLINIC_B_JSON"))
                .andExpect(jsonPath("$.detail.reason").value("Field 'med_hx' has the wrong type"))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("com.page24"))));

        assertNothingWasCreated();
    }

    @Test
    @DisplayName("POST /api/v1/intake/pharma-corp - success + pending + enqueue")
    void shouldCreateOrderFromPharmaCorp() throws Exception {
        mockMvc.perform(post("/api/v1/intake/pharma-corp")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(pharmaXml("Octagam", "5678901234", "345678", "G70.01")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.resultType").value("SUCCESS"))
                .andExpect(jsonPath("$.status").value("PENDING"));

        verify(queueService, atLeastOnce()).enqueue(anyLong());
    }

    @Test
    @DisplayName("POST /api/v1/intake/hospital-d - success + pending + enqueue")
    void shouldCreateOrderFromHospitalD() throws Exception {
        mockMvc.perform(post("/api/v1/intake/hospital-d")
                        .contentType("text/csv")
                        .content(hospitalDCsv("Privigen", "1122334455", "456789", "G70.00")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.resultType").value("SUCCESS"))
                .andExpect(jsonPath("$.status").value("PENDING"));

        verify(queueService, atLeastOnce()).enqueue(anyLong());
    }

    @Test
    @DisplayName("intake validation - invalid NPI should return 400")
    void shouldReturnValidationErrorForInvalidNpi() throws Exception {
        mockMvc.perform(post("/api/v1/intake/clinic-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clinicJson("IVIG", "12345", "123456", "G70.00")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("validation"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST_PARAM"))
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.httpStatus").value(400));
    }

    @Test
    @DisplayName("intake duplicate block - cross source same day should return 409")
    void shouldBlockSameDayDuplicateAcrossSources() throws Exception {
        mockMvc.perform(post("/api/v1/intake/clinic-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clinicJson("GAMUNEX", "1111111111", "777777", "G70.00")))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/intake/pharma-corp")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(pharmaXml("GAMUNEX", "1111111111", "777777", "G70.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("block"))
                .andExpect(jsonPath("$.code").value("DUPLICATE_ORDER_SAME_DAY"));
    }

    @Test
    @DisplayName("intake duplicate warning - cross-day requires confirm")
    void shouldReturnWarningThenAllowWhenConfirmTrue() throws Exception {
        String medication = "HISTORY_MED";

        mockMvc.perform(post("/api/v1/intake/clinic-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(clinicJson(medication, "1111111111", "999999", "G70.00")))
                .andExpect(status().isCreated());

        Order firstOrder = orderRepository.findAll().get(0);
        firstOrder.setCreatedAt(LocalDateTime.now().minusDays(1));
        orderRepository.save(firstOrder);

        mockMvc.perform(post("/api/v1/intake/pharma-corp")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(pharmaXml(medication, "1111111111", "999999", "G70.00")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("warning"))
                .andExpect(jsonPath("$.code").value("CONFIRMATION_REQUIRED"));

        mockMvc.perform(post("/api/v1/intake/pharma-corp?confirm=true")
                        .contentType(MediaType.APPLICATION_XML)
                        .content(pharmaXml(medication, "1111111111", "999999", "G70.00")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.resultType").value("WARNING"));
    }

    @Test
    @DisplayName("hospital-d - a header row with no data row returns 400, not 500")
    void hospitalDWithOnlyAHeaderIsABadRequest() throws Exception {
        String headerOnly = hospitalDCsv("Privigen", "1122334455", "456789", "G70.00").lines().findFirst().orElseThrow();

        mockMvc.perform(post("/api/v1/intake/hospital-d").contentType("text/csv").content(headerOnly))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("validation"))
                .andExpect(jsonPath("$.code").value("INVALID_HOSPITAL_D_CSV"))
                .andExpect(jsonPath("$.httpStatus").value(400));

        assertNothingWasCreated();
    }

    @Test
    @DisplayName("hospital-d - a date of birth that is not yyyyMMdd returns 400, not 500")
    void hospitalDWithABadDateOfBirthIsABadRequest() throws Exception {
        String csv = hospitalDCsv("Privigen", "1122334455", "456789", "G70.00").replace("19910417", "17-04-1991");

        mockMvc.perform(post("/api/v1/intake/hospital-d").contentType("text/csv").content(csv))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_OF_BIRTH"))
                .andExpect(jsonPath("$.detail.field").value("pt_dob_yyyymmdd"))
                .andExpect(jsonPath("$.detail.expectedFormat").value("yyyyMMdd"));

        assertNothingWasCreated();
    }

    @Test
    @DisplayName("hospital-d - a missing date of birth returns 400 naming the field, not 500")
    void hospitalDWithoutADateOfBirthIsABadRequest() throws Exception {
        String csv = hospitalDCsv("Privigen", "1122334455", "456789", "G70.00").replace("19910417", "");

        mockMvc.perform(post("/api/v1/intake/hospital-d").contentType("text/csv").content(csv))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("patient.dateOfBirth is required")));

        assertNothingWasCreated();
    }

    @Test
    @DisplayName("pharma-corp - a date of birth that is not yyyy-MM-dd returns 400, not 500")
    void pharmaCorpWithABadDateOfBirthIsABadRequest() throws Exception {
        String xml = pharmaXml("Octagam", "5678901234", "345678", "G70.01").replace("1985-03-22", "22-03-1985");

        mockMvc.perform(post("/api/v1/intake/pharma-corp").contentType(MediaType.APPLICATION_XML).content(xml))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_OF_BIRTH"))
                .andExpect(jsonPath("$.detail.field").value("DateOfBirth"))
                .andExpect(jsonPath("$.detail.expectedFormat").value("yyyy-MM-dd"));

        assertNothingWasCreated();
    }

    @Test
    @DisplayName("clinic-b - a date of birth that is not MM/dd/yyyy returns 400, not 500")
    void clinicBWithABadDateOfBirthIsABadRequest() throws Exception {
        String json = clinicJson("IVIG", "1111111111", "123456", "G70.00").replace("03/22/1985", "1985-03-22");

        mockMvc.perform(post("/api/v1/intake/clinic-b").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_OF_BIRTH"))
                .andExpect(jsonPath("$.detail.field").value("pt.dob"))
                .andExpect(jsonPath("$.detail.expectedFormat").value("MM/dd/yyyy"));

        assertNothingWasCreated();
    }

    @Test
    @DisplayName("clinic-b - a date of birth that does not exist (02/30) returns 400 instead of being moved to 02/28")
    void clinicBWithANonExistentDateOfBirthIsABadRequest() throws Exception {
        String json = clinicJson("IVIG", "1111111111", "123456", "G70.00").replace("03/22/1985", "02/30/1985");

        mockMvc.perform(post("/api/v1/intake/clinic-b").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_OF_BIRTH"))
                .andExpect(jsonPath("$.detail.field").value("pt.dob"));

        assertNothingWasCreated();
    }

    @Test
    @DisplayName("clinic-b: the allergies of the JSON are saved on the new patient")
    void savesAllergiesFromClinicB() throws Exception {
        mockMvc.perform(post("/api/v1/intake/clinic-b").contentType(MediaType.APPLICATION_JSON)
                        .content(clinicJson("IVIG", "1111111111", "123456", "G70.00")))
                .andExpect(status().isCreated());

        assertThat(savedAllergies("123456")).isEqualTo("Penicillin; Sulfa");
    }

    @Test
    @DisplayName("clinic-b: an empty or missing allergies array is \"not recorded\", not \"none\"")
    void emptyClinicBAllergiesAreNotRecorded() throws Exception {
        String json = clinicJson("IVIG", "1111111111", "123456", "G70.00")
                .replace("[\"Penicillin\", \"Sulfa\"]", "[]");

        mockMvc.perform(post("/api/v1/intake/clinic-b").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated());

        assertThat(savedAllergies("123456")).isNull();
    }

    @Test
    @DisplayName("pharma-corp: the allergy section of the XML is saved on the new patient")
    void savesAllergiesFromPharmaCorp() throws Exception {
        String xml = pharmaXml("IVIG", "1111111111", "123456", "G70.00").replace("<MedicationHistory>",
                "<AllergyInformation><HasKnownAllergies>true</HasKnownAllergies><AllergyList>"
                        + "<Allergy>Penicillin</Allergy></AllergyList></AllergyInformation><MedicationHistory>");

        mockMvc.perform(post("/api/v1/intake/pharma-corp").contentType(MediaType.APPLICATION_XML).content(xml))
                .andExpect(status().isCreated());

        assertThat(savedAllergies("123456")).isEqualTo("Penicillin");
    }

    @Test
    @DisplayName("hospital-d: the CSV format has no allergy column, so nothing is recorded")
    void hospitalDHasNoAllergies() throws Exception {
        mockMvc.perform(post("/api/v1/intake/hospital-d").contentType("text/csv")
                        .content(hospitalDCsv("IVIG", "1111111111", "123456", "G70.00")))
                .andExpect(status().isCreated());

        assertThat(savedAllergies("123456")).isNull();
    }

    private String savedAllergies(String mrn) {
        return patientRepository.findByMrn(mrn).orElseThrow().getAllergies();
    }

    private void assertNothingWasCreated() {
        assertThat(orderRepository.count()).as("no order is saved for a rejected request").isZero();
        verify(queueService, never()).enqueue(anyLong());
    }

    private String clinicJson(String medicationName, String npi, String mrn, String primaryDx) {
        return String.format("""
                {
                  "order_info": {
                    "created": "01/15/2025 2:30 PM",
                    "src": "DOWNTOWN_CLINIC"
                  },
                  "pt": {
                    "mrn": "%s",
                    "fname": "Jane",
                    "lname": "Smith",
                    "mi": "A",
                    "dob": "03/22/1985",
                    "gender": "F",
                    "wt": 65,
                    "wt_unit": "kg"
                  },
                  "provider": {
                    "name": "Dr. Emily Johnson",
                    "npi_num": "%s"
                  },
                  "dx": {
                    "primary": "%s",
                    "secondary": ["E11.9", "I10"]
                  },
                  "rx": {
                    "med_name": "%s",
                    "ndc": "13533-0800-20",
                    "dosage": "32.5g",
                    "freq": "every day"
                  },
                  "allergies": ["Penicillin", "Sulfa"],
                  "med_hx": ["Metformin 500mg twice daily"],
                  "clinical_notes": "Patient presents with progressive weakness."
                }
                """, mrn, npi, primaryDx, medicationName);
    }

    private String pharmaXml(String medicationName, String npi, String mrn, String primaryDx) {
        return String.format("""
                <?xml version="1.0" encoding="UTF-8"?>
                <CareOrderRequest>
                    <RequestMetadata>
                        <SourceSystem>PharmaCorp_Portal</SourceSystem>
                        <RequestTimestamp>2025-01-15T14:30:52Z</RequestTimestamp>
                        <RequestId>REQ-2025-00012345</RequestId>
                    </RequestMetadata>
                    <PatientInformation>
                        <MedicalRecordNumber>%s</MedicalRecordNumber>
                        <PatientName>
                            <FirstName>Jane</FirstName>
                            <MiddleName>A</MiddleName>
                            <LastName>Smith</LastName>
                        </PatientName>
                        <DateOfBirth>1985-03-22</DateOfBirth>
                    </PatientInformation>
                    <PrescriberInformation>
                        <FullName>Dr. Emily Johnson</FullName>
                        <NPINumber>%s</NPINumber>
                    </PrescriberInformation>
                    <DiagnosisList>
                        <PrimaryDiagnosis>
                            <ICDCode>%s</ICDCode>
                        </PrimaryDiagnosis>
                        <SecondaryDiagnoses>
                            <Diagnosis><ICDCode>I10</ICDCode></Diagnosis>
                            <Diagnosis><ICDCode>E11.9</ICDCode></Diagnosis>
                        </SecondaryDiagnoses>
                    </DiagnosisList>
                    <MedicationOrder>
                        <DrugName>%s</DrugName>
                    </MedicationOrder>
                    <MedicationHistory>
                        <Medication>
                            <MedicationName>Prednisone</MedicationName>
                            <Dosage>15 mg</Dosage>
                            <Route>Oral</Route>
                            <Frequency>Once daily</Frequency>
                        </Medication>
                    </MedicationHistory>
                    <ClinicalDocumentation>
                        <NarrativeText>Clinical note from pharma source.</NarrativeText>
                    </ClinicalDocumentation>
                </CareOrderRequest>
                """, mrn, npi, primaryDx, medicationName);
    }

    private String hospitalDCsv(String medicationName, String npi, String mrn, String primaryDx) {
        return String.format("""
                source_system,request_id,created_at,pt_id,pt_given,pt_family,pt_dob_yyyymmdd,doc_npi,doc_full_name,drug_label,dx_primary,dx_extra,med_hist_blob,clinical_note_blob
                HOSPITAL_D,REQ-9001,2026-03-19T10:30:00Z,%s,Olivia,Brown,19910417,%s,Dr. Sarah Lee,%s,%s,I10|E11.9,Metformin 500mg BID;Lisinopril 10mg QD,Progressive weakness for 2 weeks
                """, mrn, npi, medicationName, primaryDx).trim();
    }
}

