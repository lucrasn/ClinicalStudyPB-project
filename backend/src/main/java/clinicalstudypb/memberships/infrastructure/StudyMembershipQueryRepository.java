package clinicalstudypb.memberships.infrastructure;

import clinicalstudypb.memberships.domain.StudyMembershipSummaryView;
import clinicalstudypb.memberships.domain.StudyMembershipView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.studies.domain.StudyStatus;
import clinicalstudypb.users.domain.UserRole;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Executa consultas e inserções idempotentes em {@code study_memberships} via JDBC (RF31).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Repository
public class StudyMembershipQueryRepository {

    private final JdbcTemplate jdbc;

    /**
     * Recebe o template JDBC configurado para o banco relacional.
     *
     * @param jdbc cliente JDBC do módulo de vínculos
     */
    public StudyMembershipQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Lista os vínculos registrados de um estudo, ordenados por papel ({@code RESEARCHER} primeiro),
     * {@code responsible = true} primeiro e {@code userId} crescente.
     *
     * @param studyId identificador do estudo
     * @param role filtro opcional pelo papel contextual
     * @return lista ordenada de vínculos encontrados
     */
    public List<StudyMembershipView> findByStudy(Long studyId, StudyRole role) {
        StringBuilder sql = new StringBuilder("""
                SELECT sm.study_id,
                       sm.user_id,
                       u.name,
                       u.email,
                       u.role AS account_role,
                       u.active,
                       sm.role,
                       (sm.role = 'RESEARCHER' AND sm.user_id = s.responsible_user_id) AS responsible,
                       sm.created_at
                FROM study_memberships sm
                JOIN users u ON u.id = sm.user_id
                JOIN studies s ON s.id = sm.study_id
                WHERE sm.study_id = ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(studyId);
        if (role != null) {
            sql.append(" AND sm.role = ?");
            params.add(role.name());
        }
        sql.append("""
                 ORDER BY CASE sm.role WHEN 'RESEARCHER' THEN 0 ELSE 1 END ASC,
                          (sm.role = 'RESEARCHER' AND sm.user_id = s.responsible_user_id) DESC,
                          sm.user_id ASC
                """);
        return jdbc.query(sql.toString(), (rs, rowNum) -> new StudyMembershipView(
                rs.getLong("study_id"),
                rs.getLong("user_id"),
                rs.getString("name"),
                rs.getString("email"),
                UserRole.valueOf(rs.getString("account_role")),
                rs.getBoolean("active"),
                StudyRole.valueOf(rs.getString("role")),
                rs.getBoolean("responsible"),
                rs.getTimestamp("created_at").toInstant()), params.toArray());
    }

    /**
     * Insere um vínculo de forma idempotente, ignorando conflito caso o par {@code (user_id, study_id)} já exista.
     *
     * @param studyId identificador do estudo
     * @param userId identificador da conta
     * @param role papel contextual no estudo
     * @param createdAt instante de criação em UTC
     * @param createdByUserId autor da criação, ou {@code null}
     */
    public void insertIfAbsent(Long studyId, Long userId, StudyRole role, Instant createdAt, Long createdByUserId) {
        jdbc.update("""
                INSERT INTO study_memberships (study_id, user_id, role, created_at, created_by_user_id)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (user_id, study_id) DO NOTHING
                """, studyId, userId, role.name(), Timestamp.from(createdAt), createdByUserId);
    }

    /**
     * Verifica se a conta possui ao menos uma participação {@code ACTIVE} em qualquer estudo.
     *
     * @param userId identificador da conta
     * @return {@code true} quando existe participação ativa
     */
    public boolean hasActiveParticipation(Long userId) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM participants p
                    JOIN candidates c ON c.id = p.candidate_id
                    WHERE c.user_id = ? AND p.status = 'ACTIVE'
                )""", Boolean.class, userId);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Indica se existe um estudo cadastrado com o identificador informado.
     *
     * @param studyId identificador do estudo
     * @return {@code true} quando o estudo existe
     */
    public boolean studyExists(Long studyId) {
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM studies WHERE id = ?)",
                Boolean.class,
                studyId);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Verifica se a conta atua como pesquisadora (responsável ou co-pesquisadora) no estudo informado.
     *
     * @param userId identificador da conta
     * @param studyId identificador do estudo
     * @return {@code true} quando há vínculo {@code RESEARCHER} ou responsabilidade de conta {@code RESEARCHER}
     */
    public boolean isResearcherInStudy(Long userId, Long studyId) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM study_memberships
                    WHERE study_id = ? AND user_id = ? AND role = 'RESEARCHER'
                    UNION ALL
                    SELECT 1 FROM studies s
                    JOIN users u ON u.id = s.responsible_user_id
                    WHERE s.id = ? AND s.responsible_user_id = ? AND u.role = 'RESEARCHER'
                )""", Boolean.class, studyId, userId, studyId, userId);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Verifica se a conta é a pesquisadora responsável atual pelo estudo informado.
     *
     * @param userId identificador da conta
     * @param studyId identificador do estudo
     * @return {@code true} quando a conta é {@code responsible_user_id} com vínculo ou perfil {@code RESEARCHER}
     */
    public boolean isResponsibleResearcherInStudy(Long userId, Long studyId) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM studies s
                    JOIN users u ON u.id = s.responsible_user_id
                    WHERE s.id = ? AND s.responsible_user_id = ?
                      AND (u.role = 'RESEARCHER'
                           OR EXISTS (
                               SELECT 1 FROM study_memberships sm
                               WHERE sm.study_id = s.id
                                 AND sm.user_id = s.responsible_user_id
                                 AND sm.role = 'RESEARCHER'
                           ))
                )""", Boolean.class, studyId, userId);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Lista os identificadores ordenados dos estudos em que a conta possui vínculo {@code RESEARCHER}.
     *
     * @param userId identificador da conta
     * @return lista crescente de {@code studyId}
     */
    public List<Long> findResearcherStudyIds(Long userId) {
        return jdbc.queryForList("""
                SELECT study_id FROM (
                    SELECT study_id FROM study_memberships
                    WHERE user_id = ? AND role = 'RESEARCHER'
                    UNION
                    SELECT s.id AS study_id FROM studies s
                    JOIN users u ON u.id = s.responsible_user_id
                    WHERE s.responsible_user_id = ? AND u.role = 'RESEARCHER'
                ) researcher_studies
                ORDER BY study_id ASC
                """, Long.class, userId, userId);
    }

    /**
     * Lista os vínculos da conta em todos os estudos, ordenados por {@code studyId} crescente.
     *
     * @param userId identificador da conta
     * @return lista ordenada de vínculos resumidos
     */
    public List<StudyMembershipSummaryView> findAccountSummaries(Long userId) {
        return jdbc.query("""
                SELECT s.id AS study_id,
                       s.title AS study_title,
                       s.status AS study_status,
                       sm.role AS role,
                       (sm.role = 'RESEARCHER' AND sm.user_id = s.responsible_user_id) AS responsible
                FROM study_memberships sm
                JOIN studies s ON s.id = sm.study_id
                WHERE sm.user_id = ?
                UNION ALL
                SELECT s.id AS study_id,
                       s.title AS study_title,
                       s.status AS study_status,
                       'RESEARCHER' AS role,
                       TRUE AS responsible
                FROM studies s
                JOIN users u ON u.id = s.responsible_user_id
                WHERE s.responsible_user_id = ?
                  AND u.role = 'RESEARCHER'
                  AND NOT EXISTS (
                      SELECT 1
                      FROM study_memberships sm
                      WHERE sm.study_id = s.id AND sm.user_id = s.responsible_user_id
                  )
                ORDER BY study_id ASC
                """, (rs, rowNum) -> new StudyMembershipSummaryView(
                rs.getLong("study_id"),
                rs.getString("study_title"),
                StudyStatus.valueOf(rs.getString("study_status")),
                StudyRole.valueOf(rs.getString("role")),
                rs.getBoolean("responsible")), userId, userId);
    }
}
