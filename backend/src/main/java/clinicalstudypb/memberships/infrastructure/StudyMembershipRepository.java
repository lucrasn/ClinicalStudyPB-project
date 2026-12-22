package clinicalstudypb.memberships.infrastructure;

import clinicalstudypb.memberships.domain.StudyMembership;
import clinicalstudypb.memberships.domain.StudyRole;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Acessa vínculos contextuais por estudo na tabela {@code study_memberships} via JPA (RF31).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
public interface StudyMembershipRepository extends JpaRepository<StudyMembership, Long> {

    /**
     * Localiza o vínculo único entre um usuário e um estudo.
     *
     * @param userId identificador do usuário
     * @param studyId identificador do estudo
     * @return vínculo encontrado ou vazio
     */
    Optional<StudyMembership> findByUserIdAndStudyId(Long userId, Long studyId);

    /**
     * Verifica se a conta possui qualquer vínculo no estudo informado.
     *
     * @param userId identificador do usuário
     * @param studyId identificador do estudo
     * @return {@code true} se houver vínculo como pesquisador ou participante
     */
    boolean existsByUserIdAndStudyId(Long userId, Long studyId);

    /**
     * Verifica se a conta possui vínculo com o papel específico no estudo informado.
     *
     * @param userId identificador do usuário
     * @param studyId identificador do estudo
     * @param role papel contextual esperado
     * @return {@code true} quando o vínculo existe com o papel indicado
     */
    boolean existsByUserIdAndStudyIdAndRole(Long userId, Long studyId, StudyRole role);

    /**
     * Verifica se a conta possui ao menos um vínculo com o papel indicado em qualquer estudo.
     *
     * @param userId identificador do usuário
     * @param role papel contextual procurado
     * @return {@code true} quando existe ao menos um vínculo com esse papel
     */
    boolean existsByUserIdAndRole(Long userId, StudyRole role);

    /**
     * Verifica se a conta possui qualquer vínculo em {@code study_memberships}.
     *
     * @param userId identificador do usuário
     * @return {@code true} quando existe ao menos um vínculo
     */
    boolean existsByUserId(Long userId);

    /**
     * Remove o vínculo do usuário no estudo apenas quando o papel coincide com o informado.
     *
     * @param studyId identificador do estudo
     * @param userId identificador do usuário
     * @param role papel esperado para remoção
     * @return quantidade de linhas removidas
     */
    long deleteByStudyIdAndUserIdAndRole(Long studyId, Long userId, StudyRole role);
}
