package clinicalstudypb.monitoring;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.studies.domain.Study;
import clinicalstudypb.support.IntegrationTestSupport;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Verifica sobre PostgreSQL real o relatório simplificado do estudo e sua exportação CSV segura
 * (RF22, T31.1): consistência matemática com RF21, filtros de período em America/Fortaleza,
 * proteção contra formula injection, ausência de dados nominais e regras de acesso.
 *
 * @author Júlio
 * @since 2026-11-29
 * @version 0.0.1
 */
class StudyReportIntegrationTest extends IntegrationTestSupport {

    private static final String REPORT_URL = "/api/studies/{studyId}/report";
    private static final String REPORT_CSV_URL = "/api/studies/{studyId}/report.csv";
    private static final String DASHBOARD_URL = "/api/monitoring/dashboard";
    private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

    @Autowired
    private JdbcTemplate jdbc;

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
        researcher = saveUser("Helena Pesquisadora", "report.researcher@test.local", UserRole.RESEARCHER);
        User otherResearcher = saveUser(
                "Marcos Pesquisador", "report.other.researcher@test.local", UserRole.RESEARCHER);
        coordinator = saveUser("Carla Coordenadora", "report.coordinator@test.local", UserRole.COORDINATOR);
        User admin = saveUser("Admin Sistema", "report.admin@test.local", UserRole.ADMINISTRATOR);
        User participantUser = saveUser(
                "Ana Participante Sigilosa", "report.ana@clinicalstudypb.test", UserRole.PARTICIPANT);
        researcherToken = tokenFor(researcher.getEmail());
        otherResearcherToken = tokenFor(otherResearcher.getEmail());
        coordinatorToken = tokenFor(coordinator.getEmail());
        adminToken = tokenFor(admin.getEmail());
        participantToken = tokenFor(participantUser.getEmail());
    }

    @Test
    void reportAndCsvMatchDashboardWithoutPeriodFilterAndExcludeNominalNames() throws Exception {
        Long studyId = insertStudy("Estudo Cardiologia", "EXECUTION", 25);
        User ana = userRepository.findByEmailIgnoreCase("report.ana@clinicalstudypb.test").orElseThrow();
        User bruno = saveUser("Bruno Nome Secreto", "report.bruno@test.local", UserRole.PARTICIPANT);
        User carla = saveUser("Carla Sigilosa", "report.carla@test.local", UserRole.PARTICIPANT);
        User davi = saveUser("Davi Reservado", "report.davi@test.local", UserRole.PARTICIPANT);
        setActivationPending(davi.getId(), true);

        Long anaCand = insertCandidate(studyId, ana, "ELIGIBLE", false);
        insertConsent(anaCand, "GRANTED", true);
        Long brunoCand = insertCandidate(studyId, bruno, "ELIGIBLE", false);
        insertConsent(brunoCand, "GRANTED", true);
        insertCandidate(studyId, carla, "INELIGIBLE", true);
        insertCandidate(studyId, davi, "PENDING", false);

        Long anaPart = insertActiveParticipant(studyId, anaCand, "2027-03-01T14:00:00Z");
        Long brunoPart = insertWithdrawnParticipant(studyId, brunoCand, "2027-03-05T14:00:00Z");

        Long pv1 = insertPlannedVisit(studyId, 1, "Inicial");
        Long pv2 = insertPlannedVisit(studyId, 2, "Retorno");
        Long pv3 = insertPlannedVisit(studyId, 3, "Exame");
        insertVisit(studyId, anaPart, pv1, "2027-03-02T12:00:00Z", "DONE");
        insertVisit(studyId, anaPart, pv2, "2027-03-10T12:00:00Z", "SCHEDULED");
        insertVisit(studyId, anaPart, pv3, "2027-04-01T12:00:00Z", "SCHEDULED");
        insertVisit(studyId, brunoPart, pv1, "2027-03-08T12:00:00Z", "CANCELLED");

        String dashboardBody = mockMvc.perform(get(DASHBOARD_URL)
                        .queryParam("studyId", studyId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String reportBody = getReport(studyId, coordinatorToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt").value(NOW.toString()))
                .andExpect(jsonPath("$.studyId").value(studyId))
                .andExpect(jsonPath("$.studyTitle").value("Estudo Cardiologia"))
                .andExpect(jsonPath("$.studyStatus").value("EXECUTION"))
                .andExpect(jsonPath("$.studyStartDate").value("2027-01-01"))
                .andExpect(jsonPath("$.studyEndDate").value("2027-12-31"))
                .andExpect(jsonPath("$.participantLimit").value(25))
                .andExpect(jsonPath("$.filterStartDate").doesNotExist())
                .andExpect(jsonPath("$.filterEndDate").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        JsonNode dashboardStudy = objectMapper.readTree(dashboardBody).path("studies").get(0);
        JsonNode reportJson = objectMapper.readTree(reportBody);
        assertEquals(dashboardStudy.path("candidates"), reportJson.path("candidates"));
        assertEquals(dashboardStudy.path("participants"), reportJson.path("participants"));
        assertEquals(dashboardStudy.path("visits"), reportJson.path("visits"));

        String csvBody = getReportCsv(studyId, researcherToken)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("text/csv")))
                .andExpect(header().string(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"relatorio-estudo-" + studyId + ".csv\""))
                .andReturn().getResponse().getContentAsString();

        assertTrue(csvBody.startsWith("secao,indicador,valor\n"));
        assertTrue(csvBody.contains("estudo,studyId," + studyId + "\n"));
        assertTrue(csvBody.contains("estudo,studyTitle,Estudo Cardiologia\n"));
        assertTrue(csvBody.contains("filtro,filterStartDate,\n"));
        assertTrue(csvBody.contains("filtro,filterEndDate,\n"));
        assertTrue(csvBody.contains("filtro,generatedAt," + NOW + "\n"));
        assertTrue(csvBody.contains("candidatos,total,4\n"));
        assertTrue(csvBody.contains("candidatos,cancelled,1\n"));
        assertTrue(csvBody.contains("candidatos,eligibilityIneligible,0\n"));
        assertTrue(csvBody.contains("participantes,total,2\n"));
        assertTrue(csvBody.contains("participantes,active,1\n"));
        assertTrue(csvBody.contains("participantes,withdrawn,1\n"));
        assertTrue(csvBody.contains("visitas,total,4\n"));
        assertTrue(csvBody.contains("visitas,pending,2\n"));
        assertTrue(csvBody.contains("visitas,overduePending,1\n"));

        for (String forbiddenName : new String[] {
            "Ana Participante Sigilosa", "Bruno Nome Secreto", "Carla Sigilosa", "Davi Reservado"
        }) {
            assertFalse(reportBody.contains(forbiddenName));
            assertFalse(csvBody.contains(forbiddenName));
        }
    }

    @Test
    void periodFilterUsesFortalezaBoundariesAndKeepsCandidatesConsolidated() throws Exception {
        Long emptyStudy = insertStudy("Estudo Vazio", "PLANNING", 10);
        getReport(emptyStudy, researcherToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates.total").value(0))
                .andExpect(jsonPath("$.participants.total").value(0))
                .andExpect(jsonPath("$.visits.total").value(0));

        Long studyId = insertStudy("Estudo Fuso Horário", "EXECUTION", 20);
        User p1User = saveUser("Paciente Um", "report.p1@test.local", UserRole.PARTICIPANT);
        User p2User = saveUser("Paciente Dois", "report.p2@test.local", UserRole.PARTICIPANT);
        User p3User = saveUser("Paciente Tres", "report.p3@test.local", UserRole.PARTICIPANT);

        Long c1 = insertCandidate(studyId, p1User, "ELIGIBLE", false);
        Long c2 = insertCandidate(studyId, p2User, "ELIGIBLE", false);
        Long c3 = insertCandidate(studyId, p3User, "ELIGIBLE", false);
        insertConsent(c1, "GRANTED", true);
        insertConsent(c2, "GRANTED", true);
        insertConsent(c3, "GRANTED", true);

        // 02:59:59Z = 2027-02-28 23:59:59-03 | 03:00:00Z = 2027-03-01 00:00:00-03
        Long part1 = insertActiveParticipant(studyId, c1, "2027-03-01T02:59:59Z");
        Long part2 = insertActiveParticipant(studyId, c2, "2027-03-01T03:00:00Z");
        Long part3 = insertWithdrawnParticipant(studyId, c3, "2027-03-02T03:00:00Z");

        Long pv1 = insertPlannedVisit(studyId, 1, "Visita 1");
        insertVisit(studyId, part1, pv1, "2027-03-09T02:59:59Z", "DONE");
        insertVisit(studyId, part2, pv1, "2027-03-09T03:00:00Z", "SCHEDULED");
        insertVisit(studyId, part3, pv1, "2027-03-10T03:00:00Z", "CANCELLED");

        mockMvc.perform(get(REPORT_URL, studyId)
                        .queryParam("startDate", "2027-03-01")
                        .queryParam("endDate", "2027-03-01")
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterStartDate").value("2027-03-01"))
                .andExpect(jsonPath("$.filterEndDate").value("2027-03-01"))
                .andExpect(jsonPath("$.candidates.total").value(3))
                .andExpect(jsonPath("$.participants.total").value(1))
                .andExpect(jsonPath("$.participants.active").value(1))
                .andExpect(jsonPath("$.visits.total").value(0));

        mockMvc.perform(get(REPORT_URL, studyId)
                        .queryParam("startDate", "2027-03-09")
                        .queryParam("endDate", "2027-03-09")
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.candidates.total").value(3))
                .andExpect(jsonPath("$.participants.total").value(0))
                .andExpect(jsonPath("$.visits.total").value(1))
                .andExpect(jsonPath("$.visits.pending").value(1))
                .andExpect(jsonPath("$.visits.overduePending").value(1));

        mockMvc.perform(get(REPORT_URL, studyId)
                        .queryParam("startDate", "2027-03-02")
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterStartDate").value("2027-03-02"))
                .andExpect(jsonPath("$.filterEndDate").doesNotExist())
                .andExpect(jsonPath("$.participants.total").value(1))
                .andExpect(jsonPath("$.participants.withdrawn").value(1))
                .andExpect(jsonPath("$.visits.total").value(3));

        mockMvc.perform(get(REPORT_URL, studyId)
                        .queryParam("endDate", "2027-03-01")
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterStartDate").doesNotExist())
                .andExpect(jsonPath("$.filterEndDate").value("2027-03-01"))
                .andExpect(jsonPath("$.participants.total").value(2))
                .andExpect(jsonPath("$.visits.total").value(0));
    }

    @Test
    void csvEndpointSanitizesFormulaTitleWithSpecialCharacters() throws Exception {
        Long studyId = insertStudy("=CMD|' /C calc'!A0, \"teste\"", "RECRUITMENT", 12);

        String csvBody = getReportCsv(studyId, coordinatorToken)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString("text/csv")))
                .andExpect(header().string(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"relatorio-estudo-" + studyId + ".csv\""))
                .andReturn().getResponse().getContentAsString();

        assertTrue(csvBody.contains("estudo,studyTitle,\"'=CMD|' /C calc'!A0, \"\"teste\"\"\"\n"));
    }

    @Test
    void enforcesPeriodValidationMissingStudyAndRoleMatrixOnJsonAndCsv() throws Exception {
        Long studyId = insertStudy("Estudo Permissões", "RECRUITMENT", 10);

        for (String endpoint : new String[] {REPORT_URL, REPORT_CSV_URL}) {
            mockMvc.perform(get(endpoint, studyId)
                            .queryParam("startDate", "2027-03-10")
                            .queryParam("endDate", "2027-03-09")
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("INVALID_REPORT_PERIOD"));

            mockMvc.perform(get(endpoint, 0L)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_STUDY_ID"));

            mockMvc.perform(get(endpoint, studyId)
                            .queryParam("startDate", "invalida")
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                    .andExpect(status().isBadRequest());

            mockMvc.perform(get(endpoint, studyId + 100000L)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                    .andExpect(status().isNotFound());

            mockMvc.perform(get(endpoint, studyId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherToken)))
                    .andExpect(status().isOk());
            mockMvc.perform(get(endpoint, studyId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                    .andExpect(status().isOk());
            mockMvc.perform(get(endpoint, studyId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(otherResearcherToken)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(endpoint, studyId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(endpoint, studyId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(endpoint, studyId))
                    .andExpect(status().isUnauthorized());
        }

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/studies/{studyId}/report'].get").exists())
                .andExpect(jsonPath("$.paths['/api/studies/{studyId}/report.csv'].get").exists());
    }

    private ResultActions getReport(Long studyId, String token) throws Exception {
        return mockMvc.perform(get(REPORT_URL, studyId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions getReportCsv(Long studyId, String token) throws Exception {
        return mockMvc.perform(get(REPORT_CSV_URL, studyId)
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
                account.getName().toLowerCase(Locale.ROOT),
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

    private Long insertActiveParticipant(Long studyId, Long candidateId, String includedAt) {
        return jdbc.queryForObject(
                "INSERT INTO participants (study_id, candidate_id, included_by, included_at, status) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class, studyId, candidateId, coordinator.getId(), ts(includedAt));
    }

    private Long insertWithdrawnParticipant(Long studyId, Long candidateId, String includedAt) {
        return jdbc.queryForObject(
                "INSERT INTO participants (study_id, candidate_id, included_by, included_at, status, "
                        + "withdrawal_reason, withdrawn_at, withdrawn_by_user_id, withdrawal_cancelled_visit_count) "
                        + "VALUES (?, ?, ?, ?, 'WITHDRAWN', 'Mudou de estado', ?, ?, 1) RETURNING id",
                Long.class, studyId, candidateId, coordinator.getId(), ts(includedAt),
                ts("2027-03-10T12:00:00Z"), coordinator.getId());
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
