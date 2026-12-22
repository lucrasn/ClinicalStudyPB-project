package clinicalstudypb.patients.application;

import clinicalstudypb.candidates.application.CandidateInvitationService;
import clinicalstudypb.candidates.domain.CandidateActivationInvite;
import clinicalstudypb.participants.domain.ParticipantStatus;
import clinicalstudypb.patients.domain.InvalidPatientFilterException;
import clinicalstudypb.patients.domain.PatientAccountStatus;
import clinicalstudypb.patients.domain.PatientAccountView;
import clinicalstudypb.patients.domain.PatientConflictException;
import clinicalstudypb.patients.domain.PatientStudySummary;
import clinicalstudypb.patients.infrastructure.PatientQueryRepository;
import clinicalstudypb.patients.infrastructure.PatientQueryRepository.PatientAccountRow;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.users.application.UserService;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordena a consulta, desativação segura e arquivamento lógico de contas {@code PARTICIPANT}
 * pelo coordenador (Backlog 2.2, 2.3 e 2.4 — T32.2).
 *
 * @author Lucas N. de Araújo
 * @since 2026-11-30
 * @version 0.0.1
 */
@Service
public class PatientService {

    private static final int MAX_SEARCH_LENGTH = 120;

    private final PatientQueryRepository queryRepository;
    private final UserService userService;
    private final CandidateInvitationService invitationService;
    private final Clock clock;

    /**
     * Recebe as dependências de leitura em lote, bloqueio de conta, convites e relógio UTC.
     *
     * @param queryRepository consultas consolidadas de pacientes e resumos por estudo
     * @param userService serviço público de usuários para bloqueio pessimista e persistência
     * @param invitationService serviço de convites de ativação
     * @param clock relógio UTC de referência temporal
     */
    public PatientService(PatientQueryRepository queryRepository,
                          UserService userService,
                          CandidateInvitationService invitationService,
                          @Qualifier("patientClock") Clock clock) {
        this.queryRepository = queryRepository;
        this.userService = userService;
        this.invitationService = invitationService;
        this.clock = clock;
    }

