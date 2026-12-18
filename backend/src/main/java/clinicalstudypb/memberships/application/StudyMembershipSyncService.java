package clinicalstudypb.memberships.application;

import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.memberships.infrastructure.StudyMembershipQueryRepository;
import clinicalstudypb.memberships.infrastructure.StudyMembershipRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fornece consultas e sincronização atômica da tabela {@code study_memberships} para outros módulos
 * sem criar dependências circulares (RF31).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Service
public class StudyMembershipSyncService {

    private final StudyMembershipRepository membershipRepository;
    private final StudyMembershipQueryRepository queryRepository;
    private final Clock clock;

    /**
     * Recebe os repositórios internos do módulo de vínculos e o relógio UTC.
     *
     * @param membershipRepository repositório JPA de vínculos por estudo
     * @param queryRepository repositório JDBC para inserções idempotentes e checagens em lote
     * @param clock relógio UTC de referência temporal
     */
    public StudyMembershipSyncService(StudyMembershipRepository membershipRepository,
                                      StudyMembershipQueryRepository queryRepository,
                                      @Qualifier("membershipClock") Clock clock) {
        this.membershipRepository = membershipRepository;
        this.queryRepository = queryRepository;
        this.clock = clock;
    }

    /**
     * Garante de forma idempotente o vínculo {@code RESEARCHER} do usuário no estudo informado.
     *
     * @param studyId identificador do estudo
     * @param userId identificador do pesquisador
     * @param actorUserId autor autenticado da operação
     */
    @Transactional
    public void ensureResearcherMembership(Long studyId, Long userId, Long actorUserId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        queryRepository.insertIfAbsent(studyId, userId, StudyRole.RESEARCHER, now, actorUserId);
    }

    /**
     * Garante de forma idempotente o vínculo {@code PARTICIPANT} do usuário no estudo informado.
     *
     * @param studyId identificador do estudo
     * @param userId identificador do candidato/participante
     * @param actorUserId autor autenticado da operação
     */
    @Transactional
    public void ensureParticipantMembership(Long studyId, Long userId, Long actorUserId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        queryRepository.insertIfAbsent(studyId, userId, StudyRole.PARTICIPANT, now, actorUserId);
    }

    /**
     * Remove o vínculo {@code PARTICIPANT} no estudo ao cancelar candidatura antes da inclusão.
     *
     * @param studyId identificador do estudo
     * @param userId identificador da conta da candidatura cancelada
     */
    @Transactional
    public void removeParticipantMembership(Long studyId, Long userId) {
        membershipRepository.deleteByStudyIdAndUserIdAndRole(studyId, userId, StudyRole.PARTICIPANT);
        membershipRepository.flush();
    }

    /**
     * Verifica se a conta possui vínculo com o papel específico no estudo informado.
     *
     * @param userId identificador do usuário
     * @param studyId identificador do estudo
     * @param role papel contextual esperado
     * @return {@code true} quando o vínculo existe com o papel indicado
     */
    @Transactional(readOnly = true)
    public boolean existsByUserIdAndStudyIdAndRole(Long userId, Long studyId, StudyRole role) {
        return membershipRepository.existsByUserIdAndStudyIdAndRole(userId, studyId, role);
    }

    /**
     * Verifica se a conta possui ao menos um vínculo com o papel informado em qualquer estudo.
     *
     * @param userId identificador do usuário
     * @param role papel contextual procurado
     * @return {@code true} quando existe ao menos um vínculo com esse papel
     */
    @Transactional(readOnly = true)
    public boolean existsByUserIdAndRole(Long userId, StudyRole role) {
        return membershipRepository.existsByUserIdAndRole(userId, role);
    }

    /**
     * Verifica se a conta possui qualquer vínculo registrado em {@code study_memberships}.
     *
     * @param userId identificador do usuário
     * @return {@code true} quando há ao menos um vínculo
     */
    @Transactional(readOnly = true)
    public boolean existsByUserId(Long userId) {
        return membershipRepository.existsByUserId(userId);
    }

    /**
     * Verifica se a conta possui ao menos uma participação {@code ACTIVE} em qualquer estudo.
     *
     * @param userId identificador do usuário
     * @return {@code true} quando existe participação ativa bloqueando desativação
     */
    @Transactional(readOnly = true)
    public boolean hasActiveParticipation(Long userId) {
        return queryRepository.hasActiveParticipation(userId);
    }
}
