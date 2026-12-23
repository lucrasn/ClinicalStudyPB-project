package clinicalstudypb.auth.api;

import clinicalstudypb.users.api.UserResponse;
import java.util.List;

/** Resposta de autenticação com o token, os dados públicos do usuário e seu contexto por estudo (RF31).
 *
 * @param accessToken token JWT para chamadas protegidas
 * @param tokenType tipo de token, Bearer
 * @param expiresIn validade em segundos
 * @param user dados públicos da conta
 * @param hasResearcherAccess {@code true} quando a conta pode atuar em modo pesquisador
 * @param hasParticipantAccess {@code true} quando a conta pode atuar em modo participante
 * @param memberships vínculos contextuais da conta por estudo, ordenados por {@code studyId}
 * @author Lívia
 * @author João Roberto
 * @since 2026-10-23
 * @version 0.0.2
 */
public record LoginResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        UserResponse user,
        boolean hasResearcherAccess,
        boolean hasParticipantAccess,
        List<StudyMembershipSummaryResponse> memberships
) {
}
