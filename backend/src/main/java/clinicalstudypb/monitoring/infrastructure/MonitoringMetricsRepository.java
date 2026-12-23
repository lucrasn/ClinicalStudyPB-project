package clinicalstudypb.monitoring.infrastructure;

import clinicalstudypb.monitoring.domain.CandidateMetrics;
import clinicalstudypb.monitoring.domain.CandidateStatusCounts;
import clinicalstudypb.monitoring.domain.EligibilityStatusCounts;
import clinicalstudypb.monitoring.domain.ParticipantMetrics;
import clinicalstudypb.monitoring.domain.StudySnapshot;
import clinicalstudypb.monitoring.domain.VisitMetrics;
import clinicalstudypb.studies.domain.StudyStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Executa consultas agregadas no PostgreSQL para o painel e relatórios gerenciais (RF21/RF22).
 *
 * @author Júlio
 * @since 2026-11-29
 * @version 0.0.1
 */
@Repository
public class MonitoringMetricsRepository {

    private static final String CANDIDATE_STATES_CTE = """
            WITH candidate_states AS (
                SELECT c.study_id,
                       c.user_id,
                       c.cancelled_at IS NULL AS not_cancelled,
                       c.eligibility_status,
                       CASE
                           WHEN c.cancelled_at IS NOT NULL THEN 'CANCELLED'
                           WHEN p.id IS NOT NULL THEN 'INCLUDED'
                           WHEN u.activation_pending THEN 'INVITED'
                           WHEN sc.status = 'GRANTED' THEN 'GRANTED'
                           WHEN sc.status = 'DECLINED' THEN 'DECLINED'
                           WHEN c.eligibility_status = 'ELIGIBLE' THEN 'CONSENT_PENDING'
                           ELSE 'ACTIVE'
                       END AS status
                FROM candidates c
                JOIN users u ON u.id = c.user_id
                LEFT JOIN participants p ON p.candidate_id = c.id
                LEFT JOIN simulated_consents sc ON sc.candidate_id = c.id
            """;

    private static final String CANDIDATE_AGGREGATES = """
            COUNT(*) AS total,
            COUNT(DISTINCT user_id) AS distinct_people,
            COUNT(*) FILTER (WHERE status = 'INVITED') AS invited,
            COUNT(*) FILTER (WHERE status = 'ACTIVE') AS active,
            COUNT(*) FILTER (WHERE status = 'CONSENT_PENDING') AS consent_pending,
            COUNT(*) FILTER (WHERE status = 'GRANTED') AS granted,
            COUNT(*) FILTER (WHERE status = 'DECLINED') AS declined,
            COUNT(*) FILTER (WHERE status = 'INCLUDED') AS included,
            COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancelled,
            COUNT(*) FILTER (WHERE not_cancelled AND eligibility_status = 'PENDING') AS elig_pending,
            COUNT(*) FILTER (WHERE not_cancelled AND eligibility_status = 'ELIGIBLE') AS elig_eligible,
            COUNT(*) FILTER (WHERE not_cancelled AND eligibility_status = 'INELIGIBLE') AS elig_ineligible
            """;

    private final JdbcTemplate jdbc;

    /**
     * Recebe o template JDBC configurado para acesso ao banco relacional.
     *
     * @param jdbc cliente JDBC do módulo de monitoramento
     */
    public MonitoringMetricsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Lista os metadados dos estudos no escopo em ordem crescente de identificador.
     *
     * @param studyId identificador do estudo filtrado, ou {@code null} para todos os estudos
     * @return lista ordenada de estudos encontrados
     */
    public List<StudySnapshot> findStudies(Long studyId) {
        return findStudiesByIds(singleOrAll(studyId));
    }

    /**
     * Lista os metadados dos estudos pertencentes ao conjunto informado em ordem crescente de ID.
     *
     * @param studyIds identificadores visíveis no escopo, ou {@code null} para todos os estudos
     * @return lista ordenada de estudos encontrados
     */
    public List<StudySnapshot> findStudiesByIds(Collection<Long> studyIds) {
        if (studyIds != null && studyIds.isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder(
                "SELECT id, title, status, start_date, end_date, participant_limit FROM studies");
        List<String> predicates = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        appendStudyScope("id", studyIds, predicates, params);
        appendWhere(sql, predicates);
        sql.append(" ORDER BY id ASC");
        return jdbc.query(sql.toString(), (rs, rowNum) -> new StudySnapshot(
                rs.getLong("id"),
                rs.getString("title"),
                StudyStatus.valueOf(rs.getString("status")),
                rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class),
                rs.getInt("participant_limit")), params.toArray());
    }

