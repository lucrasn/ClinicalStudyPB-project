package clinicalstudypb.patients;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import clinicalstudypb.candidates.application.CandidateInvitationService;
import clinicalstudypb.candidates.domain.CandidateActivationInvite;
import clinicalstudypb.candidates.domain.CandidateStatus;
import clinicalstudypb.participants.domain.ParticipantStatus;
import clinicalstudypb.patients.api.PatientAccountResponse;
import clinicalstudypb.patients.application.PatientService;
import clinicalstudypb.patients.domain.InvalidPatientFilterException;
import clinicalstudypb.patients.domain.PatientAccountStatus;
import clinicalstudypb.patients.domain.PatientAccountView;
import clinicalstudypb.patients.domain.PatientConflictException;
import clinicalstudypb.patients.domain.PatientStudySummary;
import clinicalstudypb.patients.infrastructure.PatientQueryRepository;
import clinicalstudypb.patients.infrastructure.PatientQueryRepository.PatientAccountRow;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.studies.domain.StudyStatus;
import clinicalstudypb.users.application.UserService;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Verifica regras unitárias de derivação de estado, filtragem, desativação segura e arquivamento
 * lógico em {@link PatientService} (Backlog 2.2–2.4, T32.2), ampliados com casos de borda de
 * filtros, convites utilizados/ausentes e conflitos sem persistência (T32.3).
 *
 * @author Lucas N. de Araújo
 * @since 2026-11-30
 * @version 0.0.1
 */
