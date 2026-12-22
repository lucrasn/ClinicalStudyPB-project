package clinicalstudypb.memberships.domain;

import clinicalstudypb.studies.domain.StudyStatus;

/**
 * Projeção resumida de um vínculo da conta autenticada em um estudo (RF31, T36.3).
 *
 * @param studyId identificador do estudo
 * @param studyTitle título do estudo
 * @param studyStatus estado atual do ciclo de vida do estudo
 * @param role papel contextual da conta no estudo
 * @param responsible {@code true} apenas quando {@code role = RESEARCHER} e a conta é a responsável
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
public record StudyMembershipSummaryView(
        Long studyId,
        String studyTitle,
        StudyStatus studyStatus,
        StudyRole role,
        boolean responsible) {
}
