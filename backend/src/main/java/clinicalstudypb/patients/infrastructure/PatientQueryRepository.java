package clinicalstudypb.patients.infrastructure;

import clinicalstudypb.candidates.domain.CandidateStatus;
import clinicalstudypb.participants.domain.ParticipantStatus;
import clinicalstudypb.patients.domain.PatientStudySummary;
import clinicalstudypb.studies.domain.StudyStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Executa consultas consolidadas em lote para gestão de contas {@code PARTICIPANT} (Backlog 2.2–2.4).
 *
 * @author Lucas N. de Araújo
 * @since 2026-11-30
 * @version 0.0.1
 */
@Repository
public class PatientQueryRepository {

    private static final String STUDY_SUMMARIES_SELECT = """
            SELECT c.user_id,
                   c.study_id,
                   s.title AS study_title,
                   s.status AS study_status,
                   c.id AS candidate_id,
                   CASE
                       WHEN c.cancelled_at IS NOT NULL THEN 'CANCELLED'
                       WHEN p.id IS NOT NULL THEN 'INCLUDED'
                       WHEN u.activation_pending THEN 'INVITED'
                       WHEN sc.status = 'GRANTED' THEN 'GRANTED'
                       WHEN sc.status = 'DECLINED' THEN 'DECLINED'
                       WHEN c.eligibility_status = 'ELIGIBLE' THEN 'CONSENT_PENDING'
                       ELSE 'ACTIVE'
                   END AS candidate_status,
                   p.id AS participant_id,
                   p.status AS participation_status
            FROM candidates c
            JOIN users u ON u.id = c.user_id
            JOIN studies s ON s.id = c.study_id
            LEFT JOIN participants p ON p.candidate_id = c.id
            LEFT JOIN simulated_consents sc ON sc.candidate_id = c.id
            WHERE c.user_id IN (""";

    private final JdbcTemplate jdbc;

    /**
     * Recebe o cliente JDBC para consultas de leitura em lote sobre contas e estudos.
     *
     * @param jdbc cliente JDBC configurado
     */
    public PatientQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Lista contas {@code PARTICIPANT} e contas híbridas {@code RESEARCHER} com candidaturas ou
     * participações, aplicando filtro textual opcional por nome ou e-mail e sinalizando
     * {@code staffAccount} conforme RF31.
     *
     * @param normalizedSearch termo já normalizado em minúsculas, ou {@code null}
     * @return linhas brutas das contas encontradas com expiração do convite pendente
     */
    public List<PatientAccountRow> findParticipantAccounts(String normalizedSearch) {
        StringBuilder sql = new StringBuilder("""
                SELECT u.id,
                       u.name,
                       u.email,
                       u.active,
                       u.activation_pending,
                       u.archived_at,
                       i.expires_at AS activation_expires_at,
                       (u.role <> 'PARTICIPANT'
                        OR EXISTS (
                            SELECT 1
                            FROM study_memberships sm
                            WHERE sm.user_id = u.id AND sm.role = 'RESEARCHER'
                        )
                        OR EXISTS (
                            SELECT 1
                            FROM studies s
                            WHERE s.responsible_user_id = u.id
                        )) AS staff_account
                FROM users u
                LEFT JOIN candidate_activation_invites i
                       ON i.user_id = u.id AND i.used_at IS NULL
                WHERE (u.role = 'PARTICIPANT'
                       OR (u.role = 'RESEARCHER'
                           AND EXISTS (SELECT 1 FROM candidates c WHERE c.user_id = u.id)))
                """);
        List<Object> params = new ArrayList<>();
        if (normalizedSearch != null) {
            String pattern = "%" + escapeLike(normalizedSearch.toLowerCase(Locale.ROOT)) + "%";
            sql.append(" AND (LOWER(u.name) LIKE ? ESCAPE '\\' OR LOWER(u.email) LIKE ? ESCAPE '\\')");
            params.add(pattern);
            params.add(pattern);
        }
        sql.append(" ORDER BY LOWER(u.name) ASC, u.id ASC");
        return jdbc.query(sql.toString(), (rs, rowNum) -> new PatientAccountRow(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("email"),
                rs.getBoolean("active"),
                rs.getBoolean("activation_pending"),
                toInstant(rs.getTimestamp("archived_at")),
                toInstant(rs.getTimestamp("activation_expires_at")),
                rs.getBoolean("staff_account")), params.toArray());
    }