@ExtendWith(MockitoExtension.class)
class PatientServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-30T18:00:00.123456789Z");
    private static final Instant STORED_NOW = Instant.parse("2026-11-30T18:00:00.123456Z");

    @Mock
    private PatientQueryRepository queryRepository;
    @Mock
    private UserService userService;
    @Mock
    private CandidateInvitationService invitationService;

    private PatientService service;

    @BeforeEach
    void setUp() {
        service = new PatientService(queryRepository, userService, invitationService,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void listDerivesAllFiveStatusesFiltersAndValidatesSearchLength() {
        assertThrows(InvalidPatientFilterException.class, () -> service.list(null, "a".repeat(121)));
        verifyNoInteractions(queryRepository);

        PatientAccountRow active = new PatientAccountRow(1L, "Ana", "ana@t.local", true, false, null, null, false);
        PatientAccountRow pending = new PatientAccountRow(2L, "Bruno", "bruno@t.local", false, true, null,
                STORED_NOW.plusSeconds(3600), false);
        PatientAccountRow expired = new PatientAccountRow(3L, "Carla", "carla@t.local", false, true, null,
                STORED_NOW, false);
        PatientAccountRow archived = new PatientAccountRow(4L, "Davi", "davi@t.local", false, true,
                STORED_NOW.minusSeconds(60), null, false);
        PatientAccountRow deactivated = new PatientAccountRow(
                5L, "Eva", "eva@t.local", false, false, null, null, false);

        when(queryRepository.findParticipantAccounts(null))
                .thenReturn(List.of(active, pending, expired, archived, deactivated));
        PatientStudySummary activeStudy = new PatientStudySummary(
                10L, "Estudo", StudyStatus.EXECUTION, 100L, CandidateStatus.INCLUDED, 50L, ParticipantStatus.ACTIVE);
        when(queryRepository.findStudySummariesByUserIds(List.of(1L, 2L, 3L, 4L, 5L)))
                .thenReturn(Map.of(1L, List.of(activeStudy)));

        List<PatientAccountView> all = service.list(null, "   ");
        assertEquals(List.of(
                PatientAccountStatus.ACTIVE,
                PatientAccountStatus.PENDING_ACTIVATION,
                PatientAccountStatus.EXPIRED,
                PatientAccountStatus.ARCHIVED,
                PatientAccountStatus.DEACTIVATED),
                all.stream().map(PatientAccountView::accountStatus).toList());
        assertTrue(all.get(0).hasActiveParticipation());
        assertNull(all.get(0).activationExpiresAt());
        assertEquals(STORED_NOW.plusSeconds(3600), all.get(1).activationExpiresAt());
        assertEquals(STORED_NOW, all.get(2).activationExpiresAt());
        assertEquals(STORED_NOW.minusSeconds(60), all.get(3).archivedAt());
        assertNull(all.get(3).activationExpiresAt());
        assertNull(all.get(4).archivedAt());

        when(queryRepository.findStudySummariesByUserIds(List.of(3L))).thenReturn(Map.of());
        List<PatientAccountView> onlyExpired = service.list(PatientAccountStatus.EXPIRED, null);
        assertEquals(1, onlyExpired.size());
        assertEquals(3L, onlyExpired.get(0).userId());

        assertTrue(service.list(PatientAccountStatus.ACTIVE, "termo-vazio").isEmpty());
    }

    @Test
    void deactivateRejectsStaffUnknownAlreadyDeactivatedAndActiveParticipation() {
        User staff = new User("Coord", "coord@t.local", "hash", UserRole.COORDINATOR);
        ReflectionTestUtils.setField(staff, "id", 1L);
        when(userService.findLockedById(1L)).thenReturn(Optional.of(staff));
        assertThrows(ResourceNotFoundException.class, () -> service.deactivate(1L));

        when(userService.findLockedById(99L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.deactivate(99L));

        User alreadyDeactivated = participant(2L, false, false, null);
        when(userService.findLockedById(2L)).thenReturn(Optional.of(alreadyDeactivated));
        when(invitationService.find(2L)).thenReturn(Optional.empty());
        PatientConflictException already = assertThrows(PatientConflictException.class, () -> service.deactivate(2L));
        assertEquals(PatientConflictException.PATIENT_ALREADY_DEACTIVATED, already.getCode());

        User activeWithStudy = participant(3L, true, false, null);
        when(userService.findLockedById(3L)).thenReturn(Optional.of(activeWithStudy));
        when(invitationService.find(3L)).thenReturn(Optional.empty());
        when(queryRepository.hasActiveParticipation(3L)).thenReturn(true);
        PatientConflictException hasActive = assertThrows(PatientConflictException.class,
                () -> service.deactivate(3L));
        assertEquals(PatientConflictException.PATIENT_HAS_ACTIVE_PARTICIPATION, hasActive.getCode());
        verify(userService, never()).saveAndFlush(any());
    }

    @Test
    void deactivateClearsArchivedAtInvalidatesInviteAndReturnsDeactivatedView() {
        User archived = participant(4L, false, true, STORED_NOW.minusSeconds(120));
        when(userService.findLockedById(4L)).thenReturn(Optional.of(archived));
        when(invitationService.find(4L)).thenReturn(Optional.empty());
        when(queryRepository.hasActiveParticipation(4L)).thenReturn(false);
        when(userService.saveAndFlush(archived)).thenReturn(archived);
        when(queryRepository.findStudySummariesByUserIds(List.of(4L))).thenReturn(Map.of());

        PatientAccountView result = service.deactivate(4L);

        assertEquals(PatientAccountStatus.DEACTIVATED, result.accountStatus());
        assertFalse(archived.isActive());
        assertFalse(archived.isActivationPending());
        assertNull(archived.getArchivedAt());
        assertNull(result.archivedAt());
        verify(userService).saveAndFlush(archived);
        verify(invitationService).invalidate(4L);
    }

    @Test
    void archiveExpiredAcceptsOnlyExpiredAndRejectsOtherStatuses() {
        User pendingValid = participant(5L, false, true, null);
        when(userService.findLockedById(5L)).thenReturn(Optional.of(pendingValid));
        when(invitationService.find(5L)).thenReturn(Optional.of(
                new CandidateActivationInvite(5L, "h", STORED_NOW.minusSeconds(60), STORED_NOW.plusSeconds(60))));
        PatientConflictException notExpired = assertThrows(PatientConflictException.class,
                () -> service.archiveExpired(5L));
        assertEquals(PatientConflictException.PATIENT_NOT_EXPIRED, notExpired.getCode());

        User expired = participant(6L, false, true, null);
        when(userService.findLockedById(6L)).thenReturn(Optional.of(expired));
        when(invitationService.find(6L)).thenReturn(Optional.of(
                new CandidateActivationInvite(6L, "h", STORED_NOW.minusSeconds(120), STORED_NOW)));
        when(userService.saveAndFlush(expired)).thenReturn(expired);
        when(queryRepository.findStudySummariesByUserIds(List.of(6L))).thenReturn(Map.of());

        PatientAccountView archived = service.archiveExpired(6L);

        assertEquals(PatientAccountStatus.ARCHIVED, archived.accountStatus());
        assertEquals(STORED_NOW, archived.archivedAt());
        assertEquals(STORED_NOW, expired.getArchivedAt());
        assertFalse(expired.isActive());
        assertTrue(expired.isActivationPending());
        verify(invitationService).invalidate(6L);

        PatientAccountView nullStudies = new PatientAccountView(
                6L, "Ana", "ana@t.local", PatientAccountStatus.ARCHIVED, false, false, null, STORED_NOW, null);
        assertTrue(nullStudies.studies().isEmpty());
        assertTrue(new PatientAccountResponse(
                6L, "Ana", "ana@t.local", PatientAccountStatus.ARCHIVED, false, false, null, STORED_NOW, null)
                .studies().isEmpty());
    }

    @Test
    void listReturnsEmptyWithoutLoadingStudiesWhenStatusFilterMatchesNoAccount() {
        PatientAccountRow active = new PatientAccountRow(1L, "Ana", "ana@t.local", true, false, null, null, false);
        when(queryRepository.findParticipantAccounts(null)).thenReturn(List.of(active));

        assertTrue(service.list(PatientAccountStatus.DEACTIVATED, null).isEmpty());
        assertTrue(service.list(PatientAccountStatus.ARCHIVED, "").isEmpty());

        verify(queryRepository, never()).findStudySummariesByUserIds(any());
    }

    @Test
    void listStripsSearchAndAcceptsExactly120CharactersBeforeQuerying() {
        String maxSearch = "b".repeat(120);
        when(queryRepository.findParticipantAccounts("Ana Souza")).thenReturn(List.of());
        when(queryRepository.findParticipantAccounts(maxSearch)).thenReturn(List.of());

        assertTrue(service.list(null, "  Ana Souza\t").isEmpty());
        assertTrue(service.list(null, "  " + maxSearch + "  ").isEmpty());

        verify(queryRepository).findParticipantAccounts("Ana Souza");
        verify(queryRepository).findParticipantAccounts(maxSearch);
        InvalidPatientFilterException tooLong = assertThrows(InvalidPatientFilterException.class,
                () -> service.list(PatientAccountStatus.ACTIVE, maxSearch + "c"));
        assertEquals(InvalidPatientFilterException.INVALID_PATIENT_SEARCH, tooLong.getCode());
    }

    @Test
    void listTreatsPendingAccountWithoutInviteAsExpiredAndArchivedFlagOverridesOtherFields() {
        PatientAccountRow pendingWithoutInvite = new PatientAccountRow(
                7L, "Gil", "gil@t.local", false, true, null, null, false);
        PatientAccountRow archivedWithStaleInvite = new PatientAccountRow(
                8L, "Iris", "iris@t.local", false, true, STORED_NOW.minusSeconds(30),
                STORED_NOW.plusSeconds(60), false);
        when(queryRepository.findParticipantAccounts(null))
                .thenReturn(List.of(pendingWithoutInvite, archivedWithStaleInvite));
        when(queryRepository.findStudySummariesByUserIds(List.of(7L, 8L))).thenReturn(Map.of());

        List<PatientAccountView> all = service.list(null, null);

        assertEquals(PatientAccountStatus.EXPIRED, all.get(0).accountStatus());
        assertNull(all.get(0).activationExpiresAt());
        assertTrue(all.get(0).studies().isEmpty());
        assertEquals(PatientAccountStatus.ARCHIVED, all.get(1).accountStatus());
        assertNull(all.get(1).activationExpiresAt());
        assertEquals(STORED_NOW.minusSeconds(30), all.get(1).archivedAt());
    }

    @Test
    void deactivatePendingAccountInvalidatesInviteAndPreservesStudyHistory() {
        User pending = participant(9L, false, true, null);
        when(userService.findLockedById(9L)).thenReturn(Optional.of(pending));
        when(invitationService.find(9L)).thenReturn(Optional.of(
                new CandidateActivationInvite(9L, "h", STORED_NOW.minusSeconds(60), STORED_NOW.plusSeconds(3600))));
        when(queryRepository.hasActiveParticipation(9L)).thenReturn(false);
        PatientStudySummary history = new PatientStudySummary(
                10L, "Estudo", StudyStatus.RECRUITMENT, 90L, CandidateStatus.INVITED, null, null);
        when(queryRepository.findStudySummariesByUserIds(List.of(9L))).thenReturn(Map.of(9L, List.of(history)));

        PatientAccountView result = service.deactivate(9L);

        assertEquals(PatientAccountStatus.DEACTIVATED, result.accountStatus());
        assertFalse(result.hasActiveParticipation());
        assertNull(result.activationExpiresAt());
        assertEquals(List.of(history), result.studies());
        assertFalse(pending.isActive());
        assertFalse(pending.isActivationPending());
        verify(userService).saveAndFlush(pending);
        verify(invitationService).invalidate(9L);
    }

    @Test
    void archiveExpiredRejectsActiveDeactivatedArchivedAndStaffWithoutPersisting() {
        User active = participant(11L, true, false, null);
        User deactivated = participant(12L, false, false, null);
        User archived = participant(13L, false, true, STORED_NOW.minusSeconds(10));
        when(userService.findLockedById(11L)).thenReturn(Optional.of(active));
        when(userService.findLockedById(12L)).thenReturn(Optional.of(deactivated));
        when(userService.findLockedById(13L)).thenReturn(Optional.of(archived));

        for (Long id : List.of(11L, 12L, 13L)) {
            PatientConflictException conflict = assertThrows(PatientConflictException.class,
                    () -> service.archiveExpired(id));
            assertEquals(PatientConflictException.PATIENT_NOT_EXPIRED, conflict.getCode());
        }

        User researcher = new User("Pesq", "pesq@t.local", "hash", UserRole.RESEARCHER);
        ReflectionTestUtils.setField(researcher, "id", 14L);
        when(userService.findLockedById(14L)).thenReturn(Optional.of(researcher));
        assertThrows(ResourceNotFoundException.class, () -> service.archiveExpired(14L));
        when(userService.findLockedById(15L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.archiveExpired(15L));

        verify(userService, never()).saveAndFlush(any());
        verify(invitationService, never()).invalidate(any());
        assertNull(active.getArchivedAt());
        assertNull(deactivated.getArchivedAt());
    }

    @Test
    void archiveExpiredIgnoresAlreadyUsedInviteAndReportsActiveParticipationFromHistory() {
        User pendingWithUsedInvite = participant(16L, false, true, null);
        CandidateActivationInvite usedInvite = new CandidateActivationInvite(
                16L, "h", STORED_NOW.minusSeconds(60), STORED_NOW.plusSeconds(3600));
        usedInvite.markUsed(STORED_NOW.minusSeconds(30));
        when(userService.findLockedById(16L)).thenReturn(Optional.of(pendingWithUsedInvite));
        when(invitationService.find(16L)).thenReturn(Optional.of(usedInvite));
        when(userService.saveAndFlush(pendingWithUsedInvite)).thenReturn(pendingWithUsedInvite);
        PatientStudySummary activeStudy = new PatientStudySummary(
                10L, "Estudo", StudyStatus.EXECUTION, 160L, CandidateStatus.INCLUDED, 61L, ParticipantStatus.ACTIVE);
        when(queryRepository.findStudySummariesByUserIds(List.of(16L)))
                .thenReturn(Map.of(16L, List.of(activeStudy)));

        PatientAccountView result = service.archiveExpired(16L);

        assertEquals(PatientAccountStatus.ARCHIVED, result.accountStatus());
        assertEquals(STORED_NOW, result.archivedAt());
        assertTrue(result.hasActiveParticipation());
        assertEquals(List.of(activeStudy), result.studies());
        verify(invitationService).invalidate(16L);
    }

    @Test
    void deactivateAndArchiveRejectHybridStaffAccountsWithConflict() {
        User hybridResearcher = new User("Paula Pesq", "paula@t.local", "hash", UserRole.RESEARCHER);
        ReflectionTestUtils.setField(hybridResearcher, "id", 20L);
        when(userService.findLockedById(20L)).thenReturn(Optional.of(hybridResearcher));
        when(queryRepository.hasCandidateOrParticipation(20L)).thenReturn(true);

        PatientConflictException researcherDeactivate = assertThrows(PatientConflictException.class,
                () -> service.deactivate(20L));
        PatientConflictException researcherArchive = assertThrows(PatientConflictException.class,
                () -> service.archiveExpired(20L));
        assertEquals(PatientConflictException.STAFF_ACCOUNT_MANAGED_IN_USERS, researcherDeactivate.getCode());
        assertEquals(PatientConflictException.STAFF_ACCOUNT_MANAGED_IN_USERS, researcherArchive.getCode());

        User hybridParticipant = participant(21L, true, false, null);
        when(userService.findLockedById(21L)).thenReturn(Optional.of(hybridParticipant));
        when(queryRepository.hasResearcherMembership(21L)).thenReturn(true);

        PatientConflictException participantDeactivate = assertThrows(PatientConflictException.class,
                () -> service.deactivate(21L));
        PatientConflictException participantArchive = assertThrows(PatientConflictException.class,
                () -> service.archiveExpired(21L));
        assertEquals(PatientConflictException.STAFF_ACCOUNT_MANAGED_IN_USERS, participantDeactivate.getCode());
        assertEquals(PatientConflictException.STAFF_ACCOUNT_MANAGED_IN_USERS, participantArchive.getCode());
        verify(userService, never()).saveAndFlush(any());
    }

    private static User participant(Long id, boolean active, boolean activationPending, Instant archivedAt) {
        User user = User.invitedParticipant("Paciente " + id, "p" + id + "@test.local", "hash");
        ReflectionTestUtils.setField(user, "id", id);
        ReflectionTestUtils.setField(user, "active", active);
        ReflectionTestUtils.setField(user, "activationPending", activationPending);
        ReflectionTestUtils.setField(user, "archivedAt", archivedAt);
        return user;
    }
}
