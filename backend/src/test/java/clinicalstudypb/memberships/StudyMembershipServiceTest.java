package clinicalstudypb.memberships;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import clinicalstudypb.memberships.application.StudyMembershipAccess;
import clinicalstudypb.memberships.application.StudyMembershipService;
import clinicalstudypb.memberships.application.StudyMembershipSyncService;
import clinicalstudypb.memberships.domain.StudyMembership;
import clinicalstudypb.memberships.domain.StudyMembershipConflictException;
import clinicalstudypb.memberships.domain.StudyMembershipView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.memberships.infrastructure.StudyMembershipQueryRepository;
import clinicalstudypb.memberships.infrastructure.StudyMembershipRepository;
import clinicalstudypb.shared.CurrentActor;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.studies.application.StudyService;
import clinicalstudypb.studies.domain.Study;
import clinicalstudypb.users.application.UserService;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Verifica regras unitárias de vínculos por estudo, sincronização e acesso contextual (RF31, T36.2).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@ExtendWith(MockitoExtension.class)
class StudyMembershipServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-18T12:00:00.123456789Z");
    private static final Instant TRUNCATED_NOW = Instant.parse("2026-12-18T12:00:00.123456Z");

    @Mock
    private StudyMembershipRepository membershipRepository;

    @Mock
    private StudyMembershipQueryRepository queryRepository;

    @Mock
    private StudyService studyService;

    @Mock
    private UserService userService;

    @Mock
    private CurrentActor currentActor;

    private StudyMembershipService service;
    private StudyMembershipSyncService syncService;
    private StudyMembershipAccess access;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new StudyMembershipService(
                membershipRepository, queryRepository, studyService, userService, currentActor, clock);
        syncService = new StudyMembershipSyncService(membershipRepository, queryRepository, clock);
        access = new StudyMembershipAccess(currentActor, syncService);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listAllowsAdminCoordinatorResponsibleAndCoResearcherAndDeniesUnrelatedUser() {
        Study study = study(10L, 3L);
        StudyMembershipView row = new StudyMembershipView(
                10L, 3L, "Paula", "paula@t.local", UserRole.RESEARCHER, true,
                StudyRole.RESEARCHER, true, TRUNCATED_NOW);
        when(studyService.getStudy(10L)).thenReturn(study);
        when(queryRepository.findByStudy(10L, null)).thenReturn(List.of(row));

        when(currentActor.role()).thenReturn(UserRole.ADMINISTRATOR);
        assertEquals(List.of(row), service.list(10L, null));

        when(currentActor.role()).thenReturn(UserRole.COORDINATOR);
        assertEquals(List.of(row), service.list(10L, null));

        when(currentActor.role()).thenReturn(UserRole.RESEARCHER);
        when(currentActor.userId()).thenReturn(3L);
        assertEquals(List.of(row), service.list(10L, null));

        when(currentActor.role()).thenReturn(UserRole.PARTICIPANT);
        when(currentActor.userId()).thenReturn(9L);
        when(membershipRepository.existsByUserIdAndStudyIdAndRole(9L, 10L, StudyRole.RESEARCHER))
                .thenReturn(true);
        assertEquals(List.of(row), service.list(10L, null));

        when(currentActor.userId()).thenReturn(15L);
        when(membershipRepository.existsByUserIdAndStudyIdAndRole(15L, 10L, StudyRole.RESEARCHER))
                .thenReturn(false);
        assertThrows(AccessDeniedException.class, () -> service.list(10L, null));
    }

    @Test
    void grantResearcherValidatesEligibilityActiveStatusAndConflicts() {
        Study study = study(10L, 3L);
        when(studyService.lockForCandidateOperations(10L)).thenReturn(study);

        when(userService.findLockedById(99L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class,
                () -> service.grantResearcher(10L, 99L, StudyRole.RESEARCHER));

        User participant = user(9L, UserRole.PARTICIPANT, true, false, null);
        when(userService.findLockedById(9L)).thenReturn(Optional.of(participant));
        StudyMembershipConflictException participantRole = assertThrows(StudyMembershipConflictException.class,
                () -> service.grantResearcher(10L, 9L, StudyRole.PARTICIPANT));
        assertEquals(StudyMembershipConflictException.ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP,
                participantRole.getCode());

        User admin = user(1L, UserRole.ADMINISTRATOR, true, false, null);
        User coord = user(2L, UserRole.COORDINATOR, true, false, null);
        when(userService.findLockedById(1L)).thenReturn(Optional.of(admin));
        when(userService.findLockedById(2L)).thenReturn(Optional.of(coord));
        assertEquals(StudyMembershipConflictException.ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP,
                assertThrows(StudyMembershipConflictException.class,
                        () -> service.grantResearcher(10L, 1L, StudyRole.RESEARCHER)).getCode());
        assertEquals(StudyMembershipConflictException.ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP,
                assertThrows(StudyMembershipConflictException.class,
                        () -> service.grantResearcher(10L, 2L, StudyRole.RESEARCHER)).getCode());

        User inactive = user(4L, UserRole.RESEARCHER, false, false, null);
        User pending = user(5L, UserRole.PARTICIPANT, true, true, null);
        User archived = user(6L, UserRole.PARTICIPANT, false, true, TRUNCATED_NOW);
        when(userService.findLockedById(4L)).thenReturn(Optional.of(inactive));
        when(userService.findLockedById(5L)).thenReturn(Optional.of(pending));
        when(userService.findLockedById(6L)).thenReturn(Optional.of(archived));
        for (Long id : List.of(4L, 5L, 6L)) {
            assertEquals(StudyMembershipConflictException.USER_NOT_ACTIVE,
                    assertThrows(StudyMembershipConflictException.class,
                            () -> service.grantResearcher(10L, id, StudyRole.RESEARCHER)).getCode());
        }

        User responsible = user(3L, UserRole.RESEARCHER, true, false, null);
        when(userService.findLockedById(3L)).thenReturn(Optional.of(responsible));
        assertEquals(StudyMembershipConflictException.STUDY_MEMBERSHIP_CONFLICT,
                assertThrows(StudyMembershipConflictException.class,
                        () -> service.grantResearcher(10L, 3L, StudyRole.RESEARCHER)).getCode());

        when(membershipRepository.existsByUserIdAndStudyId(9L, 10L)).thenReturn(true);
        assertEquals(StudyMembershipConflictException.STUDY_MEMBERSHIP_CONFLICT,
                assertThrows(StudyMembershipConflictException.class,
                        () -> service.grantResearcher(10L, 9L, StudyRole.RESEARCHER)).getCode());
    }

    @Test
    void grantResearcherPersistsAndTranslatesUniqueConstraintRace() {
        Study study = study(10L, 3L);
        User participant = user(9L, UserRole.PARTICIPANT, true, false, null);
        when(studyService.lockForCandidateOperations(10L)).thenReturn(study);
        when(userService.findLockedById(9L)).thenReturn(Optional.of(participant));
        when(membershipRepository.existsByUserIdAndStudyId(9L, 10L)).thenReturn(false);
        when(currentActor.userId()).thenReturn(1L);
        when(membershipRepository.saveAndFlush(any(StudyMembership.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        StudyMembershipView created = service.grantResearcher(10L, 9L, StudyRole.RESEARCHER);
        assertEquals(10L, created.studyId());
        assertEquals(9L, created.userId());
        assertEquals(UserRole.PARTICIPANT, created.accountRole());
        assertEquals(StudyRole.RESEARCHER, created.role());
        assertFalse(created.responsible());
        assertEquals(TRUNCATED_NOW, created.createdAt());

        ConstraintViolationException hibernateViolation = new ConstraintViolationException(
                "duplicate", new SQLException("duplicate"), "uq_study_memberships_user_study");
        when(membershipRepository.saveAndFlush(any(StudyMembership.class)))
                .thenThrow(new DataIntegrityViolationException("conflict", hibernateViolation));
        StudyMembershipConflictException translated = assertThrows(StudyMembershipConflictException.class,
                () -> service.grantResearcher(10L, 9L, StudyRole.RESEARCHER));
        assertEquals(StudyMembershipConflictException.STUDY_MEMBERSHIP_CONFLICT, translated.getCode());

        when(membershipRepository.saveAndFlush(any(StudyMembership.class)))
                .thenThrow(new DataIntegrityViolationException("other error"));
        assertThrows(DataIntegrityViolationException.class,
                () -> service.grantResearcher(10L, 9L, StudyRole.RESEARCHER));
    }

    @Test
    void revokeResearcherProtectsResponsibleAndParticipantMemberships() {
        Study study = study(10L, 3L);
        when(studyService.lockForCandidateOperations(10L)).thenReturn(study);

        assertEquals(StudyMembershipConflictException.CANNOT_REMOVE_STUDY_RESPONSIBLE,
                assertThrows(StudyMembershipConflictException.class,
                        () -> service.revokeResearcher(10L, 3L)).getCode());

        when(membershipRepository.findByUserIdAndStudyId(99L, 10L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.revokeResearcher(10L, 99L));

        StudyMembership participantMembership = new StudyMembership(
                10L, 8L, StudyRole.PARTICIPANT, TRUNCATED_NOW, 2L);
        when(membershipRepository.findByUserIdAndStudyId(8L, 10L))
                .thenReturn(Optional.of(participantMembership));
        assertEquals(StudyMembershipConflictException.PARTICIPANT_MEMBERSHIP_MANAGED_BY_STUDY_FLOW,
                assertThrows(StudyMembershipConflictException.class,
                        () -> service.revokeResearcher(10L, 8L)).getCode());
        verify(membershipRepository, never()).delete(any());

        StudyMembership coResearcher = new StudyMembership(
                10L, 9L, StudyRole.RESEARCHER, TRUNCATED_NOW, 1L);
        assertNull(coResearcher.getId());
        assertEquals(10L, coResearcher.getStudyId());
        assertEquals(9L, coResearcher.getUserId());
        assertEquals(1L, coResearcher.getCreatedByUserId());
        when(membershipRepository.findByUserIdAndStudyId(9L, 10L)).thenReturn(Optional.of(coResearcher));

        service.revokeResearcher(10L, 9L);
        verify(membershipRepository).delete(coResearcher);
        verify(membershipRepository).flush();
    }

    @Test
    void syncServiceAndAccessDelegateAndCurrentActorReadsRole() {
        syncService.ensureResearcherMembership(10L, 3L, 1L);
        verify(queryRepository).insertIfAbsent(10L, 3L, StudyRole.RESEARCHER, TRUNCATED_NOW, 1L);

        syncService.ensureParticipantMembership(10L, 9L, 2L);
        verify(queryRepository).insertIfAbsent(10L, 9L, StudyRole.PARTICIPANT, TRUNCATED_NOW, 2L);

        syncService.removeParticipantMembership(10L, 9L);
        verify(membershipRepository).deleteByStudyIdAndUserIdAndRole(10L, 9L, StudyRole.PARTICIPANT);
        verify(membershipRepository).flush();

        when(membershipRepository.existsByUserIdAndStudyIdAndRole(3L, 10L, StudyRole.RESEARCHER)).thenReturn(true);
        when(membershipRepository.existsByUserIdAndRole(9L, StudyRole.RESEARCHER)).thenReturn(true);
        when(membershipRepository.existsByUserId(9L)).thenReturn(true);
        when(queryRepository.hasActiveParticipation(9L)).thenReturn(true);
        assertTrue(syncService.existsByUserIdAndStudyIdAndRole(3L, 10L, StudyRole.RESEARCHER));
        assertTrue(syncService.existsByUserIdAndRole(9L, StudyRole.RESEARCHER));
        assertTrue(syncService.existsByUserId(9L));
        assertTrue(syncService.hasActiveParticipation(9L));

        when(currentActor.role()).thenReturn(UserRole.ADMINISTRATOR);
        assertTrue(access.canAccessStudyMemberships());
        when(currentActor.role()).thenReturn(UserRole.COORDINATOR);
        assertTrue(access.canAccessStudyMemberships());
        when(currentActor.role()).thenReturn(UserRole.RESEARCHER);
        assertTrue(access.canAccessStudyMemberships());
        when(currentActor.role()).thenReturn(UserRole.PARTICIPANT);
        when(currentActor.userId()).thenReturn(9L);
        assertTrue(access.canAccessStudyMemberships());
        when(currentActor.userId()).thenReturn(15L);
        when(membershipRepository.existsByUserIdAndRole(15L, StudyRole.RESEARCHER)).thenReturn(false);
        assertFalse(access.canAccessStudyMemberships());

        CurrentActor realActor = new CurrentActor();
        assertThrows(AccessDeniedException.class, realActor::role);
        Jwt jwt = Jwt.withTokenValue("tok")
                .header("alg", "HS256")
                .claim("userId", 7L)
                .claim("role", "RESEARCHER")
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        assertEquals(UserRole.RESEARCHER, realActor.role());

        Jwt badRoleJwt = Jwt.withTokenValue("tok2")
                .header("alg", "HS256")
                .claim("userId", 7L)
                .claim("role", "UNKNOWN")
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(badRoleJwt));
        assertThrows(AccessDeniedException.class, realActor::role);
    }

    private Study study(Long id, Long responsibleUserId) {
        Study result = new Study("Estudo", "Objetivo", responsibleUserId,
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 20);
        ReflectionTestUtils.setField(result, "id", id);
        return result;
    }

    private User user(Long id, UserRole role, boolean active, boolean activationPending, Instant archivedAt) {
        User result = new User("Pessoa " + id, "u" + id + "@t.local", "hash", role);
        ReflectionTestUtils.setField(result, "id", id);
        ReflectionTestUtils.setField(result, "active", active);
        ReflectionTestUtils.setField(result, "activationPending", activationPending);
        ReflectionTestUtils.setField(result, "archivedAt", archivedAt);
        return result;
    }
}
