package clinicalstudypb.monitoring.application;

import clinicalstudypb.memberships.application.StudyAccessService;
import clinicalstudypb.monitoring.domain.CandidateMetrics;
import clinicalstudypb.monitoring.domain.InvalidMonitoringFilterException;
import clinicalstudypb.monitoring.domain.MonitoringDashboard;
import clinicalstudypb.monitoring.domain.MonitoringSummary;
import clinicalstudypb.monitoring.domain.ParticipantMetrics;
import clinicalstudypb.monitoring.domain.StudyCounts;
import clinicalstudypb.monitoring.domain.StudyMonitoringMetrics;
import clinicalstudypb.monitoring.domain.StudyReport;
import clinicalstudypb.monitoring.domain.StudySnapshot;
import clinicalstudypb.monitoring.domain.VisitMetrics;
import clinicalstudypb.monitoring.infrastructure.MonitoringMetricsRepository;
import clinicalstudypb.monitoring.infrastructure.MonitoringMetricsRepository.ScopedMetrics;
import clinicalstudypb.shared.ResourceNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Monta os indicadores gerenciais consolidados do painel de acompanhamento (RF21) e dos
 * relatórios simplificados por estudo (RF22) usando a mesma definição matemática.
 *
 * @author Júlio
 * @since 2026-11-29
 * @version 0.0.2
 */
@Service
public class MonitoringService {

    private static final ZoneId FORTALEZA_ZONE = ZoneId.of("America/Fortaleza");

    private final MonitoringMetricsRepository repository;
    private final StudyAccessService studyAccessService;
    private final Clock clock;

    /**
     * Recebe o repositório agregado, o escopo contextual de autorização e o relógio UTC.
     *
     * @param repository consultas agregadas de estudos, candidatos, participantes e visitas
     * @param studyAccessService escopo contextual por estudo do ator autenticado (RF31)
     * @param clock relógio UTC substituível nos testes
     */
    public MonitoringService(
            MonitoringMetricsRepository repository,
            StudyAccessService studyAccessService,
            @Qualifier("monitoringClock") Clock clock) {
        this.repository = repository;
        this.studyAccessService = studyAccessService;
        this.clock = clock;
    }

