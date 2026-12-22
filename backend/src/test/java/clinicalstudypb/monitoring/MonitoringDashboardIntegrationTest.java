package clinicalstudypb.monitoring;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.monitoring.domain.ParticipantMetrics;
import clinicalstudypb.monitoring.domain.VisitMetrics;
import clinicalstudypb.monitoring.infrastructure.MonitoringMetricsRepository;
import clinicalstudypb.monitoring.infrastructure.MonitoringMetricsRepository.ScopedMetrics;
import clinicalstudypb.studies.domain.Study;
import clinicalstudypb.support.IntegrationTestSupport;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Verifica sobre PostgreSQL real as métricas consolidadas, filtros e permissões do painel de
 * acompanhamento (RF21, T30.2).
 *
 * @author Júlio
 * @since 2026-11-29
 * @version 0.0.1
 */
class MonitoringDashboardIntegrationTest extends IntegrationTestSupport {

    private static final String DASHBOARD_URL = "/api/monitoring/dashboard";
    private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MonitoringMetricsRepository metricsRepository;

    @MockitoBean(name = "monitoringClock")
    private Clock monitoringClock;

    private User researcher;
    private User coordinator;
    private String researcherToken;
    private String otherResearcherToken;
    private String coordinatorToken;
    private String adminToken;
    private String participantToken;

    @BeforeEach
    void prepareUsers() throws Exception {
        when(monitoringClock.instant()).thenReturn(NOW);
        researcher = saveUser("Helena Pesquisadora", "monitoring.researcher@test.local", UserRole.RESEARCHER);
        User otherResearcher = saveUser(
                "Marcos Pesquisador", "monitoring.other.researcher@test.local", UserRole.RESEARCHER);
        coordinator = saveUser("Carla Coordenadora", "monitoring.coordinator@test.local", UserRole.COORDINATOR);
        User admin = saveUser("Admin Sistema", "monitoring.admin@test.local", UserRole.ADMINISTRATOR);
        User participantUser = saveUser("Ana Paciente", "monitoring.ana@clinicalstudypb.test", UserRole.PARTICIPANT);
        researcherToken = tokenFor(researcher.getEmail());
        otherResearcherToken = tokenFor(otherResearcher.getEmail());
        coordinatorToken = tokenFor(coordinator.getEmail());
        adminToken = tokenFor(admin.getEmail());
        participantToken = tokenFor(participantUser.getEmail());
    }