    /**
     * Agrega as candidaturas derivando a situação consolidada e preservando {@code distinctPeople}
     * global sem somar subtotais por estudo.
     *
     * @param studyId estudo filtrado, ou {@code null} para consolidar todos os estudos
     * @return métricas consolidadas no escopo e detalhamento por estudo
     */
    public ScopedMetrics<CandidateMetrics> aggregateCandidates(Long studyId) {
        return aggregateCandidatesForStudies(singleOrAll(studyId));
    }

    /**
     * Agrega as candidaturas para o conjunto de estudos informado preservando {@code distinctPeople}.
     *
     * @param studyIds identificadores visíveis no escopo, ou {@code null} para todos os estudos
     * @return métricas consolidadas no escopo e detalhamento por estudo
     */
    public ScopedMetrics<CandidateMetrics> aggregateCandidatesForStudies(Collection<Long> studyIds) {
        if (studyIds != null && studyIds.isEmpty()) {
            return new ScopedMetrics<>(CandidateMetrics.zero(), Map.of());
        }
        boolean singleStudy = studyIds != null && studyIds.size() == 1;
        StringBuilder sql = new StringBuilder(CANDIDATE_STATES_CTE);
        List<String> predicates = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        appendStudyScope("c.study_id", studyIds, predicates, params);
        appendWhere(sql, predicates);
        if (!predicates.isEmpty()) {
            sql.append('\n');
        }
        sql.append(")\nSELECT ");
        if (!singleStudy) {
            sql.append("study_id, GROUPING(study_id) AS is_summary,\n");
        }
        sql.append(CANDIDATE_AGGREGATES).append("FROM candidate_states");
        if (!singleStudy) {
            sql.append("\nGROUP BY GROUPING SETS ((study_id), ())");
        }

        if (singleStudy) {
            Long singleId = studyIds.iterator().next();
            CandidateMetrics metrics = jdbc.queryForObject(
                    sql.toString(), (rs, rowNum) -> mapCandidateMetrics(rs), params.toArray());
            CandidateMetrics resolved = metrics != null ? metrics : CandidateMetrics.zero();
            return new ScopedMetrics<>(resolved, Map.of(singleId, resolved));
        }

        MetricsAccumulator<CandidateMetrics> accumulator = new MetricsAccumulator<>(CandidateMetrics.zero());
        jdbc.query(sql.toString(), rs -> {
            CandidateMetrics metrics = mapCandidateMetrics(rs);
            if (rs.getInt("is_summary") == 1) {
                accumulator.setSummary(metrics);
            } else {
                accumulator.putStudy(rs.getLong("study_id"), metrics);
            }
        }, params.toArray());
        return accumulator.build();
    }

    /**
     * Agrega os participantes incluídos no escopo e janela opcional de inclusão.
     *
     * @param studyId estudo filtrado, ou {@code null} para todos os estudos
     * @param includedFromInclusive limite inferior inclusivo de {@code included_at}, ou {@code null}
     * @param includedToExclusive limite superior exclusivo de {@code included_at}, ou {@code null}
     * @return métricas consolidadas no escopo e detalhamento por estudo
     */
    public ScopedMetrics<ParticipantMetrics> aggregateParticipants(
            Long studyId,
            Instant includedFromInclusive,
            Instant includedToExclusive) {
        return aggregateParticipantsForStudies(
                singleOrAll(studyId), includedFromInclusive, includedToExclusive);
    }

