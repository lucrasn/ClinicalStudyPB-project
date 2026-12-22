package clinicalstudypb.memberships;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.support.IntegrationTestSupport;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifica sobre PostgreSQL real e Spring Security completo a matriz de autorização contextual por
 * estudo, {@code GET /api/me/context}, campos aditivos em {@code LoginResponse}, revogação imediata
 * sem novo login e isolamento em {@code /api/me/*} (RF31, T36.3).
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
class ContextualAuthorizationIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private JdbcTemplate jdbc;

    private User admin;
    private User coordinator;
    private User paula;
    private User marcos;
    private User pureParticipant;
    private String adminToken;
    private String coordinatorToken;
    private String paulaToken;
    private String marcosToken;
    private String pureParticipantToken;

    @BeforeEach
    void setUpActors() throws Exception {
        admin = saveUser("Admin RF31", "rf31.ctx.admin@test.local", UserRole.ADMINISTRATOR);
        coordinator = saveUser("Coord RF31", "rf31.ctx.coord@test.local", UserRole.COORDINATOR);
        paula = saveUser("Paula Pesquisadora", "rf31.ctx.paula@test.local", UserRole.RESEARCHER);
        marcos = saveUser("Marcos Pesquisador", "rf31.ctx.marcos@test.local", UserRole.RESEARCHER);
        pureParticipant = saveUser("Beatriz Paciente", "rf31.ctx.beatriz@test.local", UserRole.PARTICIPANT);

        adminToken = tokenFor(admin.getEmail());
        coordinatorToken = tokenFor(coordinator.getEmail());
        paulaToken = tokenFor(paula.getEmail());
        marcosToken = tokenFor(marcos.getEmail());
        pureParticipantToken = tokenFor(pureParticipant.getEmail());
    }

    @Test
    void authContextAndLoginResponseReflectAllRolesHybridMembershipsAndRestrictedSession() throws Exception {
        mockMvc.perform(get("/api/me/context")).andExpect(status().isUnauthorized());

        login(admin.getEmail(), PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(false))
                .andExpect(jsonPath("$.hasParticipantAccess").value(false))
                .andExpect(jsonPath("$.memberships", empty()));
        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(admin.getId()))
                .andExpect(jsonPath("$.hasResearcherAccess").value(false))
                .andExpect(jsonPath("$.hasParticipantAccess").value(false))
                .andExpect(jsonPath("$.memberships", empty()));

        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(false))
                .andExpect(jsonPath("$.hasParticipantAccess").value(false))
                .andExpect(jsonPath("$.memberships", empty()));

        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(false))
                .andExpect(jsonPath("$.memberships", empty()));

        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(false))
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships", empty()));

        long studyA = createStudyViaApi(paulaToken, paula.getId(), "Estudo A");
        long studyB = createStudyViaApi(marcosToken, marcos.getId(), "Estudo B");
        setStudyStatus(studyB, "RECRUITMENT");

        long paulaCandidateInB = registerCandidateViaApi(studyB, paula.getName(), paula.getEmail());

        login(paula.getEmail(), PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships", hasSize(2)))
                .andExpect(jsonPath("$.memberships[0].studyId").value(studyA))
                .andExpect(jsonPath("$.memberships[0].role").value("RESEARCHER"))
                .andExpect(jsonPath("$.memberships[0].responsible").value(true))
                .andExpect(jsonPath("$.memberships[1].studyId").value(studyB))
                .andExpect(jsonPath("$.memberships[1].role").value("PARTICIPANT"))
                .andExpect(jsonPath("$.memberships[1].responsible").value(false));

        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships[*].studyId").value(contains((int) studyA, (int) studyB)));

        mockMvc.perform(post("/api/studies/{studyId}/candidates/{candidateId}/cancellation",
                        studyB, paulaCandidateInB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Desistiu antes da inclusão\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(false))
                .andExpect(jsonPath("$.memberships", hasSize(1)))
                .andExpect(jsonPath("$.memberships[0].studyId").value(studyA));

        String invitedResponse = mockMvc.perform(post("/api/studies/{studyId}/candidates", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Novo Convidado","age":29,
                                 "email":"rf31.ctx.novo@test.local","phone":"83999990000"}
                                """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String code = objectMapper.readTree(invitedResponse).path("activation").path("activationCode").asText();

        String activationResponse = mockMvc.perform(post("/api/auth/activation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "rf31.ctx.novo@test.local",
                                "activationCode", code))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(false))
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships[0].studyId").value(studyB))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String restrictedToken = objectMapper.readTree(activationResponse).path("accessToken").asText();

        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(restrictedToken)))
                .andExpect(status().isForbidden());

        String unlockedResponse = mockMvc.perform(put("/api/auth/password")
                        .header(HttpHeaders.AUTHORIZATION, bearer(restrictedToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"NovaSenha@2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships[0].studyId").value(studyB))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String unlockedToken = objectMapper.readTree(unlockedResponse).path("accessToken").asText();

        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(unlockedToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships[0].studyId").value(studyB));
    }

    @Test
    void crossStudyIsolationMatrixEnforcesScopeAnd404Before403Precedence() throws Exception {
        long studyA = createStudyViaApi(paulaToken, paula.getId(), "Estudo A Paula");
        long studyB = createStudyViaApi(marcosToken, marcos.getId(), "Estudo B Marcos");
        long studyC = createStudyViaApi(marcosToken, marcos.getId(), "Estudo C Isolado");
        StudyFixture fixtureA = seedStudyGraph(studyA, pureParticipant, "EXECUTION");
        StudyFixture fixtureB = seedStudyGraph(studyB, paula, "EXECUTION");
        StudyFixture fixtureC = seedStudyGraph(studyC, pureParticipant, "EXECUTION");

        for (String url : readUrlsFor(fixtureA)) {
            mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                    .andExpect(status().isOk());
            mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                    .andExpect(status().isOk());
        }

        for (StudyFixture forbidden : List.of(fixtureB, fixtureC)) {
            for (String url : readUrlsFor(forbidden)) {
                mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                        .andExpect(status().isForbidden());
                mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                        .andExpect(status().isOk());
            }
        }

        mockMvc.perform(get("/api/studies").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(studyA));
        mockMvc.perform(get("/api/studies").header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)));

        mockMvc.perform(get("/api/monitoring/dashboard").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.studies.total").value(1))
                .andExpect(jsonPath("$.studies", hasSize(1)))
                .andExpect(jsonPath("$.studies[0].studyId").value(studyA));
        mockMvc.perform(get("/api/monitoring/dashboard").header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.studies.total").value(3))
                .andExpect(jsonPath("$.studies", hasSize(3)));

        long missingStudyId = studyC + 99_999L;
        for (String missingUrl : List.of(
                "/api/studies/" + missingStudyId,
                "/api/studies/" + missingStudyId + "/criteria",
                "/api/studies/" + missingStudyId + "/candidates",
                "/api/studies/" + missingStudyId + "/participants",
                "/api/studies/" + missingStudyId + "/report",
                "/api/studies/" + missingStudyId + "/report.csv",
                "/api/monitoring/dashboard?studyId=" + missingStudyId)) {
            mockMvc.perform(get(missingUrl).header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get(missingUrl).header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(get(missingUrl).header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(missingUrl).header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void hybridParticipantCoResearcherWriteBoundariesAndImmediateRevocationWithoutRelogin() throws Exception {
        long studyA = createStudyViaApi(paulaToken, paula.getId(), "Estudo A Híbrido");
        long studyB = createStudyViaApi(marcosToken, marcos.getId(), "Estudo B Participação");
        setStudyStatus(studyB, "RECRUITMENT");
        registerCandidateViaApi(studyB, pureParticipant.getName(), pureParticipant.getEmail());

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":" + pureParticipant.getId() + ",\"role\":\"RESEARCHER\"}"))
                .andExpect(status().isCreated());

        // Mesmo JWT emitido antes da concessão já acessa leitura do Estudo A e segue bloqueado no Estudo B.
        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("PARTICIPANT"))
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships[*].studyId").value(contains((int) studyA, (int) studyB)))
                .andExpect(jsonPath("$.memberships[0].role").value("RESEARCHER"))
                .andExpect(jsonPath("$.memberships[0].responsible").value(false))
                .andExpect(jsonPath("$.memberships[1].role").value("PARTICIPANT"));

        mockMvc.perform(get("/api/studies").header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(studyA));
        mockMvc.perform(get("/api/studies/{id}", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/studies/{id}/candidates", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/studies/{id}/report", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/studies/{id}", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/monitoring/dashboard?studyId=" + studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isForbidden());

        // Co-pesquisadora não cria novo estudo nem altera protocolo enquanto não é responsável.
        mockMvc.perform(post("/api/studies")
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(studyBody("Novo", pureParticipant.getId())))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/studies/{id}/criteria", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"INCLUSION\",\"description\":\"Critério negado\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/studies/{id}/status", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"CANCELLED\",\"expectedStatus\":\"PLANNING\",\"reason\":\"Teste\"}"))
                .andExpect(status().isForbidden());

        // Paula transfere a responsabilidade do Estudo A para a conta híbrida Beatriz.
        mockMvc.perform(put("/api/studies/{id}", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(studyBody("Estudo A Transferido", pureParticipant.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responsibleUserId").value(pureParticipant.getId()));

        // Beatriz agora altera o protocolo de A, mas continua proibida de criar novos estudos (users.role=PARTICIPANT).
        mockMvc.perform(post("/api/studies/{id}/criteria", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"INCLUSION\",\"description\":\"Critério da nova responsável\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/studies")
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(studyBody("Bloqueado", pureParticipant.getId())))
                .andExpect(status().isForbidden());

        // Paula segue como co-pesquisadora (lê A, mas não edita); após revogação imediata, mesmo JWT recebe 403.
        mockMvc.perform(get("/api/studies/{id}", studyA).header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/studies/{id}/criteria", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"EXCLUSION\",\"description\":\"Sem responsabilidade\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyA, paula.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/studies/{id}", studyA).header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/studies/{id}/report", studyA).header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/monitoring/dashboard?studyId=" + studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/studies").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", empty()));
        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberships", empty()));
    }

    @Test
    void meRoutesAllowHybridResearcherAndIsolateOnlyOwnParticipantData() throws Exception {
        for (String denied : List.of(adminToken, coordinatorToken, paulaToken)) {
            mockMvc.perform(get("/api/me/invitations").header(HttpHeaders.AUTHORIZATION, bearer(denied)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(denied)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/me/visits").header(HttpHeaders.AUTHORIZATION, bearer(denied)))
                    .andExpect(status().isForbidden());
        }

        long studyA = createStudyViaApi(paulaToken, paula.getId(), "Estudo A Pesquisa");
        long studyB = createStudyViaApi(marcosToken, marcos.getId(), "Estudo B Participante");
        StudyFixture fixtureA = seedStudyGraph(studyA, pureParticipant, "RECRUITMENT");

        long inclusionCriterion = insertCriterion(studyB, "INCLUSION", "Maior de 18");
        long exclusionCriterion = insertCriterion(studyB, "EXCLUSION", "Gestante");
        long plannedVisitB = insertPlannedVisit(studyB, 1, "Triagem B");
        insertActivity(plannedVisitB, "Entrevista B", 1);
        setStudyStatus(studyB, "RECRUITMENT");

        long paulaCandidateB = registerCandidateViaApi(studyB, paula.getName(), paula.getEmail());
        long beatrizCandidateB = registerCandidateViaApi(
                studyB, pureParticipant.getName(), pureParticipant.getEmail());

        markCandidateEligible(studyB, paulaCandidateB, inclusionCriterion, exclusionCriterion);
        markCandidateEligible(studyB, beatrizCandidateB, inclusionCriterion, exclusionCriterion);

        // Paula (mesmo JWT!) acessa /api/me/invitations e vê apenas o convite próprio em B.
        mockMvc.perform(get("/api/me/invitations").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].candidateId").value(paulaCandidateB))
                .andExpect(jsonPath("$[0].studyId").value(studyB));
        mockMvc.perform(get("/api/me/invitations/{id}", beatrizCandidateB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/me/invitations/{id}/decision", paulaCandidateB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"GRANTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("GRANTED"));

        String includedJson = mockMvc.perform(post("/api/studies/{studyId}/candidates/{candidateId}/inclusion",
                        studyB, paulaCandidateB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long paulaParticipantId = objectMapper.readTree(includedJson).get("id").asLong();

        long paulaVisitId = insertScheduledVisit(studyB, paulaParticipantId, plannedVisitB, "2027-06-10T14:00:00Z");

        mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].studyId").value(studyB))
                .andExpect(jsonPath("$[0].participantId").value(paulaParticipantId));

        mockMvc.perform(get("/api/me/visits").header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.upcoming", hasSize(1)))
                .andExpect(jsonPath("$.upcoming[0].id").value(paulaVisitId))
                .andExpect(jsonPath("$.upcoming[0].studyId").value(studyB));

        mockMvc.perform(post("/api/me/visits/{visitId}/confirmation", paulaVisitId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.presenceConfirmedAt").isString());

        // IDs de outros participantes ou do Estudo A onde Paula é pesquisadora nunca vazam em /api/me/*.
        mockMvc.perform(post("/api/me/visits/{visitId}/confirmation", fixtureA.visitId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken)))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/me/studies/{participantId}/withdrawal-request", fixtureA.participantId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(paulaToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Tentativa indevida\"}"))
                .andExpect(status().isNotFound());
    }

    private List<String> readUrlsFor(StudyFixture fixture) {
        long s = fixture.studyId();
        return List.of(
                "/api/studies/" + s,
                "/api/studies/" + s + "/status-history",
                "/api/studies/" + s + "/memberships",
                "/api/studies/" + s + "/criteria",
                "/api/studies/" + s + "/criteria/" + fixture.criterionId(),
                "/api/studies/" + s + "/planned-visits",
                "/api/studies/" + s + "/planned-visits/" + fixture.plannedVisitId(),
                "/api/studies/" + s + "/candidates",
                "/api/studies/" + s + "/candidates/" + fixture.candidateId(),
                "/api/studies/" + s + "/participants",
                "/api/studies/" + s + "/participants/" + fixture.participantId(),
                "/api/studies/" + s + "/participants/" + fixture.participantId() + "/history",
                "/api/studies/" + s + "/withdrawal-requests",
                "/api/studies/" + s + "/visits",
                "/api/studies/" + s + "/participants/" + fixture.participantId() + "/visits",
                "/api/studies/" + s + "/participants/" + fixture.participantId() + "/visits/" + fixture.visitId(),
                "/api/studies/" + s + "/reschedule-requests",
                "/api/studies/" + s + "/participants/" + fixture.participantId()
                        + "/visits/" + fixture.visitId() + "/results",
                "/api/studies/" + s + "/report",
                "/api/studies/" + s + "/report.csv",
                "/api/monitoring/dashboard?studyId=" + s);
    }

    private StudyFixture seedStudyGraph(long studyId, User participantUser, String finalStatus) throws Exception {
        long criterionId = insertCriterion(studyId, "INCLUSION", "Critério A");
        long plannedVisitId = insertPlannedVisit(studyId, 1, "Visita 1");
        insertActivity(plannedVisitId, "Atividade 1", 1);
        setStudyStatus(studyId, "RECRUITMENT");
        long candidateId = registerCandidateViaApi(studyId, participantUser.getName(), participantUser.getEmail());
        jdbc.update("UPDATE candidates SET eligibility_status = 'ELIGIBLE' WHERE id = ?", candidateId);
        jdbc.update("INSERT INTO simulated_consents (candidate_id, status, recorded_at, locked_after_inclusion) "
                + "VALUES (?, 'GRANTED', ?, TRUE)", candidateId, Timestamp.from(Instant.parse("2027-01-05T12:00:00Z")));
        long participantId = jdbc.queryForObject(
                "INSERT INTO participants (study_id, candidate_id, included_by, included_at, status) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE') RETURNING id",
                Long.class, studyId, candidateId, coordinator.getId(),
                Timestamp.from(Instant.parse("2027-01-06T12:00:00Z")));
        long visitId = insertScheduledVisit(studyId, participantId, plannedVisitId, "2027-06-01T12:00:00Z");
        setStudyStatus(studyId, finalStatus);
        return new StudyFixture(studyId, criterionId, plannedVisitId, candidateId, participantId, visitId);
    }

    private long createStudyViaApi(String bearerToken, Long responsibleId, String title) throws Exception {
        String response = mockMvc.perform(post("/api/studies")
                        .header(HttpHeaders.AUTHORIZATION, bearer(bearerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(studyBody(title, responsibleId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode json = objectMapper.readTree(response);
        return json.get("id").asLong();
    }

    private String studyBody(String title, Long responsibleId) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "title", title,
                "objective", "Objetivo de " + title,
                "responsibleUserId", responsibleId,
                "startDate", "2027-01-01",
                "endDate", "2027-12-31",
                "participantLimit", 20));
    }

    private long registerCandidateViaApi(long studyId, String name, String email) throws Exception {
        String response = mockMvc.perform(post("/api/studies/{studyId}/candidates", studyId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name,
                                "age", 34,
                                "email", email,
                                "phone", "(83) 99999-0000"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(response).get("id").asLong();
    }

    private void markCandidateEligible(
            long studyId, long candidateId, long inclusionCriterionId, long exclusionCriterionId) throws Exception {
        String body = "{\"answers\":[{\"criterionId\":" + inclusionCriterionId + ",\"matches\":true},"
                + "{\"criterionId\":" + exclusionCriterionId + ",\"matches\":false}]}";
        mockMvc.perform(put("/api/studies/{studyId}/candidates/{candidateId}/eligibility", studyId, candidateId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private long insertCriterion(long studyId, String type, String description) {
        return jdbc.queryForObject(
                "INSERT INTO study_criteria (study_id, type, description) VALUES (?, ?, ?) RETURNING id",
                Long.class, studyId, type, description);
    }

    private long insertPlannedVisit(long studyId, int position, String name) {
        return jdbc.queryForObject(
                "INSERT INTO planned_visits (study_id, name, planned_date, position) "
                        + "VALUES (?, ?, '2027-06-01', ?) RETURNING id",
                Long.class, studyId, name, position);
    }

    private void insertActivity(long plannedVisitId, String name, int position) {
        jdbc.update(
                "INSERT INTO planned_activities (planned_visit_id, name, name_key, description, position) "
                        + "VALUES (?, ?, ?, 'Descrição', ?)",
                plannedVisitId, name, name.toLowerCase(Locale.ROOT), position);
    }

    private long insertScheduledVisit(long studyId, long participantId, long plannedVisitId, String scheduledAt) {
        return jdbc.queryForObject(
                "INSERT INTO scheduled_visits (study_id, participant_id, planned_visit_id, scheduled_at, "
                        + "status, created_by_user_id, created_at, version) "
                        + "VALUES (?, ?, ?, ?, 'SCHEDULED', ?, ?, 0) RETURNING id",
                Long.class, studyId, participantId, plannedVisitId,
                Timestamp.from(Instant.parse(scheduledAt)),
                coordinator.getId(),
                Timestamp.from(Instant.parse("2027-01-10T12:00:00Z")));
    }

    private void setStudyStatus(long studyId, String status) {
        jdbc.update("UPDATE studies SET status = ? WHERE id = ?", status, studyId);
    }

    private record StudyFixture(
            long studyId,
            long criterionId,
            long plannedVisitId,
            long candidateId,
            long participantId,
            long visitId) {
    }
}
