package clinicalstudypb.memberships.api;

import clinicalstudypb.memberships.domain.StudyMembershipView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.users.domain.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * Representação JSON de um vínculo contextual por estudo (RF31).
 *
 * @param studyId identificador do estudo
 * @param userId identificador da conta vinculada
 * @param name nome da conta vinculada
 * @param email e-mail da conta vinculada
 * @param accountRole perfil base armazenado em {@code users.role}
 * @param active indica se a conta está ativa
 * @param role papel contextual da conta no estudo
 * @param responsible indica se a conta é o pesquisador responsável atual do estudo
 * @param createdAt instante de criação do vínculo em UTC
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Schema(name = "StudyMembership", requiredProperties = {
    "studyId", "userId", "name", "email", "accountRole", "active", "role", "responsible", "createdAt"
})
public record StudyMembershipResponse(
        Long studyId,
        Long userId,
        String name,
        String email,
        UserRole accountRole,
        boolean active,
        StudyRole role,
        boolean responsible,
        Instant createdAt) {

    /**
     * Converte a projeção de domínio para o payload HTTP definido no contrato OpenAPI.
     *
     * @param view projeção de leitura do vínculo
     * @return resposta serializável em JSON
     */
    public static StudyMembershipResponse from(StudyMembershipView view) {
        return new StudyMembershipResponse(
                view.studyId(),
                view.userId(),
                view.name(),
                view.email(),
                view.accountRole(),
                view.active(),
                view.role(),
                view.responsible(),
                view.createdAt());
    }
}
