package clinicalstudypb.memberships;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifica ponta a ponta sobre PostgreSQL real a migração {@code V19__create_study_memberships.sql},
 * a idempotência do backfill, as constraints de unicidade/integridade, as rotas
 * {@code /api/studies/{studyId}/memberships*} e a sincronização atômica entre estudos, candidatos,
 * usuários e pacientes (RF31, T36.2).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
class StudyMembershipMigrationAndIntegrationTest extends IntegrationTestSupport {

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
    void prepare() throws Exception {
        admin = saveUser("Admin RF31", "admin.rf31@test.local", UserRole.ADMINISTRATOR);
        coordinator = saveUser("Coord RF31", "coord.rf31@test.local", UserRole.COORDINATOR);
        researcherA = saveUser("Paula Pesquisadora A", "paula.a@test.local", UserRole.RESEARCHER);
        researcherB = saveUser("Bruno Pesquisador B", "bruno.b@test.local", UserRole.RESEARCHER);
        participantActive = saveUser("Ana Participante", "ana.part@test.local", UserRole.PARTICIPANT);

        adminToken = tokenFor(admin.getEmail());
        coordinatorToken = tokenFor(coordinator.getEmail());
        researcherAToken = tokenFor(researcherA.getEmail());
        researcherBToken = tokenFor(researcherB.getEmail());
        participantToken = tokenFor(participantActive.getEmail());
    }

