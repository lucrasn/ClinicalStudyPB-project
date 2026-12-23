package clinicalstudypb.auth;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.auth.api.AuthContextController;
import clinicalstudypb.auth.application.AuthContextService;
import clinicalstudypb.memberships.domain.StudyMembershipSummaryView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.studies.domain.StudyStatus;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifica serialização HTTP de {@code GET /api/me/context} em {@link AuthContextController}
 * (RF31, T36.3).
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@WebMvcTest(AuthContextController.class)
@AutoConfigureMockMvc(addFilters = false)
class AuthContextControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthContextService authContextService;

    @Test
    void getContextSerializesUserFlagsAndOrderedMemberships() throws Exception {
        User researcher = new User("Paula Pesquisadora", "paula@test.local", "hash", UserRole.RESEARCHER);
        ReflectionTestUtils.setField(researcher, "id", 3L);
        List<StudyMembershipSummaryView> memberships = List.of(
                new StudyMembershipSummaryView(1L, "Estudo A", StudyStatus.EXECUTION, StudyRole.RESEARCHER, true),
                new StudyMembershipSummaryView(2L, "Estudo B", StudyStatus.RECRUITMENT, StudyRole.PARTICIPANT, false));
        when(authContextService.currentContext())
                .thenReturn(new AuthContextService.AuthContextSnapshot(researcher, true, true, memberships));

        mockMvc.perform(get("/api/me/context"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(3))
                .andExpect(jsonPath("$.user.role").value("RESEARCHER"))
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships.length()").value(2))
                .andExpect(jsonPath("$.memberships[0].studyId").value(1))
                .andExpect(jsonPath("$.memberships[0].studyTitle").value("Estudo A"))
                .andExpect(jsonPath("$.memberships[0].studyStatus").value("EXECUTION"))
                .andExpect(jsonPath("$.memberships[0].role").value("RESEARCHER"))
                .andExpect(jsonPath("$.memberships[0].responsible").value(true))
                .andExpect(jsonPath("$.memberships[1].studyId").value(2))
                .andExpect(jsonPath("$.memberships[1].role").value("PARTICIPANT"))
                .andExpect(jsonPath("$.memberships[1].responsible").value(false));
    }
}
