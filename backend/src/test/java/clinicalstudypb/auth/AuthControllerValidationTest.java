package clinicalstudypb.auth;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.auth.api.AuthController;
import clinicalstudypb.auth.application.ActivationService;
import clinicalstudypb.auth.application.AuthContextService;
import clinicalstudypb.auth.application.AuthService;
import clinicalstudypb.auth.application.JwtToken;
import clinicalstudypb.auth.application.PasswordChangeService;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifica o contrato HTTP de validação do login.
 *
 * @author Lucas N. de Araújo
 * @since 2026-10-24
 * @version 0.0.1
 */
@WebMvcTest(AuthController.class)
@AutoConfigureMockMvc(addFilters = false)
class AuthControllerValidationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private ActivationService activationService;

    @MockitoBean
    private PasswordChangeService passwordChangeService;

    @MockitoBean
    private AuthContextService authContextService;

    @Test
    void invalidEmailReturnsFieldError() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"invalido","password":"teste"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("email"));
    }

    @Test
    void invalidActivationRequestReturnsProblemDetailAndSkipsService() throws Exception {
        mockMvc.perform(post("/api/auth/activation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"invalido","activationCode":" "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("ACTIVATION_INVALID"));
        verifyNoInteractions(activationService);
    }

    @Test
    void loginIncludesAdditiveContextFieldsAndMemberships() throws Exception {
        User researcher = new User("Paula", "paula@test.local", "hash", UserRole.RESEARCHER);
        ReflectionTestUtils.setField(researcher, "id", 3L);
        StudyMembershipSummaryView summary = new StudyMembershipSummaryView(
                1L, "Estudo A", StudyStatus.EXECUTION, StudyRole.RESEARCHER, true);
        when(authService.login("paula@test.local", "secret"))
                .thenReturn(new AuthService.AuthenticatedUser(new JwtToken("jwt-tok", 3600L), researcher));
        when(authContextService.resolveForUser(researcher))
                .thenReturn(new AuthContextService.AuthContextSnapshot(
                        researcher, true, false, List.of(summary)));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"paula@test.local\",\"password\":\"secret\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("jwt-tok"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(false))
                .andExpect(jsonPath("$.memberships[0].studyId").value(1))
                .andExpect(jsonPath("$.memberships[0].role").value("RESEARCHER"))
                .andExpect(jsonPath("$.memberships[0].responsible").value(true));
    }
}
