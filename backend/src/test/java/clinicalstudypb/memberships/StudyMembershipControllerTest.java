package clinicalstudypb.memberships;

import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.memberships.api.StudyMembershipController;
import clinicalstudypb.memberships.application.StudyMembershipService;
import clinicalstudypb.memberships.domain.StudyMembershipConflictException;
import clinicalstudypb.memberships.domain.StudyMembershipView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.users.domain.UserRole;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifica camada HTTP, validação de entrada e mapeamento de erros de {@link StudyMembershipController}
 * (RF31, T36.2).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@WebMvcTest(StudyMembershipController.class)
@AutoConfigureMockMvc(addFilters = false)
class StudyMembershipControllerTest {

    private static final Instant CREATED_AT = Instant.parse("2026-12-18T12:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StudyMembershipService service;

    @Test
    void listForwardsOptionalRoleAndRejectsInvalidRoleParam() throws Exception {
        StudyMembershipView row = new StudyMembershipView(
                1L, 3L, "Paula", "paula@t.local", UserRole.RESEARCHER, true,
                StudyRole.RESEARCHER, true, CREATED_AT);
        when(service.list(1L, StudyRole.RESEARCHER)).thenReturn(List.of(row));

        mockMvc.perform(get("/api/studies/{studyId}/memberships", 1L).param("role", "RESEARCHER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].studyId").value(1))
                .andExpect(jsonPath("$[0].userId").value(3))
                .andExpect(jsonPath("$[0].accountRole").value("RESEARCHER"))
                .andExpect(jsonPath("$[0].role").value("RESEARCHER"))
                .andExpect(jsonPath("$[0].responsible").value(true))
                .andExpect(jsonPath("$[0].createdAt").value("2026-12-18T12:00:00Z"));
        verify(service).list(1L, StudyRole.RESEARCHER);

        mockMvc.perform(get("/api/studies/{studyId}/memberships", 1L).param("role", "INVALID"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createReturns201WithLocationValidatesPayloadAndMapsConflicts() throws Exception {
        StudyMembershipView created = new StudyMembershipView(
                1L, 9L, "Ana", "ana@t.local", UserRole.PARTICIPANT, true,
                StudyRole.RESEARCHER, false, CREATED_AT);
        when(service.grantResearcher(1L, 9L, StudyRole.RESEARCHER)).thenReturn(created);

        mockMvc.perform(post("/api/studies/{studyId}/memberships", 1L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":9,\"role\":\"RESEARCHER\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, "/api/studies/1/memberships/9"))
                .andExpect(jsonPath("$.userId").value(9))
                .andExpect(jsonPath("$.accountRole").value("PARTICIPANT"))
                .andExpect(jsonPath("$.role").value("RESEARCHER"))
                .andExpect(jsonPath("$.responsible").value(false));

        when(service.grantResearcher(1L, 10L, StudyRole.RESEARCHER))
                .thenThrow(new StudyMembershipConflictException(
                        StudyMembershipConflictException.STUDY_MEMBERSHIP_CONFLICT, "Vínculo já existente."));
        mockMvc.perform(post("/api/studies/{studyId}/memberships", 1L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":10,\"role\":\"RESEARCHER\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("STUDY_MEMBERSHIP_CONFLICT"));

        mockMvc.perform(post("/api/studies/{studyId}/memberships", 1L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":0,\"role\":\"RESEARCHER\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/studies/{studyId}/memberships", 1L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":9}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deleteReturnsNoContentAndMapsNotFoundAndConflict() throws Exception {
        doNothing().when(service).revokeResearcher(1L, 9L);
        doThrow(new ResourceNotFoundException("Vínculo não encontrado"))
                .when(service).revokeResearcher(1L, 99L);
        doThrow(new StudyMembershipConflictException(
                StudyMembershipConflictException.CANNOT_REMOVE_STUDY_RESPONSIBLE, "Responsável protegido."))
                .when(service).revokeResearcher(1L, 3L);

        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", 1L, 9L))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", 1L, 99L))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", 1L, 3L))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANNOT_REMOVE_STUDY_RESPONSIBLE"));

        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", 1L, "abc"))
                .andExpect(status().isBadRequest());
        verify(service).revokeResearcher(1L, 9L);
    }

    @Test
    void invalidJsonBodyDoesNotCallService() throws Exception {
        mockMvc.perform(post("/api/studies/{studyId}/memberships", 1L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":9,\"role\":\"COORDINATOR\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
