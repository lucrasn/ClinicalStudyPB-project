package clinicalstudypb.memberships.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Vínculo contextual entre uma conta e um estudo clínico na tabela {@code study_memberships} (RF31).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Entity
@Table(name = "study_memberships")
public class StudyMembership {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "study_id", nullable = false)
    private Long studyId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StudyRole role;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    /** Construtor exigido pela JPA para reconstruir a entidade do banco. */
    protected StudyMembership() {
    }

    /**
     * Cria um vínculo contextual entre um usuário e um estudo.
     *
     * @param studyId identificador do estudo
     * @param userId identificador da conta vinculada
     * @param role papel exercido no estudo
     * @param createdAt instante de criação em UTC
     * @param createdByUserId identificador do autor da concessão, ou {@code null} em backfill
     */
    public StudyMembership(Long studyId, Long userId, StudyRole role, Instant createdAt, Long createdByUserId) {
        this.studyId = studyId;
        this.userId = userId;
        this.role = role;
        this.createdAt = createdAt;
        this.createdByUserId = createdByUserId;
    }

    /**
     * Retorna o identificador do vínculo.
     *
     * @return identificador gerado pelo banco
     */
    public Long getId() {
        return id;
    }

    /**
     * Retorna o identificador do estudo.
     *
     * @return identificador do estudo
     */
    public Long getStudyId() {
        return studyId;
    }

    /**
     * Retorna o identificador do usuário vinculado.
     *
     * @return identificador do usuário
     */
    public Long getUserId() {
        return userId;
    }

    /**
     * Retorna o papel exercido pelo usuário neste estudo.
     *
     * @return papel contextual no estudo
     */
    public StudyRole getRole() {
        return role;
    }

    /**
     * Retorna o instante em que o vínculo foi registrado.
     *
     * @return instante de criação em UTC
     */
    public Instant getCreatedAt() {
        return createdAt;
    }

    /**
     * Retorna o identificador do usuário que concedeu o vínculo, quando aplicável.
     *
     * @return autor do vínculo ou {@code null}
     */
    public Long getCreatedByUserId() {
        return createdByUserId;
    }
}
