package clinicalstudypb.memberships.application;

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
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordena consulta, concessão e revogação de vínculos contextuais por estudo (RF31, T36.2).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Service
public class StudyMembershipService {

    private static final String MEMBERSHIP_UNIQUE_CONSTRAINT = "uq_study_memberships_user_study";

    private final StudyMembershipRepository membershipRepository;
    private final StudyMembershipQueryRepository queryRepository;
    private final StudyService studyService;
    private final UserService userService;
    private final CurrentActor currentActor;
    private final Clock clock;

    /**
     * Recebe persistência própria e os serviços públicos de estudos e usuários.
     *
     * @param membershipRepository repositório JPA de vínculos
     * @param queryRepository consultas ordenadas de vínculos
     * @param studyService consulta e bloqueio público de estudos
     * @param userService consulta e bloqueio público de usuários
     * @param currentActor ator autenticado na requisição
     * @param clock relógio UTC de referência temporal
     */
    public StudyMembershipService(StudyMembershipRepository membershipRepository,
                                  StudyMembershipQueryRepository queryRepository,
                                  StudyService studyService,
                                  UserService userService,
                                  CurrentActor currentActor,
                                  @Qualifier("membershipClock") Clock clock) {
        this.membershipRepository = membershipRepository;
        this.queryRepository = queryRepository;
        this.studyService = studyService;
        this.userService = userService;
        this.currentActor = currentActor;
        this.clock = clock;
    }

    /**
     * Lista os vínculos registrados para o estudo, exigindo perfil {@code ADMINISTRATOR},
     * {@code COORDINATOR} ou vínculo {@code RESEARCHER} no estudo solicitado.
     *
     * @param studyId identificador do estudo
     * @param role filtro opcional pelo papel contextual
     * @return vínculos ordenados por papel, responsabilidade e {@code userId}
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<StudyMembershipView> list(Long studyId, StudyRole role) {
        Study study = studyService.getStudy(studyId);
        UserRole actorRole = currentActor.role();
        if (actorRole != UserRole.ADMINISTRATOR && actorRole != UserRole.COORDINATOR) {
            Long actorUserId = currentActor.userId();
            boolean researcherInStudy = study.getResponsibleUserId().equals(actorUserId)
                    || membershipRepository.existsByUserIdAndStudyIdAndRole(
                            actorUserId, studyId, StudyRole.RESEARCHER);
            if (!researcherInStudy) {
                throw new AccessDeniedException("Somente pesquisadores vinculados podem consultar este estudo.");
            }
        }
        return queryRepository.findByStudy(studyId, role);
    }

    /**
     * Concede vínculo {@code RESEARCHER} no estudo a uma conta ativa {@code RESEARCHER} ou
     * {@code PARTICIPANT}, sob bloqueio na ordem {@code study -> user}.
     *
     * @param studyId identificador do estudo
     * @param userId identificador da conta alvo
     * @param role papel solicitado (somente {@code RESEARCHER} é aceito)
     * @return vínculo persistido com os dados públicos da conta
     */
    @Transactional
    public StudyMembershipView grantResearcher(Long studyId, Long userId, StudyRole role) {
        Study study = studyService.lockForCandidateOperations(studyId);
        User user = userService.findLockedById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Usuário não encontrado: " + userId));
        if (role != StudyRole.RESEARCHER) {
            throw new StudyMembershipConflictException(
                    StudyMembershipConflictException.ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP,
                    "Apenas vínculos RESEARCHER podem ser criados nesta rota.");
        }
        if (user.getRole() == UserRole.ADMINISTRATOR || user.getRole() == UserRole.COORDINATOR) {
            throw new StudyMembershipConflictException(
                    StudyMembershipConflictException.ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP,
                    "Contas ADMINISTRATOR e COORDINATOR não podem receber vínculos de estudo.");
        }
        if (!user.isActive() || user.isActivationPending() || user.isArchived()) {
            throw new StudyMembershipConflictException(
                    StudyMembershipConflictException.USER_NOT_ACTIVE,
                    "A conta precisa estar ativa e sem pendência de ativação para receber vínculo.");
        }
        if (study.getResponsibleUserId().equals(userId)
                || membershipRepository.existsByUserIdAndStudyId(userId, studyId)) {
            throw new StudyMembershipConflictException(
                    StudyMembershipConflictException.STUDY_MEMBERSHIP_CONFLICT,
                    "A conta já possui vínculo registrado neste estudo.");
        }
        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        StudyMembership saved = persistWithConflictTranslation(
                new StudyMembership(studyId, userId, StudyRole.RESEARCHER, createdAt, currentActor.userId()));
        return new StudyMembershipView(
                studyId,
                user.getId(),
                user.getName(),
                user.getEmail(),
                user.getRole(),
                user.isActive(),
                saved.getRole(),
                false,
                saved.getCreatedAt());
    }

    /**
     * Remove um vínculo {@code RESEARCHER} não responsável do estudo, preservando a conta e
     * eventuais vínculos em outros estudos.
     *
     * @param studyId identificador do estudo
     * @param userId identificador da conta cujo vínculo será removido
     */
    @Transactional
    public void revokeResearcher(Long studyId, Long userId) {
        Study study = studyService.lockForCandidateOperations(studyId);
        if (study.getResponsibleUserId().equals(userId)) {
            throw new StudyMembershipConflictException(
                    StudyMembershipConflictException.CANNOT_REMOVE_STUDY_RESPONSIBLE,
                    "Não é possível remover o vínculo do pesquisador responsável atual do estudo.");
        }
        StudyMembership membership = membershipRepository.findByUserIdAndStudyId(userId, studyId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Vínculo não encontrado para o usuário " + userId + " no estudo " + studyId + "."));
        if (membership.getRole() == StudyRole.PARTICIPANT) {
            throw new StudyMembershipConflictException(
                    StudyMembershipConflictException.PARTICIPANT_MEMBERSHIP_MANAGED_BY_STUDY_FLOW,
                    "Vínculos PARTICIPANT são gerenciados exclusivamente pelos fluxos do estudo.");
        }
        membershipRepository.delete(membership);
        membershipRepository.flush();
    }

    private StudyMembership persistWithConflictTranslation(StudyMembership membership) {
        try {
            return membershipRepository.saveAndFlush(membership);
        } catch (DataIntegrityViolationException exception) {
            if (isMembershipConflict(exception)) {
                throw new StudyMembershipConflictException(
                        StudyMembershipConflictException.STUDY_MEMBERSHIP_CONFLICT,
                        "A conta já possui vínculo registrado neste estudo.");
            }
            throw exception;
        }
    }

    private boolean isMembershipConflict(DataIntegrityViolationException exception) {
        Throwable cause = exception;
        while (cause != null) {
            if (cause instanceof ConstraintViolationException violation
                    && MEMBERSHIP_UNIQUE_CONSTRAINT.equalsIgnoreCase(violation.getConstraintName())) {
                return true;
            }
            String message = cause.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains(MEMBERSHIP_UNIQUE_CONSTRAINT)) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }
}
