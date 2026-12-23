package clinicalstudypb.monitoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import clinicalstudypb.memberships.application.StudyAccessService;
import clinicalstudypb.monitoring.api.MonitoringDashboardResponse;
import clinicalstudypb.monitoring.api.MonitoringSummaryResponse;
import clinicalstudypb.monitoring.application.MonitoringService;
import clinicalstudypb.monitoring.domain.CandidateMetrics;
import clinicalstudypb.monitoring.domain.CandidateStatusCounts;
import clinicalstudypb.monitoring.domain.EligibilityStatusCounts;
import clinicalstudypb.monitoring.domain.InvalidMonitoringFilterException;
import clinicalstudypb.monitoring.domain.MonitoringDashboard;
import clinicalstudypb.monitoring.domain.MonitoringSummary;
import clinicalstudypb.monitoring.domain.ParticipantMetrics;
import clinicalstudypb.monitoring.domain.StudyCounts;
import clinicalstudypb.monitoring.domain.StudyReport;
import clinicalstudypb.monitoring.domain.StudySnapshot;
import clinicalstudypb.monitoring.domain.VisitMetrics;
import clinicalstudypb.monitoring.infrastructure.MonitoringMetricsRepository;
import clinicalstudypb.monitoring.infrastructure.MonitoringMetricsRepository.ScopedMetrics;
import clinicalstudypb.shared.ResourceNotFoundException;
import clinicalstudypb.studies.domain.StudyStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

/** Verifica as regras de orquestração e consolidação de métricas do painel (RF21, T30.2). */
@ExtendWith(MockitoExtension.class)
class MonitoringServiceTest {

    private static final Instant GENERATED_AT = Instant.parse("2026-11-29T15:00:00.123456Z");

    @Mock
    private MonitoringMetricsRepository repository;

    @Mock
    private StudyAccessService studyAccessService;