    @Test
    void backfillIsIdempotentPreservesLegacyIdsAndEnforcesDatabaseConstraints() {
        User cancelledUser = saveUser("Carlos Cancelado", "carlos.canc@test.local", UserRole.PARTICIPANT);
        User withdrawnUser = saveUser("Dora Retirada", "dora.withdrawn@test.local", UserRole.PARTICIPANT);

        Study legacyStudy = studyRepository.saveAndFlush(new Study(
                "Estudo Legado", "Backfill V19", researcherA.getId(), START, END, 20));
        Long studyId = legacyStudy.getId();
        jdbc.update("UPDATE studies SET status = 'EXECUTION' WHERE id = ?", studyId);

        Long activeCandidateId = insertLegacyCandidate(studyId, participantActive, false);
        Long cancelledCandidateId = insertLegacyCandidate(studyId, cancelledUser, true);
        Long withdrawnCandidateId = insertLegacyCandidate(studyId, withdrawnUser, false);
        Long withdrawnParticipantId = insertLegacyParticipant(studyId, withdrawnCandidateId, "WITHDRAWN");

        assertEquals(0L, membershipRepository.count());

        runV19BackfillSql();
        assertEquals(3L, membershipRepository.count());
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                researcherA.getId(), studyId, StudyRole.RESEARCHER));
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                participantActive.getId(), studyId, StudyRole.PARTICIPANT));
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                withdrawnUser.getId(), studyId, StudyRole.PARTICIPANT));
        assertFalse(membershipRepository.existsByUserIdAndStudyId(cancelledUser.getId(), studyId));

        runV19BackfillSql();
        assertEquals(3L, membershipRepository.count());

        assertEquals(studyId, studyRepository.findById(studyId).orElseThrow().getId());
        assertEquals(UserRole.RESEARCHER, userRepository.findById(researcherA.getId()).orElseThrow().getRole());
        assertEquals(UserRole.PARTICIPANT, userRepository.findById(participantActive.getId()).orElseThrow().getRole());
        assertEquals(3, jdbc.queryForObject(
                "SELECT COUNT(*) FROM candidates WHERE id IN (?, ?, ?)",
                Integer.class, activeCandidateId, cancelledCandidateId, withdrawnCandidateId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM participants WHERE id = ?",
                Integer.class, withdrawnParticipantId));

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO study_memberships (study_id, user_id, role) VALUES (?, ?, 'PARTICIPANT')",
                studyId, researcherA.getId()));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "DELETE FROM users WHERE id = ?", participantActive.getId()));

        jdbc.update("DELETE FROM studies WHERE id = ?", studyId);
        assertEquals(0L, membershipRepository.count());
    }

    @Test
    void membershipEndpointsEnforcePermissionsOrderingConflictsConcurrencyAndImmediateRevocation() throws Exception {
        Long studyA = createStudyViaApi("Estudo A", researcherA.getId(), researcherAToken);
        Long studyB = createStudyViaApi("Estudo B", researcherB.getId(), researcherBToken);
        jdbc.update("UPDATE studies SET status = 'RECRUITMENT' WHERE id IN (?, ?)", studyA, studyB);

        User inactiveResearcher = saveUser("Inativo", "inativo.res@test.local", UserRole.RESEARCHER);
        inactiveResearcher.deactivate();
        userRepository.saveAndFlush(inactiveResearcher);
        User pendingParticipant = userRepository.saveAndFlush(
                User.invitedParticipant("Pendente", "pendente.rf31@test.local", "{bcrypt}x"));

        registerCandidateViaApi(studyB, participantActive.getName(), participantActive.getEmail());

        // Concessão: somente ADMINISTRATOR
        for (String forbidden : List.of(coordinatorToken, researcherAToken, participantToken)) {
            mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                            .header(HttpHeaders.AUTHORIZATION, bearer(forbidden))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json(Map.of("userId", participantActive.getId(), "role", "RESEARCHER"))))
                    .andExpect(status().isForbidden());
        }

        // Concede vínculo RESEARCHER em A para participante ativo de B (preservando users.role=PARTICIPANT)
        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", participantActive.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION,
                        "/api/studies/" + studyA + "/memberships/" + participantActive.getId()))
                .andExpect(jsonPath("$.studyId").value(studyA))
                .andExpect(jsonPath("$.userId").value(participantActive.getId()))
                .andExpect(jsonPath("$.accountRole").value("PARTICIPANT"))
                .andExpect(jsonPath("$.role").value("RESEARCHER"))
                .andExpect(jsonPath("$.responsible").value(false));
        assertEquals(UserRole.PARTICIPANT,
                userRepository.findById(participantActive.getId()).orElseThrow().getRole());

        // Conflitos de POST /memberships
        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", researcherB.getId(), "role", "PARTICIPANT"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP"));

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", coordinator.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP"));

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", inactiveResearcher.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_NOT_ACTIVE"));

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", pendingParticipant.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_NOT_ACTIVE"));

        // Duplicidade no mesmo estudo (já RESEARCHER em A ou já PARTICIPANT em B)
        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", participantActive.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STUDY_MEMBERSHIP_CONFLICT"));

        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", participantActive.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STUDY_MEMBERSHIP_CONFLICT"));

        // Concorrência de POST duplicado no mesmo estudo
        List<Integer> concurrentStatuses = runTwoConcurrentCalls(
                () -> mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json(Map.of("userId", researcherB.getId(), "role", "RESEARCHER"))))
                        .andReturn().getResponse().getStatus(),
                () -> mockMvc.perform(post("/api/studies/{studyId}/memberships", studyA)
                                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json(Map.of("userId", researcherB.getId(), "role", "RESEARCHER"))))
                        .andReturn().getResponse().getStatus());
        assertEquals(1L, concurrentStatuses.stream().filter(s -> s == 201).count());
        assertEquals(1L, concurrentStatuses.stream().filter(s -> s == 409).count());

        // Ordenação em GET /memberships (responsável primeiro, depois co-pesquisadores, depois PARTICIPANT)
        User extraParticipant = saveUser("Zeca Participante", "zeca.part@test.local", UserRole.PARTICIPANT);
        registerCandidateViaApi(studyA, extraParticipant.getName(), extraParticipant.getEmail());

        mockMvc.perform(get("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(4)))
                .andExpect(jsonPath("$[0].userId").value(researcherA.getId()))
                .andExpect(jsonPath("$[0].responsible").value(true))
                .andExpect(jsonPath("$[0].role").value("RESEARCHER"))
                .andExpect(jsonPath("$[3].userId").value(extraParticipant.getId()))
                .andExpect(jsonPath("$[3].role").value("PARTICIPANT"));

        mockMvc.perform(get("/api/studies/{studyId}/memberships", studyA)
                        .param("role", "PARTICIPANT")
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].userId", contains(extraParticipant.getId().intValue())));

        // Leitura contextual: participante híbrido lê A (200), é bloqueado em B (403) e recebe 404 em inexistente
        mockMvc.perform(get("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/studies/{studyId}/memberships", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/studies/{studyId}/memberships", 999_999L)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isNotFound());

        // Participante puro (sem vínculo RESEARCHER) recebe 403 direto mesmo para estudo inexistente
        String pureParticipantToken = tokenFor(extraParticipant.getEmail());
        mockMvc.perform(get("/api/studies/{studyId}/memberships", 999_999L)
                        .header(HttpHeaders.AUTHORIZATION, bearer(pureParticipantToken)))
                .andExpect(status().isForbidden());

        // Proteções de DELETE /memberships/{userId}
        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyA, researcherA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CANNOT_REMOVE_STUDY_RESPONSIBLE"));

        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyA, extraParticipant.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PARTICIPANT_MEMBERSHIP_MANAGED_BY_STUDY_FLOW"));

        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyA, participantActive.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isForbidden());

        // Revogação de vínculo RESEARCHER não responsável tem efeito imediato sem novo login
        mockMvc.perform(delete("/api/studies/{studyId}/memberships/{userId}", studyA, participantActive.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/studies/{studyId}/memberships", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(participantToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void atomicSyncCoversHybridResearcherCandidateCancellationResponsibilityTransferUsersAndPatients()
            throws Exception {
        Long studyA = createStudyViaApi("Estudo A", researcherA.getId(), researcherAToken);
        Long studyB = createStudyViaApi("Estudo B", researcherB.getId(), researcherBToken);
        jdbc.update("UPDATE studies SET status = 'RECRUITMENT' WHERE id IN (?, ?)", studyA, studyB);

        // Pesquisadora de A não pode ser candidata em A (409 USER_ALREADY_RESEARCHER_IN_STUDY)
        mockMvc.perform(post("/api/studies/{studyId}/candidates", studyA)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Paula", "age", 34,
                                "email", researcherA.getEmail(), "phone", "83999990001"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_ALREADY_RESEARCHER_IN_STUDY"));

        // Pesquisadora de A pode ser candidata em B sem duplicar conta nem gerar código de ativação
        long usersBefore = userRepository.count();
        long candidateInB = registerCandidateViaApi(studyB, researcherA.getName(), researcherA.getEmail());
        assertEquals(usersBefore, userRepository.count());
        assertEquals(UserRole.RESEARCHER, userRepository.findById(researcherA.getId()).orElseThrow().getRole());
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                researcherA.getId(), studyB, StudyRole.PARTICIPANT));

        // Transferir responsabilidade de B para pesquisadora que é PARTICIPANT em B falha com 409
        mockMvc.perform(put("/api/studies/{studyId}", studyB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherBToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "title", "Estudo B",
                                "objective", "Objetivo B",
                                "responsibleUserId", researcherA.getId(),
                                "startDate", START.toString(),
                                "endDate", END.toString(),
                                "participantLimit", 20))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_ALREADY_PARTICIPANT_IN_STUDY"));

        // Promover pesquisadora com vínculo PARTICIPANT para COORDINATOR/ADMINISTRATOR falha com 409
        mockMvc.perform(put("/api/users/{id}", researcherA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("name", "Paula", "email", researcherA.getEmail(),
                                "role", "COORDINATOR"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("USER_HAS_PARTICIPANT_MEMBERSHIP"));

        // Excluir pesquisadora com vínculo em study_memberships falha com 409
        mockMvc.perform(delete("/api/users/{id}", researcherA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isConflict());

        // GET /api/patients inclui pesquisadora híbrida com staffAccount=true e bloqueia desativação/arquivamento
        mockMvc.perform(get("/api/patients")
                        .param("search", researcherA.getEmail())
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].userId").value(researcherA.getId()))
                .andExpect(jsonPath("$[0].staffAccount").value(true))
                .andExpect(jsonPath("$[0].studies[0].studyId").value(studyB));

        mockMvc.perform(post("/api/patients/{userId}/deactivate", researcherA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STAFF_ACCOUNT_MANAGED_IN_USERS"));

        mockMvc.perform(post("/api/patients/{userId}/archive-expired", researcherA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STAFF_ACCOUNT_MANAGED_IN_USERS"));

        // Participante incluído em B: bloqueia desativação da pesquisadora via /api/users até RF16
        jdbc.update("UPDATE candidates SET eligibility_status = 'ELIGIBLE' WHERE id = ?", candidateInB);
        jdbc.update("""
                INSERT INTO simulated_consents (candidate_id, status, recorded_at, locked_after_inclusion)
                VALUES (?, 'GRANTED', ?, TRUE)
                """, candidateInB, Timestamp.from(Instant.now()));
        Long participantInB = insertLegacyParticipant(studyB, candidateInB, "ACTIVE");

        mockMvc.perform(patch("/api/users/{id}/deactivate", researcherA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PATIENT_HAS_ACTIVE_PARTICIPATION"));

        // Após retirada RF16, a desativação em /api/users passa a ser aceita
        mockMvc.perform(post("/api/studies/{studyId}/participants/{participantId}/withdrawal", studyB, participantInB)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Retirada voluntária\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(patch("/api/users/{id}/deactivate", researcherA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        // Cancelar candidatura antes da inclusão remove o vínculo PARTICIPANT em study_memberships
        Long studyC = createStudyViaApi("Estudo C", researcherB.getId(), researcherBToken);
        jdbc.update("UPDATE studies SET status = 'RECRUITMENT' WHERE id = ?", studyC);
        User otherResearcher = saveUser("Clara Pesquisadora", "clara.res@test.local", UserRole.RESEARCHER);
        long candidateInC = registerCandidateViaApi(studyC, otherResearcher.getName(), otherResearcher.getEmail());
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                otherResearcher.getId(), studyC, StudyRole.PARTICIPANT));

        mockMvc.perform(post("/api/studies/{studyId}/candidates/{candidateId}/cancellation", studyC, candidateInC)
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Desistência antes da inclusão\"}"))
                .andExpect(status().isOk());
        assertFalse(membershipRepository.existsByUserIdAndStudyId(otherResearcher.getId(), studyC));

        // Após cancelamento em C, conta pode receber vínculo RESEARCHER em C e assumir responsabilidade
        mockMvc.perform(put("/api/studies/{studyId}", studyC)
                        .header(HttpHeaders.AUTHORIZATION, bearer(researcherBToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "title", "Estudo C",
                                "objective", "Objetivo C",
                                "responsibleUserId", otherResearcher.getId(),
                                "startDate", START.toString(),
                                "endDate", END.toString(),
                                "participantLimit", 20))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responsibleUserId").value(otherResearcher.getId()));
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                otherResearcher.getId(), studyC, StudyRole.RESEARCHER));
        assertTrue(membershipRepository.existsByUserIdAndStudyIdAndRole(
                researcherB.getId(), studyC, StudyRole.RESEARCHER));

        // Conta PARTICIPANT com vínculo RESEARCHER em A também aparece com staffAccount=true em /api/patients
        mockMvc.perform(post("/api/studies/{studyId}/memberships", studyC)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", participantActive.getId(), "role", "RESEARCHER"))))
                .andExpect(status().isCreated());
        mockMvc.perform(get("/api/patients")
                        .param("search", participantActive.getEmail())
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].staffAccount").value(true));
        mockMvc.perform(post("/api/patients/{userId}/deactivate", participantActive.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(coordinatorToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STAFF_ACCOUNT_MANAGED_IN_USERS"));
    }

    private Long createStudyViaApi(String title, Long responsibleUserId, String token) throws Exception {
        String response = mockMvc.perform(post("/api/studies")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "title", title,
                                "objective", "Objetivo " + title,
                                "responsibleUserId", responsibleUserId,
                                "startDate", START.toString(),
                                "endDate", END.toString(),
                                "participantLimit", 20))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(response).get("id").asLong();
    }

    private long registerCandidateViaApi(Long studyId, String name, String email) throws Exception {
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

    private Long insertLegacyCandidate(Long studyId, User user, boolean cancelled) {
        if (cancelled) {
            return jdbc.queryForObject("""
                    INSERT INTO candidates (study_id, name, name_key, age, eligibility_status,
                                            email, phone, user_id, cancellation_reason,
                                            cancelled_at, cancelled_by_user_id)
                    VALUES (?, ?, ?, 30, 'PENDING', ?, '83999990000', ?, 'Cancelado legado', ?, ?)
                    RETURNING id
                    """, Long.class, studyId, user.getName(), user.getName().toLowerCase(),
                    user.getEmail(), user.getId(), Timestamp.from(Instant.now()), coordinator.getId());
        }
        return jdbc.queryForObject("""
                INSERT INTO candidates (study_id, name, name_key, age, eligibility_status,
                                        email, phone, user_id)
                VALUES (?, ?, ?, 30, 'ELIGIBLE', ?, '83999990000', ?)
                RETURNING id
                """, Long.class, studyId, user.getName(), user.getName().toLowerCase(),
                user.getEmail(), user.getId());
    }

    private Long insertLegacyParticipant(Long studyId, Long candidateId, String status) {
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

    private List<Integer> runTwoConcurrentCalls(Callable<Integer> first, Callable<Integer> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Future<Integer> f1 = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return first.call();
            });
            Future<Integer> f2 = executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return second.call();
            });
            return List.of(f1.get(30, TimeUnit.SECONDS), f2.get(30, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    private String json(Object body) throws Exception {
        return objectMapper.writeValueAsString(body);
    }
}
