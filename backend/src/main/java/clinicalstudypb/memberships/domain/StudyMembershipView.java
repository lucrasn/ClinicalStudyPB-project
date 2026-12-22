package clinicalstudypb.memberships.domain;

import clinicalstudypb.users.domain.UserRole;
import java.time.Instant;

/**
 * Projeção de leitura de um vínculo contextual por estudo com os dados públicos da conta (RF31).
 *
 * @param studyId identificador do estudo
 * @param userId identificador da conta vinculada
 * @param name nome da conta vinculada
 * @param email e-mail da conta vinculada
 * @param accountRole perfil base armazenado em {@code users.role}
 * @param active indica se a conta está ativa
 * @param role papel contextual da conta neste estudo
 * @param responsible indica se o usuário é o pesquisador responsável atual do estudo
 * @param createdAt instante de criação do vínculo em UTC
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
public record StudyMembershipView(
        Long studyId,
        Long userId,
        String name,
        String email,
        UserRole accountRole,
        boolean active,
        StudyRole role,
        boolean responsible,
        Instant createdAt) {
}