    /**
     * Lista exclusivamente contas {@code PARTICIPANT} com situação derivada e histórico completo
     * de candidaturas/participações por estudo.
     *
     * @param statusFilter filtro opcional pela situação derivada da conta
     * @param search busca textual parcial (case-insensitive) opcional por nome ou e-mail
     * @return contas encontradas ordenadas por nome (case-insensitive) e {@code userId} crescente
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<PatientAccountView> list(PatientAccountStatus statusFilter, String search) {
        String normalizedSearch = normalizeSearch(search);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<PatientAccountRow> accounts = queryRepository.findParticipantAccounts(normalizedSearch);
        if (accounts.isEmpty()) {
            return List.of();
        }
        List<PatientAccountRow> filtered = statusFilter == null
                ? accounts
                : accounts.stream()
                        .filter(row -> deriveStatus(row, now) == statusFilter)
                        .toList();
        if (filtered.isEmpty()) {
            return List.of();
        }
        Map<Long, List<PatientStudySummary>> studiesByUser = queryRepository.findStudySummariesByUserIds(
                filtered.stream().map(PatientAccountRow::userId).toList());
        return filtered.stream()
                .map(row -> toView(row, now, studiesByUser.getOrDefault(row.userId(), List.of())))
                .toList();
    }

    /**
     * Desativa com segurança uma conta {@code PARTICIPANT} sob bloqueio pessimista, bloqueando
     * quando houver participação {@code ACTIVE} em qualquer estudo e invalidando convites pendentes.
     *
     * @param userId identificador da conta do paciente
     * @return conta atualizada em situação {@code DEACTIVATED} com histórico preservado
     */
    @Transactional
    public PatientAccountView deactivate(Long userId) {
        User user = lockParticipant(userId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        PatientAccountStatus currentStatus = deriveStatus(
                user.isActive(), user.isActivationPending(), user.getArchivedAt(), unusedInviteExpiresAt(userId), now);
        if (currentStatus == PatientAccountStatus.DEACTIVATED) {
            throw new PatientConflictException(
                    PatientConflictException.PATIENT_ALREADY_DEACTIVATED,
                    "A conta do paciente já está desativada.");
        }
        if (queryRepository.hasActiveParticipation(userId)) {
            throw new PatientConflictException(
                    PatientConflictException.PATIENT_HAS_ACTIVE_PARTICIPATION,
                    "O paciente possui participação ativa em ao menos um estudo. "
                            + "Registre a retirada via RF16 antes de desativar a conta.");
        }
        user.deactivate();
        userService.saveAndFlush(user);
        invitationService.invalidate(userId);
        List<PatientStudySummary> studies = queryRepository
                .findStudySummariesByUserIds(List.of(userId))
                .getOrDefault(userId, List.of());
        return new PatientAccountView(
                user.getId(),
                user.getName(),
                user.getEmail(),
                PatientAccountStatus.DEACTIVATED,
                false,
                false,
                null,
                null,
                studies);
    }

    /**
     * Arquiva logicamente ({@code archivedAt}) uma conta {@code PARTICIPANT} em estado
     * {@code EXPIRED} sem apagar candidaturas nem histórico, invalidando o convite pendente.
     *
     * @param userId identificador da conta do paciente
     * @return conta atualizada em situação {@code ARCHIVED}
     */
    @Transactional
    public PatientAccountView archiveExpired(Long userId) {
        User user = lockParticipant(userId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        PatientAccountStatus currentStatus = deriveStatus(
                user.isActive(), user.isActivationPending(), user.getArchivedAt(), unusedInviteExpiresAt(userId), now);
        if (currentStatus != PatientAccountStatus.EXPIRED) {
            throw new PatientConflictException(
                    PatientConflictException.PATIENT_NOT_EXPIRED,
                    "Apenas contas nunca ativadas com convite expirado podem ser arquivadas.");
        }
        user.archiveExpired(now);
        userService.saveAndFlush(user);
        invitationService.invalidate(userId);
        List<PatientStudySummary> studies = queryRepository
                .findStudySummariesByUserIds(List.of(userId))
                .getOrDefault(userId, List.of());
        return new PatientAccountView(
                user.getId(),
                user.getName(),
                user.getEmail(),
                PatientAccountStatus.ARCHIVED,
                hasActiveParticipation(studies),
                false,
                null,
                user.getArchivedAt(),
                studies);
    }

    private User lockParticipant(Long userId) {
        User user = userService.findLockedById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Paciente não encontrado: " + userId));
        if (user.getRole() != UserRole.PARTICIPANT) {
            if (!queryRepository.hasCandidateOrParticipation(userId)) {
                throw new ResourceNotFoundException("Paciente não encontrado: " + userId);
            }
            throw new PatientConflictException(
                    PatientConflictException.STAFF_ACCOUNT_MANAGED_IN_USERS,
                    "Contas da equipe ou com vínculo de pesquisador devem ser gerenciadas pelo administrador "
                            + "em /api/users.");
        }
        if (queryRepository.hasResearcherMembership(userId)) {
            throw new PatientConflictException(
                    PatientConflictException.STAFF_ACCOUNT_MANAGED_IN_USERS,
                    "Contas da equipe ou com vínculo de pesquisador devem ser gerenciadas pelo administrador "
                            + "em /api/users.");
        }
        return user;
    }

    private Instant unusedInviteExpiresAt(Long userId) {
        return invitationService.find(userId)
                .filter(invite -> invite.getUsedAt() == null)
                .map(CandidateActivationInvite::getExpiresAt)
                .orElse(null);
    }

    private static String normalizeSearch(String search) {
        if (search == null) {
            return null;
        }
        String trimmed = search.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_SEARCH_LENGTH) {
            throw new InvalidPatientFilterException(
                    InvalidPatientFilterException.INVALID_PATIENT_SEARCH,
                    "O parâmetro de busca deve ter até 120 caracteres.");
        }
        return trimmed;
    }

    private static PatientAccountView toView(PatientAccountRow row,
                                             Instant now,
                                             List<PatientStudySummary> studies) {
        PatientAccountStatus status = deriveStatus(row, now);
        Instant activationExpiresAt = (status == PatientAccountStatus.PENDING_ACTIVATION
                || status == PatientAccountStatus.EXPIRED)
                ? row.unusedInviteExpiresAt()
                : null;
        Instant archivedAt = status == PatientAccountStatus.ARCHIVED ? row.archivedAt() : null;
        return new PatientAccountView(
                row.userId(),
                row.name(),
                row.email(),
                status,
                hasActiveParticipation(studies),
                row.staffAccount(),
                activationExpiresAt,
                archivedAt,
                studies);
    }

    private static PatientAccountStatus deriveStatus(PatientAccountRow row, Instant now) {
        return deriveStatus(row.active(), row.activationPending(), row.archivedAt(),
                row.unusedInviteExpiresAt(), now);
    }

    private static PatientAccountStatus deriveStatus(boolean active,
                                                     boolean activationPending,
                                                     Instant archivedAt,
                                                     Instant unusedInviteExpiresAt,
                                                     Instant now) {
        if (archivedAt != null) {
            return PatientAccountStatus.ARCHIVED;
        }
        if (activationPending) {
            return unusedInviteExpiresAt != null && unusedInviteExpiresAt.isAfter(now)
                    ? PatientAccountStatus.PENDING_ACTIVATION
                    : PatientAccountStatus.EXPIRED;
        }
        return active ? PatientAccountStatus.ACTIVE : PatientAccountStatus.DEACTIVATED;
    }

    private static boolean hasActiveParticipation(List<PatientStudySummary> studies) {
        return studies.stream().anyMatch(summary -> summary.participationStatus() == ParticipantStatus.ACTIVE);
    }
}
