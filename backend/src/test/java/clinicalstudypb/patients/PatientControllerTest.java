package clinicalstudypb.patients;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.candidates.domain.CandidateStatus;
import clinicalstudypb.participants.domain.ParticipantStatus;
import clinicalstudypb.patients.api.PatientController;
import clinicalstudypb.patients.application.PatientService;
import clinicalstudypb.patients.domain.InvalidPatientFilterException;
import clinicalstudypb.patients.domain.PatientAccountStatus;
import clinicalstudypb.patients.domain.PatientAccountView;
import clinicalstudypb.patients.domain.PatientConflictException;
import clinicalstudypb.patients.domain.PatientStudySummary;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.studies.domain.StudyStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifica a camada HTTP, serialização JSON e mapeamento de erros de {@link PatientController}
 * na gestão de pacientes pelo coordenador (Backlog 2.2–2.4, T32.3).
 *
 * @author Júlia Pamplona
 * @since 2026-12-08
 * @version 0.0.1
 */
@WebMvcTest(PatientController.class)
@AutoConfigureMockMvc(addFilters = false)
class PatientControllerTest {

    private static final String PATIENTS_URL = "/api/patients";
    private static final Instant EXPIRES_AT = Instant.parse("2026-12-01T18:00:00Z");
    private static final Instant ARCHIVED_AT = Instant.parse("2026-11-30T18:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PatientService service;

    @Test
    void listForwardsStatusAndSearchAndSerializesStudiesOmittingNullFields() throws Exception {
        PatientStudySummary included = new PatientStudySummary(
                3L, "Estudo Clínico", StudyStatus.EXECUTION, 30L, CandidateStatus.INCLUDED, 300L,
                ParticipantStatus.ACTIVE);
        PatientStudySummary invited = new PatientStudySummary(
                4L, "Outro Estudo", StudyStatus.RECRUITMENT, 40L, CandidateStatus.INVITED, null, null);
        when(service.list(PatientAccountStatus.PENDING_ACTIVATION, "ana")).thenReturn(List.of(
                new PatientAccountView(1L, "Ana", "ana@t.local", PatientAccountStatus.PENDING_ACTIVATION,
                        true, false, EXPIRES_AT, null, List.of(included, invited))));

        mockMvc.perform(get(PATIENTS_URL).param("status", "PENDING_ACTIVATION").param("search", "ana"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(1))
                .andExpect(jsonPath("$[0].name").value("Ana"))
                .andExpect(jsonPath("$[0].email").value("ana@t.local"))
                .andExpect(jsonPath("$[0].accountStatus").value("PENDING_ACTIVATION"))
                .andExpect(jsonPath("$[0].hasActiveParticipation").value(true))
                .andExpect(jsonPath("$[0].staffAccount").value(false))
                .andExpect(jsonPath("$[0].activationExpiresAt").value("2026-12-01T18:00:00Z"))
                .andExpect(jsonPath("$[0].archivedAt").doesNotExist())
                .andExpect(jsonPath("$[0].studies[0].studyId").value(3))
                .andExpect(jsonPath("$[0].studies[0].studyTitle").value("Estudo Clínico"))
                .andExpect(jsonPath("$[0].studies[0].studyStatus").value("EXECUTION"))
                .andExpect(jsonPath("$[0].studies[0].candidateId").value(30))
                .andExpect(jsonPath("$[0].studies[0].candidateStatus").value("INCLUDED"))
                .andExpect(jsonPath("$[0].studies[0].participantId").value(300))
                .andExpect(jsonPath("$[0].studies[0].participationStatus").value("ACTIVE"))
                .andExpect(jsonPath("$[0].studies[1].candidateStatus").value("INVITED"))
                .andExpect(jsonPath("$[0].studies[1].participantId").doesNotExist())
                .andExpect(jsonPath("$[0].studies[1].participationStatus").doesNotExist());

        verify(service).list(PatientAccountStatus.PENDING_ACTIVATION, "ana");
    }

    @Test
    void listWithoutParametersReturnsEmptyArrayAndRejectsUnknownStatusBeforeCallingService() throws Exception {
        when(service.list(null, null)).thenReturn(List.of());

        mockMvc.perform(get(PATIENTS_URL))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
        verify(service).list(null, null);

        mockMvc.perform(get(PATIENTS_URL).param("status", "INACTIVE"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(PATIENTS_URL).param("status", "active"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listMapsInvalidSearchToProblemDetail() throws Exception {
        when(service.list(any(), any())).thenThrow(new InvalidPatientFilterException(
                InvalidPatientFilterException.INVALID_PATIENT_SEARCH,
                "O parâmetro de busca deve ter até 120 caracteres."));

        mockMvc.perform(get(PATIENTS_URL).param("search", "x".repeat(121)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("INVALID_PATIENT_SEARCH"))
                .andExpect(jsonPath("$.detail").value("O parâmetro de busca deve ter até 120 caracteres."));
    }

    @Test
    void deactivateReturnsDeactivatedAccountAndMapsConflictsAndNotFound() throws Exception {
        when(service.deactivate(5L)).thenReturn(new PatientAccountView(
                5L, "Eva", "eva@t.local", PatientAccountStatus.DEACTIVATED, false, false, null, null, List.of()));
        when(service.deactivate(6L)).thenThrow(new PatientConflictException(
                PatientConflictException.PATIENT_HAS_ACTIVE_PARTICIPATION, "Participação ativa."));
        when(service.deactivate(7L)).thenThrow(new PatientConflictException(
                PatientConflictException.PATIENT_ALREADY_DEACTIVATED, "Já desativada."));
        when(service.deactivate(8L)).thenThrow(new ResourceNotFoundException("Paciente não encontrado: 8"));

        mockMvc.perform(post(PATIENTS_URL + "/{userId}/deactivate", 5L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(5))
                .andExpect(jsonPath("$.accountStatus").value("DEACTIVATED"))
                .andExpect(jsonPath("$.hasActiveParticipation").value(false))
                .andExpect(jsonPath("$.activationExpiresAt").doesNotExist())
                .andExpect(jsonPath("$.archivedAt").doesNotExist())
                .andExpect(jsonPath("$.studies").isEmpty());
        mockMvc.perform(post(PATIENTS_URL + "/{userId}/deactivate", 6L))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PATIENT_HAS_ACTIVE_PARTICIPATION"));
        mockMvc.perform(post(PATIENTS_URL + "/{userId}/deactivate", 7L))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PATIENT_ALREADY_DEACTIVATED"));
        mockMvc.perform(post(PATIENTS_URL + "/{userId}/deactivate", 8L))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Paciente não encontrado: 8"));
    }

    @Test
    void archiveExpiredReturnsArchivedAccountAndMapsNotExpiredConflict() throws Exception {
        when(service.archiveExpired(9L)).thenReturn(new PatientAccountView(
                9L, "Gil", "gil@t.local", PatientAccountStatus.ARCHIVED, false, false, null, ARCHIVED_AT, List.of()));
        when(service.archiveExpired(10L)).thenThrow(new PatientConflictException(
                PatientConflictException.PATIENT_NOT_EXPIRED, "Convite ainda válido."));

        mockMvc.perform(post(PATIENTS_URL + "/{userId}/archive-expired", 9L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountStatus").value("ARCHIVED"))
                .andExpect(jsonPath("$.archivedAt").value("2026-11-30T18:00:00Z"))
                .andExpect(jsonPath("$.activationExpiresAt").doesNotExist());
        mockMvc.perform(post(PATIENTS_URL + "/{userId}/archive-expired", 10L))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PATIENT_NOT_EXPIRED"));
    }

    @Test
    void nonNumericUserIdIsRejectedBeforeCallingService() throws Exception {
        mockMvc.perform(post(PATIENTS_URL + "/{userId}/deactivate", "abc"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(PATIENTS_URL + "/{userId}/archive-expired", "abc"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }
}
