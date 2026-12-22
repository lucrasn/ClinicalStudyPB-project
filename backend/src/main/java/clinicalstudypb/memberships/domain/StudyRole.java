package clinicalstudypb.memberships.domain;

/**
 * Papel contextual exercido por uma conta em um estudo específico (RF31).
 * Uma mesma conta não pode acumular {@code RESEARCHER} e {@code PARTICIPANT} no mesmo estudo.
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
public enum StudyRole {
    /** Atuação como pesquisador vinculado ao estudo. */
    RESEARCHER,
    /** Atuação como candidato ativo ou participante incluído no estudo. */
    PARTICIPANT
}
