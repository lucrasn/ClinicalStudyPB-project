package clinicalstudypb.memberships.application;

import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.memberships.infrastructure.StudyMembershipQueryRepository;
import clinicalstudypb.memberships.infrastructure.StudyMembershipRepository;
import clinicalstudypb.shared.CurrentActor;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.users.domain.UserRole;
import java.util.List;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Centraliza a autorização contextual por estudo com base em {@code study_memberships} (RF31, T36.3).
 *
 * <p>Avalia permissões diretamente no banco em cada requisição, garantindo revogação imediata sem
 * exigir novo login nem armazenar vínculos estáticos no JWT.</p>
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@Component("studyAccess")
public class StudyAccessService {

    private final CurrentActor currentActor;
    private final StudyMembershipRepository membershipRepository;
    private final StudyMembershipQueryRepository queryRepository;

    /**
     * Recebe o ator autenticado e as consultas de vínculos por estudo.
     *
     * @param currentActor identificador e perfil base do JWT
     * @param membershipRepository repositório JPA de vínculos por estudo
     * @param queryRepository consultas JDBC de existência de estudo e vínculos
     */
    public StudyAccessService(CurrentActor currentActor,
                              StudyMembershipRepository membershipRepository,
                              StudyMembershipQueryRepository queryRepository) {
        this.currentActor = currentActor;
        this.membershipRepository = membershipRepository;
        this.queryRepository = queryRepository;
    }

    /**
     * Indica se a conta autenticada possui acesso de pesquisa ({@code users.role=RESEARCHER} ou ao
     * menos um vínculo {@code RESEARCHER} em {@code study_memberships}).
     *
     * @return {@code true} quando a conta pode operar em modo pesquisador
     */
    @Transactional(readOnly = true)
    public boolean hasResearcherAccess() {
        UserRole role = currentActor.role();
        if (role == UserRole.ADMINISTRATOR || role == UserRole.COORDINATOR) {
            return false;
        }
        return role == UserRole.RESEARCHER
                || membershipRepository.existsByUserIdAndRole(currentActor.userId(), StudyRole.RESEARCHER);
    }

    /**
     * Indica se a conta autenticada possui acesso de participante ({@code users.role=PARTICIPANT} ou
     * ao menos um vínculo {@code PARTICIPANT} em {@code study_memberships}).
     *
     * @return {@code true} quando a conta pode consumir rotas {@code /api/me/*}
     */
    @Transactional(readOnly = true)
    public boolean hasParticipantAccess() {
        UserRole role = currentActor.role();
        if (role == UserRole.ADMINISTRATOR || role == UserRole.COORDINATOR) {
            return false;
        }
        return role == UserRole.PARTICIPANT
                || membershipRepository.existsByUserIdAndRole(currentActor.userId(), StudyRole.PARTICIPANT);
    }

    /**
     * Indica se a conta autenticada pode entrar em rotas de leitura de pesquisa ({@code COORDINATOR}
     * ou conta com {@link #hasResearcherAccess()}).
     *
     * @return {@code true} quando a conta pode consultar estudos ou monitoramento
     */
    @Transactional(readOnly = true)
    public boolean canAccessResearchEndpoints() {
        return isCoordinator() || hasResearcherAccess();
    }

    /**
     * Indica se a conta autenticada possui perfil base {@code COORDINATOR}.
     *
     * @return {@code true} para coordenador global
     */
    public boolean isCoordinator() {
        return currentActor.role() == UserRole.COORDINATOR;
    }

    /**
     * Avalia permissão de leitura para um estudo específico em {@code @PreAuthorize}.
     *
     * <p>Contas sem acesso de pesquisa ({@code ADMINISTRATOR} e {@code PARTICIPANT} puro) recebem
     * {@code false} (HTTP 403) imediatamente. Para {@code COORDINATOR} ou conta com acesso de
     * pesquisa, estudos inexistentes seguem até o serviço para responder HTTP 404 antes de 403.</p>
     *
     * @param studyId identificador do estudo
     * @return {@code true} quando a requisição pode prosseguir
     */
    @Transactional(readOnly = true)
    public boolean canReadStudy(Long studyId) {
        if (isCoordinator()) {
            return true;
        }
        if (!hasResearcherAccess()) {
            return false;
        }
        if (studyId == null || !queryRepository.studyExists(studyId)) {
            return true;
        }
        return queryRepository.isResearcherInStudy(currentActor.userId(), studyId);
    }

    /**
     * Exige permissão de leitura no estudo informado a partir de serviços de aplicação, respeitando
     * a precedência 404 antes de 403 para contas com acesso de pesquisa.
     *
     * @param studyId identificador do estudo
     */
    @Transactional(readOnly = true)
    public void requireCanReadStudy(Long studyId) {
        if (isCoordinator()) {
            return;
        }
        if (!hasResearcherAccess()) {
            throw new AccessDeniedException("Perfil sem permissão para consultar este estudo.");
        }
        if (!queryRepository.studyExists(studyId)) {
            throw new ResourceNotFoundException("Estudo não encontrado: " + studyId);
        }
        if (!queryRepository.isResearcherInStudy(currentActor.userId(), studyId)) {
            throw new AccessDeniedException("Somente pesquisadores vinculados podem consultar este estudo.");
        }
    }

    /**
     * Avalia se a conta autenticada pode gerenciar o protocolo do estudo informado (responsável
     * atual pelo estudo com acesso de pesquisa).
     *
     * @param studyId identificador do estudo
     * @return {@code true} quando a conta é a pesquisadora responsável atual
     */
    @Transactional(readOnly = true)
    public boolean canManageStudyProtocol(Long studyId) {
        if (!hasResearcherAccess() || studyId == null) {
            return false;
        }
        return queryRepository.isResponsibleResearcherInStudy(currentActor.userId(), studyId);
    }

    /**
     * Avalia permissão de leitura em {@code GET /api/studies/{studyId}/memberships}:
     * {@code ADMINISTRATOR}, {@code COORDINATOR} ou pesquisador vinculado ao estudo.
     *
     * @param studyId identificador do estudo
     * @return {@code true} quando a requisição pode prosseguir
     */
    @Transactional(readOnly = true)
    public boolean canListMemberships(Long studyId) {
        UserRole role = currentActor.role();
        if (role == UserRole.ADMINISTRATOR || role == UserRole.COORDINATOR) {
            return true;
        }
        return canReadStudy(studyId);
    }

    /**
     * Retorna os identificadores ordenados dos estudos em que a conta autenticada atua como
     * {@code RESEARCHER}.
     *
     * @return lista ordenada de {@code studyId}, ou lista vazia quando não há vínculos
     */
    @Transactional(readOnly = true)
    public List<Long> researcherStudyIds() {
        if (!hasResearcherAccess()) {
            return List.of();
        }
        return queryRepository.findResearcherStudyIds(currentActor.userId());
    }
}