    /**
     * Consulta o painel consolidado e o detalhamento por estudo em transação {@code REPEATABLE_READ}
     * somente leitura, respeitando o escopo contextual por estudo (RF21 + RF31).
     *
     * @param studyId identificador opcional do estudo para filtragem
     * @return painel consolidado com {@code generatedAt} e métricas reais do banco
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MonitoringDashboard getDashboard(Long studyId) {
        validatePositiveStudyId(studyId);
        Instant generatedAt = captureGeneratedAt();
        if (studyId != null) {
            studyAccessService.requireCanReadStudy(studyId);
            List<StudySnapshot> studies = findStudiesInScope(studyId);
            return buildDashboard(
                    generatedAt,
                    studyId,
                    studies,
                    repository.aggregateCandidates(studyId),
                    repository.aggregateParticipants(studyId, null, null),
                    repository.aggregateVisits(studyId, generatedAt, null, null));
        }

        if (studyAccessService.isCoordinator()) {
            List<StudySnapshot> studies = repository.findStudies(null);
            if (studies.isEmpty()) {
                return MonitoringDashboard.empty(generatedAt);
            }
            return buildDashboard(
                    generatedAt,
                    null,
                    studies,
                    repository.aggregateCandidates(null),
                    repository.aggregateParticipants(null, null, null),
                    repository.aggregateVisits(null, generatedAt, null, null));
        }

        List<Long> allowedStudyIds = studyAccessService.researcherStudyIds();
        if (allowedStudyIds.isEmpty()) {
            return MonitoringDashboard.empty(generatedAt);
        }
        List<StudySnapshot> studies = repository.findStudiesByIds(allowedStudyIds);
        if (studies.isEmpty()) {
            return MonitoringDashboard.empty(generatedAt);
        }
        return buildDashboard(
                generatedAt,
                null,
                studies,
                repository.aggregateCandidatesForStudies(allowedStudyIds),
                repository.aggregateParticipantsForStudies(allowedStudyIds, null, null),
                repository.aggregateVisitsForStudies(allowedStudyIds, generatedAt, null, null));
    }

    /**
     * Gera o relatório simplificado agregado de um estudo com recorte opcional de período no fuso
     * {@code America/Fortaleza}, reutilizando as mesmas consultas agregadas do painel RF21.
     *
     * @param studyId identificador obrigatório do estudo
     * @param startDate data inicial opcional inclusiva no fuso {@code America/Fortaleza}
     * @param endDate data final opcional inclusiva no fuso {@code America/Fortaleza}
     * @return relatório agregado do estudo sem listagem nominal de participantes ou candidatos
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StudyReport getStudyReport(Long studyId, LocalDate startDate, LocalDate endDate) {
        if (studyId == null || studyId < 1L) {
            throw new InvalidMonitoringFilterException(
                    "INVALID_STUDY_ID",
                    "O identificador do estudo deve ser um inteiro positivo.");
        }
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            throw new InvalidMonitoringFilterException(
                    "INVALID_REPORT_PERIOD",
                    "A data inicial do relatório não pode ser posterior à data final.");
        }
        studyAccessService.requireCanReadStudy(studyId);
        Instant generatedAt = captureGeneratedAt();
        StudySnapshot study = findStudiesInScope(studyId).getFirst();

        Instant periodStartInclusive = startDate != null
                ? startDate.atStartOfDay(FORTALEZA_ZONE).toInstant()
                : null;
        Instant periodEndExclusive = endDate != null
                ? endDate.plusDays(1L).atStartOfDay(FORTALEZA_ZONE).toInstant()
                : null;

        CandidateMetrics candidates = repository.aggregateCandidates(studyId).summary();
        ParticipantMetrics participants = repository.aggregateParticipants(
                studyId, periodStartInclusive, periodEndExclusive).summary();
        VisitMetrics visits = repository.aggregateVisits(
                studyId, generatedAt, periodStartInclusive, periodEndExclusive).summary();

        return new StudyReport(generatedAt, study, startDate, endDate, candidates, participants, visits);
    }

    private MonitoringDashboard buildDashboard(
            Instant generatedAt,
            Long studyId,
            List<StudySnapshot> studies,
            ScopedMetrics<CandidateMetrics> candidates,
            ScopedMetrics<ParticipantMetrics> participants,
            ScopedMetrics<VisitMetrics> visits) {
        List<StudyMonitoringMetrics> studyItems = studies.stream()
                .map(study -> new StudyMonitoringMetrics(
                        study,
                        candidates.byStudy().getOrDefault(study.studyId(), CandidateMetrics.zero()),
                        participants.byStudy().getOrDefault(study.studyId(), ParticipantMetrics.zero()),
                        visits.byStudy().getOrDefault(study.studyId(), VisitMetrics.zero())))
                .toList();

        MonitoringSummary summary = new MonitoringSummary(
                StudyCounts.from(studies),
                candidates.summary(),
                participants.summary(),
                visits.summary());
        return new MonitoringDashboard(generatedAt, studyId, summary, studyItems);
    }

    private void validatePositiveStudyId(Long studyId) {
        if (studyId != null && studyId < 1L) {
            throw new InvalidMonitoringFilterException(
                    "INVALID_STUDY_ID",
                    "O identificador do estudo deve ser um inteiro positivo.");
        }
    }

    private Instant captureGeneratedAt() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private List<StudySnapshot> findStudiesInScope(Long studyId) {
        List<StudySnapshot> studies = repository.findStudies(studyId);
        if (studyId != null && studies.isEmpty()) {
            throw new ResourceNotFoundException("Estudo não encontrado: " + studyId);
        }
        return studies;
    }
}
