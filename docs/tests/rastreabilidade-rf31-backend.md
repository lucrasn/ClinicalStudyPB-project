# Matriz de Rastreabilidade — RF31 Backend (T36.4)

> **Tarefa:** `T36.4` (PBI-36 — Sprint 5)  
> **Requisito:** RF31 — Identidade única e papéis por estudo  
> **Documento de referência:** [`docs/rf31-identidade-e-papeis.md`](../rf31-identidade-e-papeis.md)

## Cobertura dos critérios CT-RF31-01 a CT-RF31-12

| ID | Cenário | Critério RF31 | Classe e método de teste |
| --- | --- | :---: | --- |
| **CT-RF31-01** | Mesma conta pesquisadora no Estudo A cadastrada como candidata no Estudo B sem duplicar conta nem código de ativação; `/api/me/context` híbrido | 1, 2, 7 | `Rf31BackendAcceptanceIntegrationTest.mesmaContaPesquisadoraEmAEParticipanteEmBUsaMesmaCredencialWebEMobile_CT_RF31_01_09`, `ContextualAuthorizationIntegrationTest.authContextAndLoginResponseReflectAllRolesHybridMembershipsAndRestrictedSession` |
| **CT-RF31-02** | Participante ativado em B recebe vínculo `RESEARCHER` em A via `ADMINISTRATOR` mantendo `users.role=PARTICIPANT` | 1, 2 | `Rf31BackendAcceptanceIntegrationTest.revogacaoDeVinculoPesquisadorTemEfeitoImediatoSemNovoLogin_CT_RF31_02_10`, `StudyMembershipMigrationAndIntegrationTest.membershipEndpointsEnforcePermissionsOrderingConflictsConcurrencyAndImmediateRevocation` |
| **CT-RF31-03** | Bloqueio no mesmo estudo: pesquisadora de A não pode ser candidata em A (`409 USER_ALREADY_RESEARCHER_IN_STUDY`) | 1, 5 | `Rf31BackendAcceptanceIntegrationTest.contaPesquisadoraEmANaoPodeAgirNemLerComoPesquisadoraEmB_CT_RF31_03_04_07`, `StudyMembershipMigrationAndIntegrationTest.atomicSyncCoversHybridResearcherCandidateCancellationResponsibilityTransferUsersAndPatients` |
| **CT-RF31-04** | Bloqueio no mesmo estudo: participante de B não pode virar pesquisadora em B (`409 STUDY_MEMBERSHIP_CONFLICT` e `409 USER_ALREADY_PARTICIPANT_IN_STUDY`) | 1, 5 | `Rf31BackendAcceptanceIntegrationTest.contaPesquisadoraEmANaoPodeAgirNemLerComoPesquisadoraEmB_CT_RF31_03_04_07` |
| **CT-RF31-05** | Somente `ADMINISTRATOR` gerencia `POST/DELETE /api/studies/{studyId}/memberships*`; demais perfis recebem `403` | 2, 5 | `Rf31BackendAcceptanceIntegrationTest.administradorECoordenadorSaoBloqueadosEmDualidadeDePapeis_CT_RF31_05_06` |
| **CT-RF31-06** | `ADMINISTRATOR` e `COORDINATOR` bloqueados em dualidade (`409 EMAIL_BELONGS_TO_STAFF` e `409 ROLE_NOT_ELIGIBLE_FOR_STUDY_MEMBERSHIP`) | 2, 5 | `Rf31BackendAcceptanceIntegrationTest.administradorECoordenadorSaoBloqueadosEmDualidadeDePapeis_CT_RF31_05_06` |
| **CT-RF31-07** | Proibição (`403`) de agir (PUT estudo, PATCH status, POST critérios/visitas previstas, PUT resultados, POST/DELETE memberships) e ler como pesquisadora no Estudo B | 3, 5 | `Rf31BackendAcceptanceIntegrationTest.contaPesquisadoraEmANaoPodeAgirNemLerComoPesquisadoraEmB_CT_RF31_03_04_07`, `ContextualAuthorizationIntegrationTest.crossStudyIsolationMatrixEnforcesScopeAnd404Before403Precedence` |
| **CT-RF31-08** | Isolamento dos dados próprios em `/api/me/*`: apenas dados próprios de B; IDs de terceiros (em A ou B) retornam `404` | 4, 5 | `Rf31BackendAcceptanceIntegrationTest.acessoProprioNoMobileIsolaDadosDeTerceirosEAtualizaAoCancelarCandidatura_CT_RF31_08_11`, `ContextualAuthorizationIntegrationTest.meRoutesAllowHybridResearcherAndIsolateOnlyOwnParticipantData` |
| **CT-RF31-09** | Mesma credencial atua na Web (protocolo e resultados em A) e no Mobile (aceite de convite, consultas, confirmação de presença, reagendamento e retirada voluntária em B) | 1, 6 | `Rf31BackendAcceptanceIntegrationTest.mesmaContaPesquisadoraEmAEParticipanteEmBUsaMesmaCredencialWebEMobile_CT_RF31_01_09` |
| **CT-RF31-10** | Revogação de vínculo `RESEARCHER` não responsável tem efeito imediato (`403`) sem novo login, preservando `/api/me/*` em B | 2, 3, 5 | `Rf31BackendAcceptanceIntegrationTest.revogacaoDeVinculoPesquisadorTemEfeitoImediatoSemNovoLogin_CT_RF31_02_10`, `ContextualAuthorizationIntegrationTest.hybridParticipantCoResearcherWriteBoundariesAndImmediateRevocationWithoutRelogin` |
| **CT-RF31-11** | Cancelamento de candidatura antes da inclusão remove vínculo `PARTICIPANT`, preserva histórico `CANCELLED` e revoga `/api/me/*` (`403`) imediatamente | 5, 7 | `Rf31BackendAcceptanceIntegrationTest.acessoProprioNoMobileIsolaDadosDeTerceirosEAtualizaAoCancelarCandidatura_CT_RF31_08_11` |
| **CT-RF31-12** | Migração `V19` com backfill idempotente preserva IDs, rotas e fluxos legados na API para pesquisador, participante `ACTIVE`, participante `WITHDRAWN`, candidato `CANCELLED` e coordenador | 7 | `Rf31BackendAcceptanceIntegrationTest.dadosLegadosAposBackfillV19PreservamRotasEFluxosAnterioresNaApi_CT_RF31_12`, `StudyMembershipMigrationAndIntegrationTest.backfillIsIdempotentPreservesLegacyIdsAndEnforcesDatabaseConstraints` |

## Cobertura JaCoCo configurada no `backend/pom.xml`

- **Pacote (`PACKAGE >= 80%` linhas):** `*memberships*`.
- **Classes críticas (`CLASS >= 80%` linhas):** `*StudyMembershipService`, `*StudyMembershipSyncService`, `*StudyAccessService`, `*AuthContextService`.
- **Bundle global (`BUNDLE >= 80%` linhas):** todo o backend.