    @Test
    void emptyDatabaseReturnsValidZerosAndEmptyStudiesList() throws Exception {
        getDashboard(researcherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt").value(NOW.toString()))
                .andExpect(jsonPath("$.studyId").doesNotExist())
                .andExpect(jsonPath("$.summary.studies.total").value(0))
                .andExpect(jsonPath("$.summary.studies.planning").value(0))
                .andExpect(jsonPath("$.summary.studies.recruitment").value(0))
                .andExpect(jsonPath("$.summary.studies.execution").value(0))
                .andExpect(jsonPath("$.summary.studies.closed").value(0))
                .andExpect(jsonPath("$.summary.studies.cancelled").value(0))
                .andExpect(jsonPath("$.summary.candidates.total").value(0))
                .andExpect(jsonPath("$.summary.candidates.distinctPeople").value(0))
                .andExpect(jsonPath("$.summary.candidates.byStatus.invited").value(0))
                .andExpect(jsonPath("$.summary.candidates.byStatus.included").value(0))
                .andExpect(jsonPath("$.summary.candidates.byEligibility.eligible").value(0))
                .andExpect(jsonPath("$.summary.participants.total").value(0))
                .andExpect(jsonPath("$.summary.participants.active").value(0))
                .andExpect(jsonPath("$.summary.participants.withdrawn").value(0))
                .andExpect(jsonPath("$.summary.participants.distinctPeople").value(0))
                .andExpect(jsonPath("$.summary.visits.total").value(0))
                .andExpect(jsonPath("$.summary.visits.pending").value(0))
                .andExpect(jsonPath("$.summary.visits.overduePending").value(0))
                .andExpect(jsonPath("$.studies", empty()));
    }

    @Test
    void aggregatesRealMetricsAcrossStudiesAndSupportsStudyFilter() throws Exception {
        Long study1 = insertStudy("Estudo Execução", "EXECUTION", 20);
        Long study2 = insertStudy("Estudo Recrutamento", "RECRUITMENT", 10);
        Long study3 = insertStudy("Estudo Planejamento", "PLANNING", 5);
        Long study4 = insertStudy("Estudo Encerrado", "CLOSED", 5);
        Long study5 = insertStudy("Estudo Cancelado", "CANCELLED", 5);

        User ana = userRepository.findByEmailIgnoreCase("monitoring.ana@clinicalstudypb.test").orElseThrow();
        User bruno = saveUser("Bruno Lima", "monitoring.bruno@test.local", UserRole.PARTICIPANT);
        User carla = saveUser("Carla Dias", "monitoring.carla@test.local", UserRole.PARTICIPANT);
        User davi = saveUser("Davi Rocha", "monitoring.davi@test.local", UserRole.PARTICIPANT);
        User eva = saveUser("Eva Melo", "monitoring.eva@test.local", UserRole.PARTICIPANT);
        User fabio = saveUser("Fabio Alves", "monitoring.fabio@test.local", UserRole.PARTICIPANT);
        User gabi = saveUser("Gabi Nunes", "monitoring.gabi@test.local", UserRole.PARTICIPANT);
        User hugo = saveUser("Hugo Silva", "monitoring.hugo@test.local", UserRole.PARTICIPANT);
        User iris = saveUser("Iris Costa", "monitoring.iris@test.local", UserRole.PARTICIPANT);
        setActivationPending(ana.getId(), true);

        // Estudo 1: cobre os 7 estados de candidatura e os 3 de elegibilidade, mais pessoa recadastrada.
        insertCandidate(study1, ana, "PENDING", false);
        insertCandidate(study1, bruno, "PENDING", false);
        insertCandidate(study1, carla, "INELIGIBLE", false);
        insertCandidate(study1, davi, "ELIGIBLE", false);
        Long evaCand = insertCandidate(study1, eva, "ELIGIBLE", false);
        insertConsent(evaCand, "GRANTED", false);
        Long fabioCand = insertCandidate(study1, fabio, "ELIGIBLE", false);
        insertConsent(fabioCand, "DECLINED", false);
        Long gabiCand1 = insertCandidate(study1, gabi, "ELIGIBLE", false);
        insertConsent(gabiCand1, "GRANTED", true);
        Long hugoCand = insertCandidate(study1, hugo, "ELIGIBLE", false);
        insertConsent(hugoCand, "GRANTED", true);
        insertCandidate(study1, bruno, "ELIGIBLE", true);

        Long gabiPart1 = insertActiveParticipant(study1, gabiCand1);
        Long hugoPart = insertWithdrawnParticipant(study1, hugoCand);

        Long s1v1 = insertPlannedVisit(study1, 1, "Inicial");
        Long s1v2 = insertPlannedVisit(study1, 2, "Retorno");
        Long s1v3 = insertPlannedVisit(study1, 3, "Exame");
        Long s1v4 = insertPlannedVisit(study1, 4, "Acompanhamento");
        Long s1v5 = insertPlannedVisit(study1, 5, "Encerramento");
        insertVisit(study1, gabiPart1, s1v1, "2027-01-10T12:00:00Z", "DONE");
        insertVisit(study1, gabiPart1, s1v2, "2027-02-01T12:00:00Z", "ABSENT");
        insertVisit(study1, gabiPart1, s1v2, "2027-02-05T12:00:00Z", "CANCELLED");
        insertVisit(study1, gabiPart1, s1v3, "2027-04-01T12:00:00Z", "SCHEDULED");
        insertVisit(study1, gabiPart1, s1v4, NOW.toString(), "SCHEDULED");
        insertVisit(study1, gabiPart1, s1v5, "2027-03-10T12:00:00Z", "SCHEDULED");
        insertVisit(study1, hugoPart, s1v1, "2027-04-10T12:00:00Z", "CANCELLED");

        // Estudo 2: reutiliza Gabi (mesma pessoa em dois estudos) e inclui candidatura cancelada inelegível.
        Long gabiCand2 = insertCandidate(study2, gabi, "ELIGIBLE", false);
        insertConsent(gabiCand2, "GRANTED", true);
        insertCandidate(study2, iris, "INELIGIBLE", true);
        Long gabiPart2 = insertActiveParticipant(study2, gabiCand2);
        Long s2v1 = insertPlannedVisit(study2, 1, "Triagem");
        insertVisit(study2, gabiPart2, s2v1, "2027-03-14T12:00:00Z", "SCHEDULED");

        getDashboard(researcherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt").value(NOW.toString()))
                .andExpect(jsonPath("$.studyId").doesNotExist())
                .andExpect(jsonPath("$.summary.studies.total").value(5))
                .andExpect(jsonPath("$.summary.studies.planning").value(1))
                .andExpect(jsonPath("$.summary.studies.recruitment").value(1))
                .andExpect(jsonPath("$.summary.studies.execution").value(1))
                .andExpect(jsonPath("$.summary.studies.closed").value(1))
                .andExpect(jsonPath("$.summary.studies.cancelled").value(1))
                .andExpect(jsonPath("$.summary.candidates.total").value(11))
                .andExpect(jsonPath("$.summary.candidates.distinctPeople").value(9))
                .andExpect(jsonPath("$.summary.candidates.byStatus.invited").value(1))
                .andExpect(jsonPath("$.summary.candidates.byStatus.active").value(2))
                .andExpect(jsonPath("$.summary.candidates.byStatus.consentPending").value(1))
                .andExpect(jsonPath("$.summary.candidates.byStatus.granted").value(1))
                .andExpect(jsonPath("$.summary.candidates.byStatus.declined").value(1))
                .andExpect(jsonPath("$.summary.candidates.byStatus.included").value(3))
                .andExpect(jsonPath("$.summary.candidates.byStatus.cancelled").value(2))
                .andExpect(jsonPath("$.summary.candidates.byEligibility.pending").value(2))
                .andExpect(jsonPath("$.summary.candidates.byEligibility.eligible").value(6))
                .andExpect(jsonPath("$.summary.candidates.byEligibility.ineligible").value(1))
                .andExpect(jsonPath("$.summary.participants.total").value(3))
                .andExpect(jsonPath("$.summary.participants.active").value(2))
                .andExpect(jsonPath("$.summary.participants.withdrawn").value(1))
                .andExpect(jsonPath("$.summary.participants.distinctPeople").value(2))
                .andExpect(jsonPath("$.summary.visits.total").value(8))
                .andExpect(jsonPath("$.summary.visits.done").value(1))
                .andExpect(jsonPath("$.summary.visits.absent").value(1))
                .andExpect(jsonPath("$.summary.visits.cancelled").value(2))
                .andExpect(jsonPath("$.summary.visits.pending").value(4))
                .andExpect(jsonPath("$.summary.visits.overduePending").value(3))
                .andExpect(jsonPath("$.studies", hasSize(5)))
                .andExpect(jsonPath("$.studies[*].studyId").value(contains(
                        study1.intValue(), study2.intValue(), study3.intValue(),
                        study4.intValue(), study5.intValue())))
                .andExpect(jsonPath("$.studies[0].studyStatus").value("EXECUTION"))
                .andExpect(jsonPath("$.studies[0].candidates.total").value(9))
                .andExpect(jsonPath("$.studies[0].candidates.distinctPeople").value(8))
                .andExpect(jsonPath("$.studies[0].participants.total").value(2))
                .andExpect(jsonPath("$.studies[0].participants.active").value(1))
                .andExpect(jsonPath("$.studies[0].participants.withdrawn").value(1))
                .andExpect(jsonPath("$.studies[0].visits.total").value(7))
                .andExpect(jsonPath("$.studies[0].visits.overduePending").value(2))
                .andExpect(jsonPath("$.studies[2].candidates.total").value(0))
                .andExpect(jsonPath("$.studies[2].participants.total").value(0))
                .andExpect(jsonPath("$.studies[2].visits.total").value(0));

        getDashboard(coordinatorToken, study2.toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.studyId").value(study2))
                .andExpect(jsonPath("$.summary.studies.total").value(1))
                .andExpect(jsonPath("$.summary.studies.recruitment").value(1))
                .andExpect(jsonPath("$.summary.studies.execution").value(0))
                .andExpect(jsonPath("$.summary.candidates.total").value(2))
                .andExpect(jsonPath("$.summary.candidates.byStatus.included").value(1))
                .andExpect(jsonPath("$.summary.candidates.byStatus.cancelled").value(1))
                .andExpect(jsonPath("$.summary.candidates.byEligibility.ineligible").value(0))
                .andExpect(jsonPath("$.summary.participants.total").value(1))
                .andExpect(jsonPath("$.summary.visits.total").value(1))
                .andExpect(jsonPath("$.summary.visits.overduePending").value(1))
                .andExpect(jsonPath("$.studies", hasSize(1)))
                .andExpect(jsonPath("$.studies[0].studyId").value(study2))
                .andExpect(jsonPath("$.studies[0].studyTitle").value("Estudo Recrutamento"));
    }

    @Test
    void rejectsInvalidFiltersAndUnknownStudiesWhileEnforcingRoles() throws Exception {
        Long studyId = insertStudy("Estudo Acesso", "RECRUITMENT", 10);

        getDashboard(researcherToken, "0")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_STUDY_ID"));
        getDashboard(researcherToken, "-4")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_STUDY_ID"));
        getDashboard(researcherToken, "abc")
                .andExpect(status().isBadRequest());
        getDashboard(researcherToken, String.valueOf(studyId + 100000L))
                .andExpect(status().isNotFound());

        getDashboard(otherResearcherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.studies.total").value(0))
                .andExpect(jsonPath("$.studies", empty()));
        getDashboard(otherResearcherToken, studyId.toString()).andExpect(status().isForbidden());
        getDashboard(coordinatorToken).andExpect(status().isOk());
        getDashboard(adminToken).andExpect(status().isForbidden());
        getDashboard(adminToken, studyId.toString()).andExpect(status().isForbidden());
        getDashboard(participantToken).andExpect(status().isForbidden());
        getDashboard(participantToken, studyId.toString()).andExpect(status().isForbidden());
        mockMvc.perform(get(DASHBOARD_URL)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(DASHBOARD_URL).header(HttpHeaders.AUTHORIZATION, "Bearer token-invalido"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void emptyDatabaseWithStudyFilterReturnsNotFoundAndFilteredEmptyStudyReturnsZeros() throws Exception {
        getDashboard(researcherToken, "1").andExpect(status().isNotFound());

        Long emptyStudy = insertStudy("Estudo Sem Registros", "PLANNING", 15);
        getDashboard(coordinatorToken, emptyStudy.toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.studyId").value(emptyStudy))
                .andExpect(jsonPath("$.summary.studies.total").value(1))
                .andExpect(jsonPath("$.summary.studies.planning").value(1))
                .andExpect(jsonPath("$.summary.candidates.total").value(0))
                .andExpect(jsonPath("$.summary.candidates.distinctPeople").value(0))
                .andExpect(jsonPath("$.summary.participants.total").value(0))
                .andExpect(jsonPath("$.summary.participants.active").value(0))
                .andExpect(jsonPath("$.summary.participants.withdrawn").value(0))
                .andExpect(jsonPath("$.summary.participants.distinctPeople").value(0))
                .andExpect(jsonPath("$.summary.visits.total").value(0))
                .andExpect(jsonPath("$.summary.visits.pending").value(0))
                .andExpect(jsonPath("$.summary.visits.overduePending").value(0))
                .andExpect(jsonPath("$.studies", hasSize(1)))
                .andExpect(jsonPath("$.studies[0].studyId").value(emptyStudy))
                .andExpect(jsonPath("$.studies[0].studyTitle").value("Estudo Sem Registros"))
                .andExpect(jsonPath("$.studies[0].candidates.total").value(0))
                .andExpect(jsonPath("$.studies[0].participants.total").value(0))
                .andExpect(jsonPath("$.studies[0].visits.total").value(0));
    }

    @Test
    void enforcesCandidatePrecedenceCrossStudyDistinctActiveWithdrawnAndOverdueMicrosecondBoundary()
            throws Exception {
        Long studyA = insertStudy("Estudo A Fronteira", "EXECUTION", 10);
        Long studyB = insertStudy("Estudo B Fronteira", "EXECUTION", 10);

        User sharedPerson = saveUser("Pessoa Compartilhada", "shared.person@test.local", UserRole.PARTICIPANT);
        User invitedEligible = saveUser("Convidada Elegível", "invited.eligible@test.local", UserRole.PARTICIPANT);
        User cancelledWithConsent = saveUser("Cancelado Consentido", "cancel.consent@test.local", UserRole.PARTICIPANT);
        setActivationPending(invitedEligible.getId(), true);

        Long candA = insertCandidate(studyA, sharedPerson, "ELIGIBLE", false);
        insertConsent(candA, "GRANTED", true);
        Long partActiveA = insertActiveParticipant(studyA, candA);

        Long candB = insertCandidate(studyB, sharedPerson, "ELIGIBLE", false);
        insertConsent(candB, "GRANTED", true);
        insertWithdrawnParticipant(studyB, candB);

        // Convidada pendente de ativação mas já marcada como ELIGIBLE -> entra em invited (não consentPending)
        insertCandidate(studyA, invitedEligible, "ELIGIBLE", false);
        // Cancelado mesmo tendo consentimento GRANTED -> entra em cancelled e sai de byEligibility
        Long cancelledCand = insertCandidate(studyA, cancelledWithConsent, "ELIGIBLE", true);
        insertConsent(cancelledCand, "GRANTED", false);

        Long pv1 = insertPlannedVisit(studyA, 1, "Antes");
        Long pv2 = insertPlannedVisit(studyA, 2, "Exato");
        Long pv3 = insertPlannedVisit(studyA, 3, "Depois");
        Long pv4 = insertPlannedVisit(studyA, 4, "FinalizadaPassada");
        insertVisit(studyA, partActiveA, pv1, NOW.minusNanos(1_000).toString(), "SCHEDULED");
        insertVisit(studyA, partActiveA, pv2, NOW.toString(), "SCHEDULED");
        insertVisit(studyA, partActiveA, pv3, NOW.plusNanos(1_000).toString(), "SCHEDULED");
        insertVisit(studyA, partActiveA, pv4, NOW.minusSeconds(3600).toString(), "DONE");

        getDashboard(researcherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.candidates.total").value(4))
                .andExpect(jsonPath("$.summary.candidates.distinctPeople").value(3))
                .andExpect(jsonPath("$.summary.candidates.byStatus.invited").value(1))
                .andExpect(jsonPath("$.summary.candidates.byStatus.consentPending").value(0))
                .andExpect(jsonPath("$.summary.candidates.byStatus.granted").value(0))
                .andExpect(jsonPath("$.summary.candidates.byStatus.included").value(2))
                .andExpect(jsonPath("$.summary.candidates.byStatus.cancelled").value(1))
                .andExpect(jsonPath("$.summary.candidates.byEligibility.eligible").value(3))
                .andExpect(jsonPath("$.summary.participants.total").value(2))
                .andExpect(jsonPath("$.summary.participants.active").value(1))
                .andExpect(jsonPath("$.summary.participants.withdrawn").value(1))
                .andExpect(jsonPath("$.summary.participants.distinctPeople").value(1))
                .andExpect(jsonPath("$.summary.visits.total").value(4))
                .andExpect(jsonPath("$.summary.visits.done").value(1))
                .andExpect(jsonPath("$.summary.visits.pending").value(3))
                .andExpect(jsonPath("$.summary.visits.overduePending").value(2));
    }

    @Test
    void repositoryTimeWindowsApplyHalfOpenIntervalsForParticipantsAndVisits() {
        Long studyA = insertStudy("Estudo Janela A", "EXECUTION", 10);
        Long studyB = insertStudy("Estudo Janela B", "EXECUTION", 10);
        User p1User = saveUser("Janela Um", "janela1@test.local", UserRole.PARTICIPANT);
        User p2User = saveUser("Janela Dois", "janela2@test.local", UserRole.PARTICIPANT);

        Long c1 = insertCandidate(studyA, p1User, "ELIGIBLE", false);
        Long c2 = insertCandidate(studyB, p2User, "ELIGIBLE", false);
        Instant tStart = Instant.parse("2027-02-01T00:00:00Z");
        Instant tEnd = Instant.parse("2027-03-01T00:00:00Z");

        Long partA = jdbc.queryForObject(
                "INSERT INTO participants (study_id, candidate_id, included_by, included_at, status) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class, studyA, c1, coordinator.getId(), Timestamp.from(tStart));
        Long partB = jdbc.queryForObject(
                "INSERT INTO participants (study_id, candidate_id, included_by, included_at, status) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class, studyB, c2, coordinator.getId(), Timestamp.from(tEnd));

        ScopedMetrics<ParticipantMetrics> globalWindow = metricsRepository.aggregateParticipants(null, tStart, tEnd);
        assertEquals(1L, globalWindow.summary().total());
        assertEquals(1L, globalWindow.byStudy().get(studyA).total());
        assertEquals(null, globalWindow.byStudy().get(studyB));

        ScopedMetrics<ParticipantMetrics> filteredWindow = metricsRepository.aggregateParticipants(
                studyB, tStart, tEnd);
        assertEquals(0L, filteredWindow.summary().total());

        Long pvA = insertPlannedVisit(studyA, 1, "Visita Janela A");
        Long pvB = insertPlannedVisit(studyB, 1, "Visita Janela B");
        insertVisit(studyA, partA, pvA, tStart.toString(), "SCHEDULED");
        insertVisit(studyB, partB, pvB, tEnd.toString(), "DONE");

        ScopedMetrics<VisitMetrics> globalVisits = metricsRepository.aggregateVisits(null, NOW, tStart, tEnd);
        assertEquals(1L, globalVisits.summary().total());
        assertEquals(1L, globalVisits.summary().overduePending());
        assertEquals(1L, globalVisits.byStudy().get(studyA).total());

        ScopedMetrics<VisitMetrics> filteredVisits = metricsRepository.aggregateVisits(studyB, NOW, tStart, tEnd);
        assertEquals(0L, filteredVisits.summary().total());
    }

    @Test
    void swaggerOpenApiExposesMonitoringDashboardEndpoint() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/monitoring/dashboard'].get").exists());
    }

    private ResultActions getDashboard(String token) throws Exception {
        return mockMvc.perform(get(DASHBOARD_URL)
                .header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions getDashboard(String token, String studyId) throws Exception {
        return mockMvc.perform(get(DASHBOARD_URL)
                .queryParam("studyId", studyId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private Long insertStudy(String title, String status, int limit) {
        Long id = studyRepository.save(new Study(title, "Objetivo de " + title, researcher.getId(),
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), limit)).getId();
        jdbc.update("UPDATE studies SET status = ? WHERE id = ?", status, id);
        return id;
    }

    private void setActivationPending(Long userId, boolean pending) {
        jdbc.update("UPDATE users SET active = ?, activation_pending = ? WHERE id = ?", !pending, pending, userId);
    }

    private Long insertCandidate(Long studyId, User account, String eligibilityStatus, boolean cancelled) {
        return jdbc.queryForObject(
                "INSERT INTO candidates (study_id, name, name_key, age, eligibility_status, email, phone, user_id, "
                        + "cancellation_reason, cancelled_at, cancelled_by_user_id) "
                        + "VALUES (?, ?, ?, 35, ?, ?, '(83) 99999-0000', ?, ?, ?, ?) RETURNING id",
                Long.class,
                studyId,
                account.getName(),
                account.getName().toLowerCase(java.util.Locale.ROOT),
                eligibilityStatus,
                account.getEmail(),
                account.getId(),
                cancelled ? "Desistência prévia" : null,
                cancelled ? ts("2026-11-10T10:00:00Z") : null,
                cancelled ? coordinator.getId() : null);
    }

    private void insertConsent(Long candidateId, String status, boolean locked) {
        jdbc.update("INSERT INTO simulated_consents (candidate_id, status, recorded_at, locked_after_inclusion) "
                + "VALUES (?, ?, ?, ?)",
                candidateId, status, ts("2026-11-05T12:00:00Z"), locked);
    }

    private Long insertActiveParticipant(Long studyId, Long candidateId) {
        return jdbc.queryForObject(
                "INSERT INTO participants (study_id, candidate_id, included_by, included_at, status) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class, studyId, candidateId, coordinator.getId(), ts("2026-11-12T12:00:00Z"));
    }

    private Long insertWithdrawnParticipant(Long studyId, Long candidateId) {
        return jdbc.queryForObject(
                "INSERT INTO participants (study_id, candidate_id, included_by, included_at, status, "
                        + "withdrawal_reason, withdrawn_at, withdrawn_by_user_id, withdrawal_cancelled_visit_count) "
                        + "VALUES (?, ?, ?, ?, 'WITHDRAWN', 'Mudou de estado', ?, ?, 1) RETURNING id",
                Long.class, studyId, candidateId, coordinator.getId(), ts("2026-11-12T12:00:00Z"),
                ts("2027-02-15T12:00:00Z"), coordinator.getId());
    }

    private Long insertPlannedVisit(Long studyId, int position, String name) {
        return jdbc.queryForObject("INSERT INTO planned_visits (study_id, name, planned_date, position) "
                + "VALUES (?, ?, '2027-06-01', ?) RETURNING id", Long.class, studyId, name, position);
    }

    private void insertVisit(Long studyId, Long participantId, Long plannedVisitId, String scheduledAt, String status) {
        boolean finalStatus = !"SCHEDULED".equals(status);
        jdbc.update("INSERT INTO scheduled_visits (study_id, participant_id, planned_visit_id, scheduled_at, status, "
                + "created_by_user_id, created_at, outcome_by_user_id, outcome_at, outcome_note, version) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                studyId, participantId, plannedVisitId, ts(scheduledAt), status, coordinator.getId(),
                ts("2026-11-15T12:00:00Z"), finalStatus ? coordinator.getId() : null,
                finalStatus ? ts("2027-02-20T12:00:00Z") : null,
                "CANCELLED".equals(status) ? "Cancelada no teste" : null, finalStatus ? 1 : 0);
    }

    private static Timestamp ts(String instant) {
        return Timestamp.from(Instant.parse(instant));
    }
}
