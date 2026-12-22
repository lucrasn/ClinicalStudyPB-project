package clinicalstudypb.memberships;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import clinicalstudypb.memberships.application.StudyAccessService;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.memberships.infrastructure.StudyMembershipQueryRepository;
import clinicalstudypb.memberships.infrastructure.StudyMembershipRepository;
import clinicalstudypb.shared.CurrentActor;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.users.domain.UserRole;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

/**
 * Verifica regras unitárias de autorização contextual por estudo em {@link StudyAccessService}
 * (RF31, T36.3).
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@ExtendWith(MockitoExtension.class)
class StudyAccessServiceTest {

    @Mock
    private CurrentActor currentActor;

    @Mock
    private StudyMembershipRepository membershipRepository;

    @Mock
    private StudyMembershipQueryRepository queryRepository;

    private StudyAccessService access;

    @BeforeEach
    void setUp() {
        access = new StudyAccessService(currentActor, membershipRepository, queryRepository);
    }

    @Test
    void researcherAndParticipantAccessFlagsRespectBaseRoleAndContextualMemberships() {
        when(currentActor.role()).thenReturn(UserRole.ADMINISTRATOR);
        assertFalse(access.hasResearcherAccess());
        assertFalse(access.hasParticipantAccess());
        assertFalse(access.canAccessResearchEndpoints());
        assertFalse(access.isCoordinator());

        when(currentActor.role()).thenReturn(UserRole.COORDINATOR);
        assertFalse(access.hasResearcherAccess());
        assertFalse(access.hasParticipantAccess());
        assertTrue(access.canAccessResearchEndpoints());
        assertTrue(access.isCoordinator());

        when(currentActor.role()).thenReturn(UserRole.RESEARCHER);
        when(currentActor.userId()).thenReturn(3L);
        when(membershipRepository.existsByUserIdAndRole(3L, StudyRole.PARTICIPANT)).thenReturn(false);
        assertTrue(access.hasResearcherAccess());
        assertFalse(access.hasParticipantAccess());
        assertTrue(access.canAccessResearchEndpoints());

        when(membershipRepository.existsByUserIdAndRole(3L, StudyRole.PARTICIPANT)).thenReturn(true);
        assertTrue(access.hasParticipantAccess());

        when(currentActor.role()).thenReturn(UserRole.PARTICIPANT);
        when(currentActor.userId()).thenReturn(9L);
        when(membershipRepository.existsByUserIdAndRole(9L, StudyRole.RESEARCHER)).thenReturn(false);
        assertFalse(access.hasResearcherAccess());
        assertTrue(access.hasParticipantAccess());
        assertFalse(access.canAccessResearchEndpoints());

        when(membershipRepository.existsByUserIdAndRole(9L, StudyRole.RESEARCHER)).thenReturn(true);
        assertTrue(access.hasResearcherAccess());
        assertTrue(access.canAccessResearchEndpoints());
    }

    @Test
    void canReadStudyAndRequireCanReadStudyRespect404Before403Precedence() {
        when(currentActor.role()).thenReturn(UserRole.COORDINATOR);
        assertTrue(access.canReadStudy(10L));
        assertDoesNotThrow(() -> access.requireCanReadStudy(999L));

        when(currentActor.role()).thenReturn(UserRole.ADMINISTRATOR);
        assertFalse(access.canReadStudy(999L));
        assertThrows(AccessDeniedException.class, () -> access.requireCanReadStudy(999L));

        when(currentActor.role()).thenReturn(UserRole.PARTICIPANT);
        when(currentActor.userId()).thenReturn(8L);
        when(membershipRepository.existsByUserIdAndRole(8L, StudyRole.RESEARCHER)).thenReturn(false);
        assertFalse(access.canReadStudy(999L));
        assertThrows(AccessDeniedException.class, () -> access.requireCanReadStudy(999L));

        when(currentActor.role()).thenReturn(UserRole.RESEARCHER);
        when(currentActor.userId()).thenReturn(3L);
        when(queryRepository.studyExists(999L)).thenReturn(false);
        assertTrue(access.canReadStudy(999L));
        assertTrue(access.canReadStudy(null));
        assertThrows(ResourceNotFoundException.class, () -> access.requireCanReadStudy(999L));

        when(queryRepository.studyExists(10L)).thenReturn(true);
        when(queryRepository.isResearcherInStudy(3L, 10L)).thenReturn(true);
        assertTrue(access.canReadStudy(10L));
        assertDoesNotThrow(() -> access.requireCanReadStudy(10L));

        when(queryRepository.studyExists(20L)).thenReturn(true);
        when(queryRepository.isResearcherInStudy(3L, 20L)).thenReturn(false);
        assertFalse(access.canReadStudy(20L));
        assertThrows(AccessDeniedException.class, () -> access.requireCanReadStudy(20L));
    }

    @Test
    void canListMembershipsManageProtocolAndResearcherStudyIdsFollowContextualRules() {
        when(currentActor.role()).thenReturn(UserRole.ADMINISTRATOR);
        assertTrue(access.canListMemberships(10L));
        assertFalse(access.canManageStudyProtocol(10L));
        assertEquals(List.of(), access.researcherStudyIds());

        when(currentActor.role()).thenReturn(UserRole.COORDINATOR);
        assertTrue(access.canListMemberships(10L));
        assertFalse(access.canManageStudyProtocol(10L));
        assertEquals(List.of(), access.researcherStudyIds());

        when(currentActor.role()).thenReturn(UserRole.PARTICIPANT);
        when(currentActor.userId()).thenReturn(9L);
        when(membershipRepository.existsByUserIdAndRole(9L, StudyRole.RESEARCHER)).thenReturn(true);
        when(queryRepository.studyExists(10L)).thenReturn(true);
        when(queryRepository.isResearcherInStudy(9L, 10L)).thenReturn(true);
        when(queryRepository.isResponsibleResearcherInStudy(9L, 10L)).thenReturn(true);
        when(queryRepository.findResearcherStudyIds(9L)).thenReturn(List.of(10L, 15L));

        assertTrue(access.canListMemberships(10L));
        assertTrue(access.canManageStudyProtocol(10L));
        assertFalse(access.canManageStudyProtocol(null));
        assertEquals(List.of(10L, 15L), access.researcherStudyIds());
    }
}