    /**
     * Agrega os participantes incluídos para o conjunto de estudos e janela opcional informados.
     *
     * @param studyIds identificadores visíveis no escopo, ou {@code null} para todos os estudos
     * @param includedFromInclusive limite inferior inclusivo de {@code included_at}, ou {@code null}
     * @param includedToExclusive limite superior exclusivo de {@code included_at}, ou {@code null}
     * @return métricas consolidadas no escopo e detalhamento por estudo
     */
    public ScopedMetrics<ParticipantMetrics> aggregateParticipantsForStudies(
            Collection<Long> studyIds,
            Instant includedFromInclusive,
            Instant includedToExclusive) {
        if (studyIds != null && studyIds.isEmpty()) {
            return new ScopedMetrics<>(ParticipantMetrics.zero(), Map.of());
        }
        boolean singleStudy = studyIds != null && studyIds.size() == 1;
        StringBuilder sql = new StringBuilder("SELECT ");
        if (!singleStudy) {
            sql.append("p.study_id, GROUPING(p.study_id) AS is_summary, ");
        }
        sql.append("""
                COUNT(*) AS total,
                COUNT(*) FILTER (WHERE p.status = 'ACTIVE') AS active,
                COUNT(*) FILTER (WHERE p.status = 'WITHDRAWN') AS withdrawn,
                COUNT(DISTINCT c.user_id) AS distinct_people
                FROM participants p
                JOIN candidates c ON c.id = p.candidate_id
                """);

        List<String> predicates = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        appendStudyScope("p.study_id", studyIds, predicates, params);
        if (includedFromInclusive != null) {
            predicates.add("p.included_at >= ?");
            params.add(Timestamp.from(includedFromInclusive));
        }
        if (includedToExclusive != null) {
            predicates.add("p.included_at < ?");
            params.add(Timestamp.from(includedToExclusive));
        }
        appendWhere(sql, predicates);

        if (singleStudy) {
            Long singleId = studyIds.iterator().next();
            ParticipantMetrics metrics = jdbc.queryForObject(
                    sql.toString(), (rs, rowNum) -> mapParticipantMetrics(rs), params.toArray());
            ParticipantMetrics resolved = metrics != null ? metrics : ParticipantMetrics.zero();
            return new ScopedMetrics<>(resolved, Map.of(singleId, resolved));
        }

        sql.append("\nGROUP BY GROUPING SETS ((p.study_id), ())");
        MetricsAccumulator<ParticipantMetrics> accumulator = new MetricsAccumulator<>(ParticipantMetrics.zero());
        jdbc.query(sql.toString(), rs -> {
            ParticipantMetrics metrics = mapParticipantMetrics(rs);
            if (rs.getInt("is_summary") == 1) {
                accumulator.setSummary(metrics);
            } else {
                accumulator.putStudy(rs.getLong("study_id"), metrics);
            }
        }, params.toArray());
        return accumulator.build();
    }

    /**
     * Agrega as visitas agendadas no escopo e janela opcional de agendamento.
     *
     * @param studyId estudo filtrado, ou {@code null} para todos os estudos
     * @param generatedAt instante de referência para classificar pendências vencidas ({@code scheduled_at <= ?})
     * @param scheduledFromInclusive limite inferior inclusivo de {@code scheduled_at}, ou {@code null}
     * @param scheduledToExclusive limite superior exclusivo de {@code scheduled_at}, ou {@code null}
     * @return métricas consolidadas no escopo e detalhamento por estudo
     */
    public ScopedMetrics<VisitMetrics> aggregateVisits(
            Long studyId,
            Instant generatedAt,
            Instant scheduledFromInclusive,
            Instant scheduledToExclusive) {
        return aggregateVisitsForStudies(
                singleOrAll(studyId), generatedAt, scheduledFromInclusive, scheduledToExclusive);
    }

    /**
     * Agrega as visitas agendadas para o conjunto de estudos e janela opcional informados.
     *
     * @param studyIds identificadores visíveis no escopo, ou {@code null} para todos os estudos
     * @param generatedAt instante de referência para classificar pendências vencidas ({@code scheduled_at <= ?})
     * @param scheduledFromInclusive limite inferior inclusivo de {@code scheduled_at}, ou {@code null}
     * @param scheduledToExclusive limite superior exclusivo de {@code scheduled_at}, ou {@code null}
     * @return métricas consolidadas no escopo e detalhamento por estudo
     */
    public ScopedMetrics<VisitMetrics> aggregateVisitsForStudies(
            Collection<Long> studyIds,
            Instant generatedAt,
            Instant scheduledFromInclusive,
            Instant scheduledToExclusive) {
        if (studyIds != null && studyIds.isEmpty()) {
            return new ScopedMetrics<>(VisitMetrics.zero(), Map.of());
        }
        boolean singleStudy = studyIds != null && studyIds.size() == 1;
        StringBuilder sql = new StringBuilder("SELECT ");
        if (!singleStudy) {
            sql.append("v.study_id, GROUPING(v.study_id) AS is_summary, ");
        }
        sql.append("""
                COUNT(*) AS total,
                COUNT(*) FILTER (WHERE v.status = 'DONE') AS done,
                COUNT(*) FILTER (WHERE v.status = 'ABSENT') AS absent,
                COUNT(*) FILTER (WHERE v.status = 'CANCELLED') AS cancelled,
                COUNT(*) FILTER (WHERE v.status = 'SCHEDULED') AS pending,
                COUNT(*) FILTER (WHERE v.status = 'SCHEDULED' AND v.scheduled_at <= ?) AS overdue_pending
                FROM scheduled_visits v
                """);

        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(generatedAt));
        List<String> predicates = new ArrayList<>();
        appendStudyScope("v.study_id", studyIds, predicates, params);
        if (scheduledFromInclusive != null) {
            predicates.add("v.scheduled_at >= ?");
            params.add(Timestamp.from(scheduledFromInclusive));
        }
        if (scheduledToExclusive != null) {
            predicates.add("v.scheduled_at < ?");
            params.add(Timestamp.from(scheduledToExclusive));
        }
        appendWhere(sql, predicates);