    /**
     * Carrega em lote o histórico de candidaturas e participações das contas informadas,
     * ordenado por {@code studyId} e {@code candidateId} crescentes.
     *
     * @param userIds identificadores das contas {@code PARTICIPANT}
     * @return mapa {@code userId -> resumos ordenados por estudo e candidatura}
     */
    public Map<Long, List<PatientStudySummary>> findStudySummariesByUserIds(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(", ", Collections.nCopies(userIds.size(), "?"));
        String sql = STUDY_SUMMARIES_SELECT + placeholders + ") ORDER BY c.user_id ASC, c.study_id ASC, c.id ASC";
        Map<Long, List<PatientStudySummary>> grouped = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            long userId = rs.getLong("user_id");
            grouped.computeIfAbsent(userId, ignored -> new ArrayList<>()).add(mapStudySummary(rs));
        }, userIds.toArray());
        return grouped;
    }

    /**
     * Verifica se a conta possui ao menos uma participação {@code ACTIVE} em qualquer estudo.
     *
     * @param userId identificador da conta {@code PARTICIPANT}
     * @return {@code true} quando existe participação ativa bloqueando a desativação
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
     * Verifica se a conta possui ao menos uma candidatura registrada em qualquer estudo.
     *
     * @param userId identificador da conta
     * @return {@code true} quando a conta já atuou como candidata/participante
     */
    public boolean hasCandidateOrParticipation(Long userId) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM candidates c
                    WHERE c.user_id = ?
                )""", Boolean.class, userId);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Verifica se a conta possui vínculo {@code RESEARCHER} em algum estudo (ou é responsável por algum).
     *
     * @param userId identificador da conta
     * @return {@code true} quando a conta possui atuação de pesquisa em ao menos um estudo
     */
    public boolean hasResearcherMembership(Long userId) {
        Boolean exists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM study_memberships sm
                    WHERE sm.user_id = ? AND sm.role = 'RESEARCHER'
                ) OR EXISTS (
                    SELECT 1
                    FROM studies s
                    WHERE s.responsible_user_id = ?
                )""", Boolean.class, userId, userId);
        return Boolean.TRUE.equals(exists);
    }

    private static PatientStudySummary mapStudySummary(ResultSet rs) throws SQLException {
        long rawParticipantId = rs.getLong("participant_id");
        Long participantId = rs.wasNull() ? null : rawParticipantId;
        String rawParticipationStatus = rs.getString("participation_status");
        ParticipantStatus participationStatus = rawParticipationStatus == null
                ? null
                : ParticipantStatus.valueOf(rawParticipationStatus);
        return new PatientStudySummary(
                rs.getLong("study_id"),
                rs.getString("study_title"),
                StudyStatus.valueOf(rs.getString("study_status")),
                rs.getLong("candidate_id"),
                CandidateStatus.valueOf(rs.getString("candidate_status")),
                participantId,
                participationStatus);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * Projeção bruta de conta visível em {@code /api/patients} com eventual convite não utilizado.
     *
     * @param userId identificador da conta
     * @param name nome da pessoa
     * @param email e-mail normalizado
     * @param active sinalizador de conta ativa
     * @param activationPending sinalizador de ativação inicial pendente
     * @param archivedAt instante de arquivamento lógico, quando houver
     * @param unusedInviteExpiresAt expiração do convite ainda não utilizado, quando houver
     * @param staffAccount indica conta da equipe ou com vínculo {@code RESEARCHER} em algum estudo
     */
    public record PatientAccountRow(
            Long userId,
            String name,
            String email,
            boolean active,
            boolean activationPending,
            Instant archivedAt,
            Instant unusedInviteExpiresAt,
            boolean staffAccount) {
    }
}
