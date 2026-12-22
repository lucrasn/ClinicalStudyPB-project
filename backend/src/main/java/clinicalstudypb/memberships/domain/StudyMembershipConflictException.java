package clinicalstudypb.memberships.domain;

/**
 * Sinaliza conflito de regra de negócio nas operações sobre vínculos por estudo ({@code 409}, RF31).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
public class StudyMembershipConflictException extends RuntimeException {

    /** A conta já possui vínculo ({@code RESEARCHER} ou {@code PARTICIPANT}) neste estudo. */
    public static final String STUDY_MEMBERSHIP_CONFLICT = "STUDY_MEMBERSHIP_CONFLICT";

    /** Tentativa de criar vínculo {@code PARTICIPANT} via rota administrativa ou conta de staff não elegível. */
    public static final String ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP = "ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP";

    /** Conta alvo inativa, desativada, arquivada ou com ativação pendente. */
    public static final String USER_NOT_ACTIVE = "USER_NOT_ACTIVE";

    /** Tentativa de remover o vínculo do pesquisador responsável atual do estudo. */
    public static final String CANNOT_REMOVE_STUDY_RESPONSIBLE = "CANNOT_REMOVE_STUDY_RESPONSIBLE";

    /** Tentativa de remover vínculo {@code PARTICIPANT} pela rota administrativa de vínculos. */
    public static final String PARTICIPANT_MEMBERSHIP_MANAGED_BY_STUDY_FLOW =
            "PARTICIPANT_MEMBERSHIP_MANAGED_BY_STUDY_FLOW";

    /** Novo responsável informado em {@code PUT /api/studies/{studyId}} já é participante neste mesmo estudo. */
    public static final String USER_ALREADY_PARTICIPANT_IN_STUDY = "USER_ALREADY_PARTICIPANT_IN_STUDY";

    private final String code;

    /**
     * Cria o conflito com o código contratual estável e mensagem legível.
     *
     * @param code código estável publicado no contrato OpenAPI
     * @param message descrição da regra violada
     */
    public StudyMembershipConflictException(String code, String message) {
        super(message);
        this.code = code;
    }

    /**
     * Retorna o código contratual estável da regra violada.
     *
     * @return código de erro do {@code ProblemDetail}
     */
    public String getCode() {
        return code;
    }
}
