package clinicalstudypb.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import clinicalstudypb.auth.application.AuthContextService;
import clinicalstudypb.memberships.domain.StudyMembershipSummaryView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.memberships.infrastructure.StudyMembershipQueryRepository;
import clinicalstudypb.shared.CurrentActor;
import clinicalstudypb.studies.domain.StudyStatus;
import clinicalstudypb.users.application.UserService;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Verifica a resolução do contexto de identidade e vínculos por estudo em {@link AuthContextService}
 * (RF31, T36.3).
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@ExtendWith(MockitoExtension.class)
class AuthContextServiceTest {

    @Mock
    private CurrentActor currentActor;

    @Mock
    private UserService userService;

    @Mock
    private StudyMembershipQueryRepository queryRepository;

    private AuthContextService service;

    @BeforeEach
    void setUp() {
        service = new AuthContextService(currentActor, userService, queryRepository);
    }

    @Test
    void adminAndCoordinatorReceiveEmptyMembershipsAndFalseContextualFlags() {
        User admin = user(1L, UserRole.ADMINISTRATOR);
        User coordinator = user(2L, UserRole.COORDINATOR);

        AuthContextService.AuthContextSnapshot adminContext = service.resolveForUser(admin);
        assertFalse(adminContext.hasResearcherAccess());
        assertFalse(adminContext.hasParticipantAccess());
        assertEquals(List.of(), adminContext.memberships());

        AuthContextService.AuthContextSnapshot coordContext = service.resolveForUser(coordinator);
        assertFalse(coordContext.hasResearcherAccess());
        assertFalse(coordContext.hasParticipantAccess());
        assertEquals(List.of(), coordContext.memberships());
        verifyNoInteractions(queryRepository);
    }

    @Test
    void pureAndHybridResearcherAndParticipantAccountsDeriveFlagsFromRoleAndMemberships() {
        User pureResearcher = user(3L, UserRole.RESEARCHER);
        when(queryRepository.findAccountSummaries(3L)).thenReturn(List.of());
        AuthContextService.AuthContextSnapshot pureResearcherCtx = service.resolveForUser(pureResearcher);
        assertTrue(pureResearcherCtx.hasResearcherAccess());
        assertFalse(pureResearcherCtx.hasParticipantAccess());
        assertEquals(List.of(), pureResearcherCtx.memberships());

        StudyMembershipSummaryView asResearcher = new StudyMembershipSummaryView(
                1L, "Estudo A", StudyStatus.EXECUTION, StudyRole.RESEARCHER, true);
        StudyMembershipSummaryView asParticipant = new StudyMembershipSummaryView(
                2L, "Estudo B", StudyStatus.RECRUITMENT, StudyRole.PARTICIPANT, false);
        when(queryRepository.findAccountSummaries(3L)).thenReturn(List.of(asResearcher, asParticipant));
        when(currentActor.userId()).thenReturn(3L);
        when(userService.getUser(3L)).thenReturn(pureResearcher);

        AuthContextService.AuthContextSnapshot hybridResearcherCtx = service.currentContext();
        assertTrue(hybridResearcherCtx.hasResearcherAccess());
        assertTrue(hybridResearcherCtx.hasParticipantAccess());
        assertEquals(List.of(asResearcher, asParticipant), hybridResearcherCtx.memberships());

        User pureParticipant = user(9L, UserRole.PARTICIPANT);
        when(queryRepository.findAccountSummaries(9L)).thenReturn(List.of());
        AuthContextService.AuthContextSnapshot pureParticipantCtx = service.resolveForUser(pureParticipant);
        assertFalse(pureParticipantCtx.hasResearcherAccess());
        assertTrue(pureParticipantCtx.hasParticipantAccess());

        StudyMembershipSummaryView coResearcher = new StudyMembershipSummaryView(
                1L, "Estudo A", StudyStatus.PLANNING, StudyRole.RESEARCHER, false);
        when(queryRepository.findAccountSummaries(9L)).thenReturn(List.of(coResearcher, asParticipant));
        AuthContextService.AuthContextSnapshot hybridParticipantCtx = service.resolveForUser(pureParticipant);
        assertTrue(hybridParticipantCtx.hasResearcherAccess());
        assertTrue(hybridParticipantCtx.hasParticipantAccess());
        assertEquals(2, hybridParticipantCtx.memberships().size());
    }

    private User user(Long id, UserRole role) {
        User created = new User("Pessoa " + id, "u" + id + "@test.local", "hash", role);
        ReflectionTestUtils.setField(created, "id", id);
        return created;
    }
}