    private MonitoringService service;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-11-29T15:00:00.123456789Z"), ZoneOffset.UTC);
        service = new MonitoringService(repository, studyAccessService, fixedClock);
        lenient().when(studyAccessService.isCoordinator()).thenReturn(true);
    }

    @Test
    void emptyDatabaseReturnsValidZerosWithoutRunningAggregations() {
        when(repository.findStudies(null)).thenReturn(List.of());

        MonitoringDashboard dashboard = service.getDashboard(null);

        assertEquals(GENERATED_AT, dashboard.generatedAt());
        assertNull(dashboard.studyId());
        assertEquals(StudyCounts.zero(), dashboard.summary().studies());
        assertEquals(CandidateMetrics.zero(), dashboard.summary().candidates());
        assertEquals(ParticipantMetrics.zero(), dashboard.summary().participants());
        assertEquals(VisitMetrics.zero(), dashboard.summary().visits());
        assertTrue(dashboard.studies().isEmpty());
        verify(repository).findStudies(null);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void nonPositiveStudyIdThrowsInvalidMonitoringFilterException() {
        InvalidMonitoringFilterException zeroError = assertThrows(
                InvalidMonitoringFilterException.class, () -> service.getDashboard(0L));
        InvalidMonitoringFilterException negativeError = assertThrows(
                InvalidMonitoringFilterException.class, () -> service.getDashboard(-3L));

        assertEquals("INVALID_STUDY_ID", zeroError.getCode());
        assertEquals("INVALID_STUDY_ID", negativeError.getCode());
        verifyNoMoreInteractions(repository);
    }

    @Test
    void unknownStudyIdThrowsResourceNotFoundException() {
        when(repository.findStudies(99L)).thenReturn(List.of());

        assertThrows(ResourceNotFoundException.class, () -> service.getDashboard(99L));
        verify(repository).findStudies(99L);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void preservesGlobalDistinctCountsAndZeroDefaultsForStudiesWithoutRecords() {
        StudySnapshot study1 = new StudySnapshot(1L, "Estudo 1", StudyStatus.EXECUTION,
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 30);
        StudySnapshot study2 = new StudySnapshot(2L, "Estudo 2", StudyStatus.PLANNING,
                LocalDate.of(2027, 2, 1), LocalDate.of(2027, 11, 30), 20);
        CandidateMetrics study1Candidates = new CandidateMetrics(
                3L, 2L,
                new CandidateStatusCounts(0L, 1L, 0L, 0L, 0L, 1L, 1L),
                new EligibilityStatusCounts(1L, 1L, 0L));
        CandidateMetrics globalCandidates = new CandidateMetrics(
                3L, 2L,
                new CandidateStatusCounts(0L, 1L, 0L, 0L, 0L, 1L, 1L),
                new EligibilityStatusCounts(1L, 1L, 0L));
        ParticipantMetrics study1Participants = new ParticipantMetrics(1L, 1L, 0L, 1L);
        VisitMetrics study1Visits = new VisitMetrics(2L, 1L, 0L, 0L, 1L, 1L);

        when(repository.findStudies(null)).thenReturn(List.of(study1, study2));
        when(repository.aggregateCandidates(null))
                .thenReturn(new ScopedMetrics<>(globalCandidates, Map.of(1L, study1Candidates)));
        when(repository.aggregateParticipants(null, null, null))
                .thenReturn(new ScopedMetrics<>(study1Participants, Map.of(1L, study1Participants)));
        when(repository.aggregateVisits(null, GENERATED_AT, null, null))
                .thenReturn(new ScopedMetrics<>(study1Visits, Map.of(1L, study1Visits)));

        MonitoringDashboard dashboard = service.getDashboard(null);

        assertEquals(2L, dashboard.summary().studies().total());
        assertEquals(1L, dashboard.summary().studies().execution());
        assertEquals(1L, dashboard.summary().studies().planning());
        assertEquals(2L, dashboard.studies().size());
        assertEquals(study1Candidates, dashboard.studies().get(0).candidates());
        assertEquals(CandidateMetrics.zero(), dashboard.studies().get(1).candidates());
        assertEquals(ParticipantMetrics.zero(), dashboard.studies().get(1).participants());
        assertEquals(VisitMetrics.zero(), dashboard.studies().get(1).visits());
    }

    @Test
    void filteredDashboardSetsStudyIdAndReturnsSingleStudyMetrics() {
        StudySnapshot study2 = new StudySnapshot(2L, "Estudo Filtrado", StudyStatus.RECRUITMENT,
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 9, 30), 15);
        CandidateMetrics candidates = new CandidateMetrics(
                1L, 1L,
                new CandidateStatusCounts(1L, 0L, 0L, 0L, 0L, 0L, 0L),
                new EligibilityStatusCounts(1L, 0L, 0L));

        when(repository.findStudies(2L)).thenReturn(List.of(study2));
        when(repository.aggregateCandidates(2L)).thenReturn(new ScopedMetrics<>(candidates, Map.of(2L, candidates)));
        when(repository.aggregateParticipants(2L, null, null))
                .thenReturn(new ScopedMetrics<>(ParticipantMetrics.zero(), Map.of(2L, ParticipantMetrics.zero())));
        when(repository.aggregateVisits(2L, GENERATED_AT, null, null))
                .thenReturn(new ScopedMetrics<>(VisitMetrics.zero(), Map.of(2L, VisitMetrics.zero())));

        MonitoringDashboard dashboard = service.getDashboard(2L);

        assertEquals(2L, dashboard.studyId());
        assertEquals(1L, dashboard.summary().studies().total());
        assertEquals(1L, dashboard.summary().studies().recruitment());
        assertEquals(candidates, dashboard.summary().candidates());
        assertEquals(1, dashboard.studies().size());
        assertEquals(2L, dashboard.studies().getFirst().study().studyId());
    }

    @Test
    void summaryDistinctPeopleUsesRepositoryGlobalValueInsteadOfSummingStudies() {
        StudySnapshot study1 = new StudySnapshot(1L, "Estudo 1", StudyStatus.EXECUTION,
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 10);
        StudySnapshot study2 = new StudySnapshot(2L, "Estudo 2", StudyStatus.RECRUITMENT,
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 10);
        CandidateMetrics perStudyCand = new CandidateMetrics(
                2L, 2L,
                new CandidateStatusCounts(0L, 0L, 0L, 0L, 0L, 2L, 0L),
                new EligibilityStatusCounts(0L, 2L, 0L));
        CandidateMetrics globalCand = new CandidateMetrics(
                4L, 2L,
                new CandidateStatusCounts(0L, 0L, 0L, 0L, 0L, 4L, 0L),
                new EligibilityStatusCounts(0L, 4L, 0L));
        ParticipantMetrics study1Part = new ParticipantMetrics(2L, 2L, 0L, 2L);
        ParticipantMetrics study2Part = new ParticipantMetrics(2L, 1L, 1L, 2L);
        ParticipantMetrics globalPart = new ParticipantMetrics(4L, 3L, 1L, 2L);

        when(repository.findStudies(null)).thenReturn(List.of(study1, study2));
        when(repository.aggregateCandidates(null))
                .thenReturn(new ScopedMetrics<>(globalCand, Map.of(1L, perStudyCand, 2L, perStudyCand)));
        when(repository.aggregateParticipants(null, null, null))
                .thenReturn(new ScopedMetrics<>(globalPart, Map.of(1L, study1Part, 2L, study2Part)));
        when(repository.aggregateVisits(null, GENERATED_AT, null, null))
                .thenReturn(new ScopedMetrics<>(VisitMetrics.zero(), Map.of()));

        MonitoringDashboard dashboard = service.getDashboard(null);

        assertEquals(4L, dashboard.summary().candidates().total());
        assertEquals(2L, dashboard.summary().candidates().distinctPeople());
        assertEquals(4L, dashboard.summary().participants().total());
        assertEquals(3L, dashboard.summary().participants().active());
        assertEquals(1L, dashboard.summary().participants().withdrawn());
        assertEquals(2L, dashboard.summary().participants().distinctPeople());
        assertEquals(1L, dashboard.studies().get(1).participants().withdrawn());
    }

    @Test
    void studyCountsAndMonitoringRecordsHandleNullCollectionsAndAllStatuses() {
        assertEquals(StudyCounts.zero(), StudyCounts.from(null));
        assertEquals(StudyCounts.zero(), StudyCounts.from(List.of()));

        StudyCounts allStatuses = StudyCounts.from(List.of(
                snapshot(1L, StudyStatus.PLANNING),
                snapshot(2L, StudyStatus.RECRUITMENT),
                snapshot(3L, StudyStatus.EXECUTION),
                snapshot(4L, StudyStatus.CLOSED),
                snapshot(5L, StudyStatus.CANCELLED),
                snapshot(6L, null)));
        assertEquals(new StudyCounts(6L, 1L, 1L, 1L, 1L, 1L), allStatuses);

        MonitoringDashboard nullStudiesDashboard = new MonitoringDashboard(
                GENERATED_AT, 1L, MonitoringSummary.zero(), null);
        assertTrue(nullStudiesDashboard.studies().isEmpty());

        MonitoringDashboardResponse nullStudiesResponse = new MonitoringDashboardResponse(
                GENERATED_AT, null, MonitoringSummaryResponse.from(MonitoringSummary.zero()), null);
        assertTrue(nullStudiesResponse.studies().isEmpty());

        ScopedMetrics<VisitMetrics> nullMap = new ScopedMetrics<>(VisitMetrics.zero(), null);
        assertTrue(nullMap.byStudy().isEmpty());
    }

    @Test
    void studyReportWithoutDatesReusesUnboundedAggregations() {
        StudySnapshot study = new StudySnapshot(1L, "Estudo RF22", StudyStatus.EXECUTION,
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 30);
        CandidateMetrics candidates = new CandidateMetrics(
                5L, 4L,
                new CandidateStatusCounts(1L, 1L, 0L, 0L, 0L, 2L, 1L),
                new EligibilityStatusCounts(2L, 2L, 0L));
        ParticipantMetrics participants = new ParticipantMetrics(2L, 2L, 0L, 2L);
        VisitMetrics visits = new VisitMetrics(3L, 1L, 0L, 0L, 2L, 1L);

        when(repository.findStudies(1L)).thenReturn(List.of(study));
        when(repository.aggregateCandidates(1L)).thenReturn(new ScopedMetrics<>(candidates, Map.of(1L, candidates)));
        when(repository.aggregateParticipants(1L, null, null))
                .thenReturn(new ScopedMetrics<>(participants, Map.of(1L, participants)));
        when(repository.aggregateVisits(1L, GENERATED_AT, null, null))
                .thenReturn(new ScopedMetrics<>(visits, Map.of(1L, visits)));

        StudyReport report = service.getStudyReport(1L, null, null);

        assertEquals(GENERATED_AT, report.generatedAt());
        assertEquals(study, report.study());
        assertNull(report.filterStartDate());
        assertNull(report.filterEndDate());
        assertEquals(candidates, report.candidates());
        assertEquals(participants, report.participants());
        assertEquals(visits, report.visits());
    }

    @Test
    void studyReportConvertsFortalezaDatesToUtcBoundsAndSupportsOpenEndedRanges() {
        StudySnapshot study = new StudySnapshot(4L, "Estudo Fuso", StudyStatus.RECRUITMENT,
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 15);
        LocalDate start = LocalDate.of(2027, 3, 1);
        LocalDate end = LocalDate.of(2027, 3, 5);
        Instant expectedStartUtc = Instant.parse("2027-03-01T03:00:00Z");
        Instant expectedEndExclusiveUtc = Instant.parse("2027-03-06T03:00:00Z");

        when(repository.findStudies(4L)).thenReturn(List.of(study));
        when(repository.aggregateCandidates(4L))
                .thenReturn(new ScopedMetrics<>(CandidateMetrics.zero(), Map.of(4L, CandidateMetrics.zero())));
        when(repository.aggregateParticipants(4L, expectedStartUtc, expectedEndExclusiveUtc))
                .thenReturn(new ScopedMetrics<>(ParticipantMetrics.zero(), Map.of(4L, ParticipantMetrics.zero())));
        when(repository.aggregateVisits(4L, GENERATED_AT, expectedStartUtc, expectedEndExclusiveUtc))
                .thenReturn(new ScopedMetrics<>(VisitMetrics.zero(), Map.of(4L, VisitMetrics.zero())));
        when(repository.aggregateParticipants(4L, expectedStartUtc, null))
                .thenReturn(new ScopedMetrics<>(ParticipantMetrics.zero(), Map.of(4L, ParticipantMetrics.zero())));
        when(repository.aggregateVisits(4L, GENERATED_AT, expectedStartUtc, null))
                .thenReturn(new ScopedMetrics<>(VisitMetrics.zero(), Map.of(4L, VisitMetrics.zero())));
        when(repository.aggregateParticipants(4L, null, expectedEndExclusiveUtc))
                .thenReturn(new ScopedMetrics<>(ParticipantMetrics.zero(), Map.of(4L, ParticipantMetrics.zero())));
        when(repository.aggregateVisits(4L, GENERATED_AT, null, expectedEndExclusiveUtc))
                .thenReturn(new ScopedMetrics<>(VisitMetrics.zero(), Map.of(4L, VisitMetrics.zero())));

        StudyReport fullRange = service.getStudyReport(4L, start, end);
        assertEquals(start, fullRange.filterStartDate());
        assertEquals(end, fullRange.filterEndDate());

        StudyReport startOnly = service.getStudyReport(4L, start, null);
        assertEquals(start, startOnly.filterStartDate());
        assertNull(startOnly.filterEndDate());

        StudyReport endOnly = service.getStudyReport(4L, null, end);
        assertNull(endOnly.filterStartDate());
        assertEquals(end, endOnly.filterEndDate());

        verify(repository).aggregateParticipants(4L, expectedStartUtc, expectedEndExclusiveUtc);
        verify(repository).aggregateVisits(4L, GENERATED_AT, expectedStartUtc, expectedEndExclusiveUtc);
        verify(repository).aggregateParticipants(4L, expectedStartUtc, null);
        verify(repository).aggregateVisits(4L, GENERATED_AT, expectedStartUtc, null);
        verify(repository).aggregateParticipants(4L, null, expectedEndExclusiveUtc);
        verify(repository).aggregateVisits(4L, GENERATED_AT, null, expectedEndExclusiveUtc);
    }

    @Test
    void studyReportValidatesStudyIdInvertedPeriodAndMissingStudy() {
        InvalidMonitoringFilterException invalidId = assertThrows(
                InvalidMonitoringFilterException.class, () -> service.getStudyReport(0L, null, null));
        InvalidMonitoringFilterException nullId = assertThrows(
                InvalidMonitoringFilterException.class, () -> service.getStudyReport(null, null, null));
        InvalidMonitoringFilterException invertedPeriod = assertThrows(
                InvalidMonitoringFilterException.class,
                () -> service.getStudyReport(1L, LocalDate.of(2027, 3, 10), LocalDate.of(2027, 3, 9)));

        assertEquals("INVALID_STUDY_ID", invalidId.getCode());
        assertEquals("INVALID_STUDY_ID", nullId.getCode());
        assertEquals("INVALID_REPORT_PERIOD", invertedPeriod.getCode());

        when(repository.findStudies(88L)).thenReturn(List.of());
        assertThrows(ResourceNotFoundException.class, () -> service.getStudyReport(88L, null, null));
        verify(repository).findStudies(88L);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void researcherDashboardFiltersByAllowedStudiesAndEnforcesStudyReadAccess() {
        when(studyAccessService.isCoordinator()).thenReturn(false);
        when(studyAccessService.researcherStudyIds()).thenReturn(List.of());

        MonitoringDashboard empty = service.getDashboard(null);
        assertTrue(empty.studies().isEmpty());
        verifyNoMoreInteractions(repository);

        List<Long> allowedIds = List.of(1L, 3L);
        when(studyAccessService.researcherStudyIds()).thenReturn(allowedIds);
        when(repository.findStudiesByIds(allowedIds)).thenReturn(List.of());
        assertTrue(service.getDashboard(null).studies().isEmpty());

        StudySnapshot study1 = snapshot(1L, StudyStatus.EXECUTION);
        StudySnapshot study3 = snapshot(3L, StudyStatus.RECRUITMENT);
        when(repository.findStudiesByIds(allowedIds)).thenReturn(List.of(study1, study3));
        when(repository.aggregateCandidatesForStudies(allowedIds))
                .thenReturn(new ScopedMetrics<>(CandidateMetrics.zero(), Map.of()));
        when(repository.aggregateParticipantsForStudies(allowedIds, null, null))
                .thenReturn(new ScopedMetrics<>(ParticipantMetrics.zero(), Map.of()));
        when(repository.aggregateVisitsForStudies(allowedIds, GENERATED_AT, null, null))
                .thenReturn(new ScopedMetrics<>(VisitMetrics.zero(), Map.of()));

        MonitoringDashboard scoped = service.getDashboard(null);
        assertEquals(2L, scoped.summary().studies().total());
        assertEquals(2, scoped.studies().size());

        doThrow(new AccessDeniedException("Sem permissão")).when(studyAccessService).requireCanReadStudy(9L);
        assertThrows(AccessDeniedException.class, () -> service.getDashboard(9L));
        assertThrows(AccessDeniedException.class, () -> service.getStudyReport(9L, null, null));
    }

    private static StudySnapshot snapshot(Long id, StudyStatus status) {
        return new StudySnapshot(id, "Estudo " + id, status,
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), 10);
    }
}
