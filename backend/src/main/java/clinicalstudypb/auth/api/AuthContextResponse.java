package clinicalstudypb.auth.api;

import clinicalstudypb.auth.application.AuthContextService;
import clinicalstudypb.users.api.UserResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * Contexto atual de identidade e vínculos por estudo retornado por {@code GET /api/me/context}
 * (RF31, T36.3).
 *
 * @param user dados públicos atuais da conta autenticada
 * @param hasResearcherAccess {@code true} quando a conta pode operar em modo pesquisador
 * @param hasParticipantAccess {@code true} quando a conta pode operar em modo participante
 * @param memberships vínculos da conta por estudo, ordenados por {@code studyId} crescente
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@Schema(name = "AuthContext")
public record AuthContextResponse(
        UserResponse user,
        boolean hasResearcherAccess,
        boolean hasParticipantAccess,
        List<StudyMembershipSummaryResponse> memberships) {

    /**
     * Converte o retrato do serviço para o DTO HTTP contratual.
     *
     * @param snapshot contexto resolvido a partir do banco
     * @return resposta HTTP do contexto autenticado
     */
    public static AuthContextResponse from(AuthContextService.AuthContextSnapshot snapshot) {
        return new AuthContextResponse(
                UserResponse.from(snapshot.user()),
                snapshot.hasResearcherAccess(),
                snapshot.hasParticipantAccess(),
                snapshot.memberships().stream()
                        .map(StudyMembershipSummaryResponse::from)
                        .toList());
    }
}
