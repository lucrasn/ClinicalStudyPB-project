package clinicalstudypb.memberships.api;

import clinicalstudypb.memberships.domain.StudyRole;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * Pedido HTTP para conceder vínculo de pesquisador em um estudo (RF31).
 *
 * @param userId identificador da conta ativa elegível ({@code RESEARCHER} ou {@code PARTICIPANT})
 * @param role papel solicitado no estudo (somente {@code RESEARCHER} é aceito nesta rota)
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Schema(name = "StudyMembershipCreateRequest")
public record StudyMembershipCreateRequest(
        @NotNull @Positive Long userId,
        @NotNull StudyRole role) {
}
