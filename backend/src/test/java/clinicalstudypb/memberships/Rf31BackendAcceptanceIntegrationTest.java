package clinicalstudypb.memberships;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.memberships.infrastructure.StudyMembershipRepository;
import clinicalstudypb.studies.domain.Study;
import clinicalstudypb.support.IntegrationTestSupport;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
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
 * Suíte de aceitação backend do RF31 (T36.4): valida sobre PostgreSQL real e Spring Security
 * completo os cenários de dois estudos com dois papéis na mesma conta, proibição de agir como
 * pesquisador no estudo onde é participante (403), isolamento dos dados próprios no mobile
 * ({@code /api/me/*}), revogação imediata sem novo login e integridade da API sobre dados legados
 * após backfill da migração {@code V19}.
 *
 * @author Nidlan Silva
 * @since 2026-12-22
 * @version 0.0.1
 */
class Rf31BackendAcceptanceIntegrationTest extends IntegrationTestSupport {

    private static final LocalDate START = LocalDate.of(2027, 1, 1);
    private static final LocalDate END = LocalDate.of(2027, 12, 31);

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StudyMembershipRepository membershipRepository;

    private User admin;
    private User coordinator;
    private User researcherA;
    private User researcherB;
    private User participantActive;

    private String adminToken;
    private String coordinatorToken;
    private String researcherAToken;
    private String researcherBToken;
    private String participantToken;

    @BeforeEach
    void setUp() throws Exception {
        admin = saveUser("Admin T36.4", "t364.admin@test.local", UserRole.ADMINISTRATOR);
        coordinator = saveUser("Coord T36.4", "t364.coord@test.local", UserRole.COORDINATOR);
        researcherA = saveUser("Helena Pesquisadora A", "t364.helena@test.local", UserRole.RESEARCHER);
        researcherB = saveUser("Rafael Pesquisador B", "t364.rafael@test.local", UserRole.RESEARCHER);
        participantActive = saveUser("Sofia Participante", "t364.sofia@test.local", UserRole.PARTICIPANT);

        adminToken = tokenFor(admin.getEmail());
        coordinatorToken = tokenFor(coordinator.getEmail());
        researcherAToken = tokenFor(researcherA.getEmail());
        researcherBToken = tokenFor(researcherB.getEmail());
        participantToken = tokenFor(participantActive.getEmail());
    }

    @Test
    void mesmaContaPesquisadoraEmAEParticipanteEmBUsaMesmaCredencialWebEMobile_CT_RF31_01_09() throws Exception {
        long studyA = createStudyViaApi(researcherAToken, researcherA.getId(), "Estudo A Pesquisadora");
        long studyB = createStudyViaApi(researcherBToken, researcherB.getId(), "Estudo B Participante");

        long inclusionB = insertCriterion(studyB, "INCLUSION", "Maior de 18 anos");
        long exclusionB = insertCriterion(studyB, "EXCLUSION", "Gestante");
        long plannedVisitB = insertPlannedVisit(studyB, 1, "Triagem B");
        insertActivity(plannedVisitB, "Entrevista B", 1);
        setStudyStatus(studyB, "RECRUITMENT");

        long usersBefore = userRepository.count();
        long helenaCandidateB = registerCandidateViaApi(studyB, researcherA.getName(), researcherA.getEmail());
        assertEquals(usersBefore, userRepository.count());
        assertEquals(UserRole.RESEARCHER, userRepository.findById(researcherA.getId()).orElseThrow().getRole());

        // Mesma credencial retorna contexto híbrido no login e em /api/me/context
        login(researcherA.getEmail(), PASSWORD)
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

        // Web (Estudo A): gerencia protocolo de A e registra resultado fictício em visita DONE de A
        mockMvc.perform(post("/api/studies/{studyId}/criteria", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"INCLUSION\",\"description\":\"Critério válido de A\"}"))
                .andExpect(status().isCreated());

        long plannedVisitA = insertPlannedVisit(studyA, 1, "Avaliação A");
        long activityA = insertActivity(plannedVisitA, "Pressão arterial", 1);
        setStudyStatus(studyA, "EXECUTION");
        long sofiaCandA = insertLegacyCandidate(studyA, participantActive, false);
        long sofiaPartA = insertLegacyParticipant(studyA, sofiaCandA, "ACTIVE");
        long doneVisitA = insertScheduledVisit(studyA, sofiaPartA, plannedVisitA, "2027-04-10T12:00:00Z", "DONE");

        mockMvc.perform(put("/api/studies/{studyId}/participants/{participantId}/visits/{visitId}/results/{activityId}",
                        studyA, sofiaPartA, doneVisitA, activityA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"120x80 mmHg\",\"note\":\"Leitura normal\"}"))
                .andExpect(status().isCreated());

        // Mobile (Estudo B): mesma credencial decide convite, consulta estudos/visitas,
        // confirma presença, pede reagendamento e solicita retirada voluntária
        markCandidateEligible(studyB, helenaCandidateB, inclusionB, exclusionB);
        mockMvc.perform(post("/api/me/invitations/{candidateId}/decision", helenaCandidateB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"GRANTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("GRANTED"));

        String includedJson = mockMvc.perform(post("/api/studies/{studyId}/candidates/{candidateId}/inclusion",
                        studyB, helenaCandidateB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        long helenaParticipantB = objectMapper.readTree(includedJson).get("id").asLong();
        long helenaVisitB = insertScheduledVisit(
                studyB, helenaParticipantB, plannedVisitB, "2027-07-15T14:00:00Z", "SCHEDULED");

        mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].studyId").value(studyB))
                .andExpect(jsonPath("$[0].participantId").value(helenaParticipantB));

        mockMvc.perform(post("/api/me/visits/{visitId}/confirmation", helenaVisitB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.presenceConfirmedAt").isString());

        mockMvc.perform(post("/api/me/visits/{visitId}/reschedule-request", helenaVisitB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Compromisso acadêmico\","
                                + "\"suggestedScheduledAt\":\"2027-07-20T14:00:00-03:00\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visitId").value(helenaVisitB))
                .andExpect(jsonPath("$.status").value("PENDING"));

        mockMvc.perform(post("/api/me/studies/{participantId}/withdrawal-request", helenaParticipantB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Indisponibilidade de agenda\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"));

        // Coordenador efetiva a retirada (RF16): vínculo PARTICIPANT permanece para histórico e bloqueio em B
        mockMvc.perform(post("/api/studies/{studyId}/participants/{participantId}/withdrawal",
                        studyB, helenaParticipantB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Retirada voluntária confirmada\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].studyId").value(studyB))
                .andExpect(jsonPath("$[0].participationStatus").value("WITHDRAWN"));

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", researcherA.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STUDY_MEMBERSHIP_CONFLICT"));

        // Acesso como pesquisadora no Estudo A permanece intacto
        mockMvc.perform(get("/api/studies/{studyId}", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk());
    }

    @Test
    void contaPesquisadoraEmANaoPodeAgirNemLerComoPesquisadoraEmB_CT_RF31_03_04_07() throws Exception {
        long studyA = createStudyViaApi(researcherAToken, researcherA.getId(), "Estudo A Isolamento");
        long studyB = createStudyViaApi(researcherBToken, researcherB.getId(), "Estudo B Proibido");
        long plannedVisitB = insertPlannedVisit(studyB, 1, "Visita B");
        long activityB = insertActivity(plannedVisitB, "Exame B", 1);
        setStudyStatus(studyB, "RECRUITMENT");

        long helenaCandB = registerCandidateViaApi(studyB, researcherA.getName(), researcherA.getEmail());
        long helenaPartB = insertLegacyParticipant(studyB, helenaCandB, "ACTIVE");
        long doneVisitB = insertScheduledVisit(studyB, helenaPartB, plannedVisitB, "2027-05-10T12:00:00Z", "DONE");

        // Bloqueios 409 no mesmo estudo
        setStudyStatus(studyA, "RECRUITMENT");
        mockMvc.perform(post("/api/studies/{studyId}/candidates", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", researcherA.getName(), "age", 34,
                                "email", researcherA.getEmail(), "phone", "83999990001"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_ALREADY_RESEARCHER_IN_STUDY"));

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", researcherA.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STUDY_MEMBERSHIP_CONFLICT"));

        mockMvc.perform(put("/api/studies/{studyId}", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherBToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(studyBody("Estudo B", researcherA.getId())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_ALREADY_PARTICIPANT_IN_STUDY"));

        // Proibição (403) de agir como pesquisadora em B (escrita)
        mockMvc.perform(put("/api/studies/{studyId}", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(studyBody("Tentativa B", researcherB.getId())))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/studies/{studyId}/status", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"EXECUTION\",\"expectedStatus\":\"RECRUITMENT\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/studies/{studyId}/criteria", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"INCLUSION\",\"description\":\"Invasão\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/studies/{studyId}/planned-visits", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Visita indevida\",\"plannedDate\":\"2027-06-01\","
                                + "\"activities\":[{\"name\":\"Coleta\",\"description\":\"Desc\"}]}"))
                .andExpect(status().isForbidden());

        setStudyStatus(studyB, "EXECUTION");
        mockMvc.perform(put("/api/studies/{studyId}/participants/{participantId}/visits/{visitId}/results/{activityId}",
                        studyB, helenaPartB, doneVisitB, activityB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"Resultado indevido\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", participantActive.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyB, researcherB.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isForbidden());

        // Proibição (403) de leitura de B como pesquisadora
        for (String url : List.of(
                "/api/studies/" + studyB,
                "/api/studies/" + studyB + "/candidates",
                "/api/studies/" + studyB + "/participants",
                "/api/studies/" + studyB + "/visits",
                "/api/studies/" + studyB + "/report",
                "/api/studies/" + studyB + "/report.csv",
                "/api/monitoring/dashboard?studyId=" + studyB)) {
            mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void administradorECoordenadorSaoBloqueadosEmDualidadeDePapeis_CT_RF31_05_06() throws Exception {
        long studyA = createStudyViaApi(researcherAToken, researcherA.getId(), "Estudo A Staff");
        setStudyStatus(studyA, "RECRUITMENT");

        for (User staff : List.of(admin, coordinator)) {
            mockMvc.perform(post("/api/studies/{studyId}/candidates", studyA)
                            .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json(Map.of("name", staff.getName(), "age", 35,
                                    "email", staff.getEmail(), "phone", "83999990002"))))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("EMAIL_BELONGS_TO_STAFF"));

            mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                            .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json(Map.of("userId", staff.getId(), "role", "RESEARCHER"))))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP"));
        }

        for (String nonAdmin : List.of(coordinatorToken, researcherAToken, participantToken)) {
            mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                            .header(HttpHeaders.AUTHORIZATION, bearer(nonAdmin))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json(Map.of("userId", researcherB.getId(), "role", "RESEARCHER"))))
                    .andExpect(status().isForbidden());

            mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyA, researcherA.getId())
                            .header(HttpHeaders.AUTHORIZATION, bearer(nonAdmin)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void acessoProprioNoMobileIsolaDadosDeTerceirosEAtualizaAoCancelarCandidatura_CT_RF31_08_11() throws Exception {
        long studyA = createStudyViaApi(researcherAToken, researcherA.getId(), "Estudo A Mobile");
        long studyB = createStudyViaApi(researcherBToken, researcherB.getId(), "Estudo B Mobile");
        long plannedVisitA = insertPlannedVisit(studyA, 1, "Visita A");
        long plannedVisitB = insertPlannedVisit(studyB, 1, "Visita B");
        setStudyStatus(studyA, "RECRUITMENT");
        setStudyStatus(studyB, "RECRUITMENT");

        long sofiaCandA = registerCandidateViaApi(studyA, participantActive.getName(), participantActive.getEmail());
        long sofiaPartA = insertLegacyParticipant(studyA, sofiaCandA, "ACTIVE");
        long sofiaVisitA = insertScheduledVisit(studyA, sofiaPartA, plannedVisitA, "2027-07-01T12:00:00Z", "SCHEDULED");

        long helenaCandB = registerCandidateViaApi(studyB, researcherA.getName(), researcherA.getEmail());
        long sofiaCandB = registerCandidateViaApi(studyB, participantActive.getName(), participantActive.getEmail());
        jdbc.update("UPDATE candidates SET eligibility_status = 'ELIGIBLE' WHERE id IN (?, ?)",
                helenaCandB, sofiaCandB);
        long sofiaPartB = insertLegacyParticipant(studyB, sofiaCandB, "ACTIVE");
        long sofiaVisitB = insertScheduledVisit(studyB, sofiaPartB, plannedVisitB, "2027-07-02T12:00:00Z", "SCHEDULED");

        // Helena vê apenas o próprio convite de B e recebe 404 para IDs de Sofia em A e em B
        mockMvc.perform(get("/api/me/invitations").header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].candidateId").value(helenaCandB));

        for (long foreignCandidateId : List.of(sofiaCandA, sofiaCandB)) {
            mockMvc.perform(get("/api/me/invitations/{id}", foreignCandidateId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(post("/api/me/invitations/{id}/decision", foreignCandidateId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\":\"GRANTED\"}"))
                    .andExpect(status().isNotFound());
        }

        for (long foreignVisitId : List.of(sofiaVisitA, sofiaVisitB)) {
            mockMvc.perform(post("/api/me/visits/{id}/confirmation", foreignVisitId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                    .andExpect(status().isNotFound());
            mockMvc.perform(post("/api/me/visits/{id}/reschedule-request", foreignVisitId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Indevido\"}"))
                    .andExpect(status().isNotFound());
        }

        for (long foreignParticipantId : List.of(sofiaPartA, sofiaPartB)) {
            mockMvc.perform(post("/api/me/studies/{id}/withdrawal-request", foreignParticipantId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"reason\":\"Indevido\"}"))
                    .andExpect(status().isNotFound());
        }

        // Cancelar a única candidatura de Helena antes da inclusão revoga acesso a /api/me/* imediatamente
        mockMvc.perform(post("/api/studies/{studyId}/candidates/{candidateId}/cancellation", studyB, helenaCandB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Desistência antes da inclusão\"}"))
                .andExpect(status().isOk());

        assertFalse(membershipRepository.existsByUserIdAndStudyId(researcherA.getId(), studyB));
        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.hasParticipantAccess").value(false))
                .andExpect(jsonPath("$.memberships[*].studyId", contains((int) studyA)));

        for (String meUrl : List.of("/api/me/invitations", "/api/me/studies", "/api/me/visits")) {
            mockMvc.perform(get(meUrl).header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void revogacaoDeVinculoPesquisadorTemEfeitoImediatoSemNovoLogin_CT_RF31_02_10() throws Exception {
        long studyA = createStudyViaApi(researcherAToken, researcherA.getId(), "Estudo A Co-pesquisa");
        long studyB = createStudyViaApi(researcherBToken, researcherB.getId(), "Estudo B Participante");
        setStudyStatus(studyB, "RECRUITMENT");

        long sofiaCandB = registerCandidateViaApi(studyB, participantActive.getName(), participantActive.getEmail());
        insertLegacyParticipant(studyB, sofiaCandB, "ACTIVE");

        // Concede vínculo RESEARCHER em A para conta PARTICIPANT
        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", participantActive.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isCreated());

        // Mesmo JWT: lê A, bloqueada em B como pesquisadora, mantém /api/me/studies em B
        mockMvc.perform(get("/api/studies/{studyId}", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/studies/{studyId}/report", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/studies/{studyId}", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].studyId").value(studyB));

        // Revogação imediata sem novo login
        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyA, participantActive.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNoContent());

        for (String researcherUrl : List.of(
                "/api/studies",
                "/api/studies/" + studyA,
                "/api/studies/" + studyA + "/report",
                "/api/monitoring/dashboard")) {
            mockMvc.perform(get(researcherUrl).header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                    .andExpect(status().isForbidden());
        }

        // Continua acessando os próprios dados de participante em B normalmente
        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(false))
                .andExpect(jsonPath("$.hasParticipantAccess").value(true))
                .andExpect(jsonPath("$.memberships", hasSize(1)))
                .andExpect(jsonPath("$.memberships[0].studyId").value(studyB));
        mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].studyId").value(studyB));
    }

    @Test
    void dadosLegadosAposBackfillV19PreservamRotasEFluxosAnterioresNaApi_CT_RF31_12() throws Exception {
        User legacyWithdrawn = saveUser("Lúcia Retirada Legada", "t364.lucia@test.local", UserRole.PARTICIPANT);
        User legacyCancelled = saveUser("Tiago Cancelado Legado", "t364.tiago@test.local", UserRole.PARTICIPANT);
        String withdrawnToken = tokenFor(legacyWithdrawn.getEmail());

        Study legacyStudy = studyRepository.saveAndFlush(new Study(
                "Estudo Legado Pré-V19", "Integridade após backfill", researcherA.getId(), START, END, 15));
        long studyId = legacyStudy.getId();
        setStudyStatus(studyId, "EXECUTION");
        long plannedVisitId = insertPlannedVisit(studyId, 1, "Visita Legada");

        long activeCandId = insertLegacyCandidate(studyId, participantActive, false);
        long activePartId = insertLegacyParticipant(studyId, activeCandId, "ACTIVE");
        long activeVisitId = insertScheduledVisit(
                studyId, activePartId, plannedVisitId, "2027-08-10T12:00:00Z", "SCHEDULED");

        long withdrawnCandId = insertLegacyCandidate(studyId, legacyWithdrawn, false);
        long withdrawnPartId = insertLegacyParticipant(studyId, withdrawnCandId, "WITHDRAWN");

        long cancelledCandId = insertLegacyCandidate(studyId, legacyCancelled, true);

        // Estado pré-V19: nenhuma linha em study_memberships
        assertEquals(0L, membershipRepository.count());

        // Backfill V19 executado duas vezes (idempotente)
        runV19BackfillSql();
        runV19BackfillSql();
        assertEquals(3L, membershipRepository.count());
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                researcherA.getId(), studyId, StudyRole.RESEARCHER));
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                participantActive.getId(), studyId, StudyRole.PARTICIPANT));
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                legacyWithdrawn.getId(), studyId, StudyRole.PARTICIPANT));
        assertFalse(membershipRepository.existsByUserIdAndStudyId(legacyCancelled.getId(), studyId));

        // Pesquisador legado mantém acesso integral ao próprio estudo via API
        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasResearcherAccess").value(true))
                .andExpect(jsonPath("$.memberships[0].studyId").value(studyId))
                .andExpect(jsonPath("$.memberships[0].role").value("RESEARCHER"))
                .andExpect(jsonPath("$.memberships[0].responsible").value(true));

        mockMvc.perform(get("/api/studies").header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", contains((int) studyId)));

        mockMvc.perform(get("/api/studies/{studyId}/report", studyId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.studyId").value(studyId));

        mockMvc.perform(get("/api/monitoring/dashboard")
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherAToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.studies.total").value(1));

        // Outro pesquisador sem vínculo no estudo legado recebe 403
        mockMvc.perform(get("/api/studies/{studyId}", studyId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherBToken)))
                .andExpect(status().isForbidden());

        // Participante legado ACTIVE mantém IDs e rotas /api/me/* intactos e segue bloqueado como pesquisador
        mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].studyId").value(studyId))
                .andExpect(jsonPath("$[0].participantId").value(activePartId))
                .andExpect(jsonPath("$[0].participationStatus").value("ACTIVE"));
        mockMvc.perform(get("/api/me/visits").header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.upcoming[0].id").value(activeVisitId));
        mockMvc.perform(get("/api/studies/{studyId}", studyId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isForbidden());

        // Participante legado WITHDRAWN mantém histórico próprio via /api/me/studies
        mockMvc.perform(get("/api/me/studies").header(HttpHeaders.AUTHORIZATION, bearer(withdrawnToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].studyId").value(studyId))
                .andExpect(jsonPath("$[0].participantId").value(withdrawnPartId))
                .andExpect(jsonPath("$[0].participationStatus").value("WITHDRAWN"));

        // Coordenador continua consultando histórico de candidatos cancelados legados
        mockMvc.perform(get("/api/studies/{studyId}/candidates", studyId)
                        .param("includeCancelled", "true")
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) cancelledCandId)));

        // Usuário legado sem vínculos continua com memberships vazio
        mockMvc.perform(get("/api/me/context").header(HttpHeaders.AUTHORIZATION, bearer(researcherBToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberships", empty()));
    }

    private long createStudyViaApi(String bearerToken, Long responsibleId, String title) throws Exception {
        String response = mockMvc.perform(post("/api/studies")
                        .header(HttpHeaders.AUTHORIZATION, bearer(bearerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(studyBody(title, responsibleId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(response).get("id").asLong();
    }

    private String studyBody(String title, Long responsibleId) throws Exception {
        return json(Map.of(
                "title", title,
                "objective", "Objetivo de " + title,
                "responsibleUserId", responsibleId,
                "startDate", START.toString(),
                "endDate", END.toString(),
                "participantLimit", 20));
    }

    private long registerCandidateViaApi(long studyId, String name, String email) throws Exception {
        String response = mockMvc.perform(post("/api/studies/{studyId}/candidates", studyId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "name", name,
                                "age", 34,
                                "email", email,
                                "phone", "(83) 99999-0000"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.activation").doesNotExist())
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

    private long insertActivity(long plannedVisitId, String name, int position) {
        return jdbc.queryForObject(
                "INSERT INTO planned_activities (planned_visit_id, name, name_key, description, position) "
                        + "VALUES (?, ?, ?, 'Descrição', ?) RETURNING id",
                Long.class, plannedVisitId, name, name.toLowerCase(Locale.ROOT), position);
    }

    private long insertScheduledVisit(
            long studyId, long participantId, long plannedVisitId, String scheduledAt, String status) {
        return jdbc.queryForObject(
                "INSERT INTO scheduled_visits (study_id, participant_id, planned_visit_id, scheduled_at, "
                        + "status, created_by_user_id, created_at, version) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 0) RETURNING id",
                Long.class, studyId, participantId, plannedVisitId,
                Timestamp.from(Instant.parse(scheduledAt)), status,
                coordinator.getId(), Timestamp.from(Instant.parse("2027-01-10T12:00:00Z")));
    }

    private long insertLegacyCandidate(long studyId, User user, boolean cancelled) {
        if (cancelled) {
            return jdbc.queryForObject("""
                    INSERT INTO candidates (study_id, name, name_key, age, eligibility_status,
                                            email, phone, user_id, cancellation_reason,
                                            cancelled_at, cancelled_by_user_id)
                    VALUES (?, ?, ?, 30, 'PENDING', ?, '83999990000', ?, 'Cancelado legado', ?, ?)
                    RETURNING id
                    """, Long.class, studyId, user.getName(), user.getName().toLowerCase(Locale.ROOT),
                    user.getEmail(), user.getId(), Timestamp.from(Instant.now()), coordinator.getId());
        }
        return jdbc.queryForObject("""
                INSERT INTO candidates (study_id, name, name_key, age, eligibility_status,
                                        email, phone, user_id)
                VALUES (?, ?, ?, 30, 'ELIGIBLE', ?, '83999990000', ?)
                RETURNING id
                """, Long.class, studyId, user.getName(), user.getName().toLowerCase(Locale.ROOT),
                user.getEmail(), user.getId());
    }

    private long insertLegacyParticipant(long studyId, long candidateId, String status) {
        if ("WITHDRAWN".equals(status)) {
            return jdbc.queryForObject("""
                    INSERT INTO participants (study_id, candidate_id, included_by, included_at, status,
                                              withdrawal_reason, withdrawn_at, withdrawn_by_user_id,
                                              withdrawal_cancelled_visit_count)
                    VALUES (?, ?, ?, ?, 'WITHDRAWN', 'Motivo legado', ?, ?, 0)
                    RETURNING id
                    """, Long.class, studyId, candidateId, coordinator.getId(), Timestamp.from(Instant.now()),
                    Timestamp.from(Instant.now()), coordinator.getId());
        }
        return jdbc.queryForObject("""
                INSERT INTO participants (study_id, candidate_id, included_by, included_at, status)
                VALUES (?, ?, ?, ?, 'ACTIVE')
                RETURNING id
                """, Long.class, studyId, candidateId, coordinator.getId(), Timestamp.from(Instant.now()));
    }

    private void runV19BackfillSql() {
        jdbc.update("""
                INSERT INTO study_memberships (study_id, user_id, role)
                SELECT s.id, s.responsible_user_id, 'RESEARCHER'
                FROM studies s
                ON CONFLICT (user_id, study_id) DO NOTHING
                """);
        jdbc.update("""
                INSERT INTO study_memberships (study_id, user_id, role)
                SELECT DISTINCT c.study_id, c.user_id, 'PARTICIPANT'
                FROM candidates c
                WHERE c.cancelled_at IS NULL
                UNION
                SELECT DISTINCT p.study_id, c.user_id, 'PARTICIPANT'
                FROM participants p
                JOIN candidates c ON c.id = p.candidate_id
                ON CONFLICT (user_id, study_id) DO NOTHING
                """);
    }

    private void setStudyStatus(long studyId, String status) {
        jdbc.update("UPDATE studies SET status = ? WHERE id = ?", status, studyId);
    }

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }
}
