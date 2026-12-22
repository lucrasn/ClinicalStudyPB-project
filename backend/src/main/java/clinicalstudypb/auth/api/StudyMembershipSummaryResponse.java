package clinicalstudypb.auth.api;

import clinicalstudypb.memberships.domain.StudyMembershipSummaryView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.studies.domain.StudyStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Resumo público de um vínculo da conta autenticada em um estudo (RF31, T36.3).
 *
 * @param studyId identificador do estudo
 * @param studyTitle título do estudo
 * @param studyStatus estado atual do estudo
 * @param role papel contextual da conta no estudo
 * @param responsible {@code true} apenas quando {@code role = RESEARCHER} e a conta é a responsável
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@Schema(name = "StudyMembershipSummary")
public record StudyMembershipSummaryResponse(
        Long studyId,
        String studyTitle,
        StudyStatus studyStatus,
        StudyRole role,
        boolean responsible) {

    /**
     * Converte a projeção de domínio para o DTO HTTP contratual.
     *
     * @param view vínculo resumido lido do banco
     * @return representação HTTP do vínculo
     */
    public static StudyMembershipSummaryResponse from(StudyMembershipSummaryView view) {
        return new StudyMembershipSummaryResponse(
                view.studyId(),
                view.studyTitle(),
                view.studyStatus(),
                view.role(),
                view.responsible());
    }
}
