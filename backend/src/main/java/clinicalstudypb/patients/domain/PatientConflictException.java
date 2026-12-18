package clinicalstudypb.patients.domain;

/**
 * Sinaliza conflito de regra de negócio nas operações de gestão de pacientes ({@code 409}).
 *
 * @author Lucas N. de Araújo
 * @since 2026-11-30
 * @version 0.0.1
 */
public class PatientConflictException extends RuntimeException {

    /** Conta já se encontra em situação {@code DEACTIVATED}. */
    public static final String PATIENT_ALREADY_DEACTIVATED = "PATIENT_ALREADY_DEACTIVATED";

    /** Conta possui participação {@code ACTIVE} em ao menos um estudo (exige retirada via RF16 antes). */
    public static final String PATIENT_HAS_ACTIVE_PARTICIPATION = "PATIENT_HAS_ACTIVE_PARTICIPATION";

    /** Conta não está em situação {@code EXPIRED} e não pode ser arquivada como expirada. */
    public static final String PATIENT_NOT_EXPIRED = "PATIENT_NOT_EXPIRED";

    /** Conta da equipe ou com vínculo {@code RESEARCHER}, gerida pelo administrador em {@code /api/users}. */
    public static final String STAFF_ACCOUNT_MANAGED_IN_USERS = "STAFF_ACCOUNT_MANAGED_IN_USERS";

    private final String code;

    /**
     * Cria o conflito com código contratual estável e mensagem legível.
     *
     * @param code código estável exposto na propriedade {@code code} do {@code ProblemDetail}
     * @param message descrição do motivo da recusa
     */
    public PatientConflictException(String code, String message) {
        super(message);
        this.code = code;
    }

    /**
     * Retorna o código contratual do conflito.
     *
     * @return código de erro estável
     */
    public String getCode() {
        return code;
    }
}