        if (singleStudy) {
            Long singleId = studyIds.iterator().next();
            VisitMetrics metrics = jdbc.queryForObject(
                    sql.toString(), (rs, rowNum) -> mapVisitMetrics(rs), params.toArray());
            VisitMetrics resolved = metrics != null ? metrics : VisitMetrics.zero();
            return new ScopedMetrics<>(resolved, Map.of(singleId, resolved));
        }

        sql.append("\nGROUP BY GROUPING SETS ((v.study_id), ())");
        MetricsAccumulator<VisitMetrics> accumulator = new MetricsAccumulator<>(VisitMetrics.zero());
        jdbc.query(sql.toString(), rs -> {
            VisitMetrics metrics = mapVisitMetrics(rs);
            if (rs.getInt("is_summary") == 1) {
                accumulator.setSummary(metrics);
            } else {
                accumulator.putStudy(rs.getLong("study_id"), metrics);
            }
        }, params.toArray());
        return accumulator.build();
    }

    private static Collection<Long> singleOrAll(Long studyId) {
        return studyId == null ? null : List.of(studyId);
    }

    private static void appendStudyScope(
            String column, Collection<Long> studyIds, List<String> predicates, List<Object> params) {
        if (studyIds == null) {
            return;
        }
        if (studyIds.size() == 1) {
            predicates.add(column + " = ?");
            params.add(studyIds.iterator().next());
            return;
        }
        String placeholders = String.join(", ", Collections.nCopies(studyIds.size(), "?"));
        predicates.add(column + " IN (" + placeholders + ")");
        params.addAll(studyIds);
    }

    private static void appendWhere(StringBuilder sql, List<String> predicates) {
        if (!predicates.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", predicates));
        }
    }

    private static CandidateMetrics mapCandidateMetrics(ResultSet rs) throws SQLException {
        CandidateStatusCounts byStatus = new CandidateStatusCounts(
                rs.getLong("invited"),
                rs.getLong("active"),
                rs.getLong("consent_pending"),
                rs.getLong("granted"),
                rs.getLong("declined"),
                rs.getLong("included"),
                rs.getLong("cancelled"));
        EligibilityStatusCounts byEligibility = new EligibilityStatusCounts(
                rs.getLong("elig_pending"),
                rs.getLong("elig_eligible"),
                rs.getLong("elig_ineligible"));
        return new CandidateMetrics(
                rs.getLong("total"),
                rs.getLong("distinct_people"),
                byStatus,
                byEligibility);
    }

    private static ParticipantMetrics mapParticipantMetrics(ResultSet rs) throws SQLException {
        return new ParticipantMetrics(
                rs.getLong("total"),
                rs.getLong("active"),
                rs.getLong("withdrawn"),
                rs.getLong("distinct_people"));
    }

    private static VisitMetrics mapVisitMetrics(ResultSet rs) throws SQLException {
        return new VisitMetrics(
                rs.getLong("total"),
                rs.getLong("done"),
                rs.getLong("absent"),
                rs.getLong("cancelled"),
                rs.getLong("pending"),
                rs.getLong("overdue_pending"));
    }

    /**
     * Resultado agregado contendo o total consolidado no escopo e o mapa por estudo.
     *
     * @param <T> tipo do bloco de métricas agregado
     * @param summary total consolidado do escopo consultado
     * @param byStudy subtotais indexados pelo identificador do estudo
     * @author Júlio
     * @since 2026-11-29
     * @version 0.0.1
     */
    public record ScopedMetrics<T>(T summary, Map<Long, T> byStudy) {

        /**
         * Garante imutabilidade do mapa de métricas por estudo.
         */
        public ScopedMetrics {
            byStudy = byStudy == null ? Map.of() : Map.copyOf(byStudy);
        }
    }

    private static final class MetricsAccumulator<T> {
        private T summary;
        private final Map<Long, T> byStudy = new LinkedHashMap<>();

        private MetricsAccumulator(T defaultSummary) {
            this.summary = defaultSummary;
        }

        private void setSummary(T summary) {
            this.summary = summary;
        }

        private void putStudy(Long studyId, T metrics) {
            byStudy.put(studyId, metrics);
        }

        private ScopedMetrics<T> build() {
            return new ScopedMetrics<>(summary, byStudy);
        }
    }
}
