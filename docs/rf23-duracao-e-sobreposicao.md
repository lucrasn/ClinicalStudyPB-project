# RF23 — Duração e Prevenção de Sobreposição de Visitas (Desenho Técnico e Contrato)

> **Tarefa:** `T37.1` (PBI-37 — Sprint 5)  
> **Contrato OpenAPI:** [`backend/openapi.yaml`](../backend/openapi.yaml) (`v1.13.0`)  
> **Requisitos relacionados:** RF06, RF12, RF13, RF18, RF19, RF23, RF24

---

## 1. Objetivo e Decisões de Negócio

O **RF23** adiciona o registro da **duração das visitas** (no protocolo, no agendamento e no reagendamento) e impede agendamentos ou reagendamentos com **sobreposição de horários para o mesmo participante**, aplicando a validação na API e refletindo início, término e duração nas interfaces Web e Mobile.

### Decisões acordadas (T37.1)

1. **Unidade, faixa válida e retrocompatibilidade:**
   - A duração é expressa em minutos inteiros (`durationMinutes`, `INTEGER`, `1 <= durationMinutes <= 1440`, isto é, de 1 minuto até 24 horas).
   - **Backfill legado e omissão por clientes antigos:** registros já existentes em `planned_visits` e `scheduled_visits` recebem `duration_minutes = 60`. Em `POST /api/studies/{studyId}/planned-visits`, omitir `durationMinutes` assume `60`; em `PUT /api/studies/{studyId}/planned-visits/{plannedVisitId}`, omitir `durationMinutes` preserva a duração atual da visita prevista.
   - Em `POST /api/studies/{studyId}/participants/{participantId}/visits`, `durationMinutes` é opcional: quando omitido, herda `plannedVisit.durationMinutes`.
   - Em `POST /api/studies/{studyId}/reschedule-requests/{requestId}/decision`:
     - Com `decision = ACCEPTED`, `durationMinutes` é opcional: quando omitido, herda `originalVisit.durationMinutes`.
     - Com `decision = DECLINED`, `durationMinutes` não deve ser enviado (`400 RESCHEDULE_NEW_DURATION_NOT_ALLOWED`).
2. **Imutabilidade retroativa da agenda:** editar `durationMinutes` de uma `PlannedVisit` no protocolo afeta **apenas novos agendamentos**; visitas já gravadas em `scheduled_visits` mantêm sua própria `duration_minutes` e `ends_at`, preservando o histórico e evitando conflitos retroativos.
3. **Modelo temporal (intervalo semiaberto e fuso):**
   - Cada visita agendada ocupa o intervalo semiaberto **$[\text{scheduledAt}, \text{endsAt})$** em UTC (`TIMESTAMPTZ` / `Instant`), onde $\text{endsAt} = \text{scheduledAt} + \text{durationMinutes}$.
   - **Intervalos adjacentes são válidos:** uma visita de `09:00–10:00` e outra de `10:00–11:00` não se sobrepõem (`10:00 < 10:00` é falso).
   - **Janela do período do estudo (`America/Fortaleza`):** tanto a data civil de `scheduledAt` quanto a data civil do último instante ocupado (`endsAt.minusNanos(1)`) no fuso `America/Fortaleza` devem estar dentro de `[study.startDate, study.endDate]`. Assim, uma visita das `23:00` às `00:00` no último dia (`endDate`) continua válida, enquanto `23:30` às `00:30` do dia seguinte retorna `400 VISIT_DATE_OUTSIDE_STUDY_PERIOD`.
4. **Escopo do conflito e status bloqueantes:**
   - **Escopo:** por **`participant_id`** (mesma participação no estudo), alinhado à `T37.3` e ao bloqueio pessimista já existente (`study -> participant`).
   - **Status bloqueantes:** todas as visitas **não canceladas** (`status <> 'CANCELLED'`, isto é, `SCHEDULED`, `DONE` e `ABSENT`). Visitas `CANCELLED` nunca bloqueiam horários.
   - **Reagendamento aceito (`decision = ACCEPTED`):** a checagem de conflito exclui explicitamente a própria visita original (`id <> originalVisit.id`), cancelada atomicamente na mesma transação — permitindo deslocar uma visita para um horário parcialmente sobreposto ao seu horário anterior (ex.: de `09:00–10:00` para `09:30–10:30`).

---

## 2. Modelo de Dados e Migração (`T37.2` — João)

### 2.1 Nova migração Flyway: `V20__add_visit_duration.sql`

> A última migração existente é `V19__create_study_memberships.sql`. A migração `V20` deve ser **aditiva**, preservar todos os IDs e dados legados e deixar o backfill verificável via `CHECK` constraints.

```sql
ALTER TABLE planned_visits
    ADD COLUMN duration_minutes INTEGER NOT NULL DEFAULT 60,
    ADD CONSTRAINT ck_planned_visit_duration
        CHECK (duration_minutes >= 1 AND duration_minutes <= 1440);

ALTER TABLE scheduled_visits
    ADD COLUMN duration_minutes INTEGER NOT NULL DEFAULT 60,
    ADD COLUMN ends_at TIMESTAMPTZ;

-- Backfill determinístico para visitas agendadas legadas (sem alterar IDs nem datas)
UPDATE scheduled_visits
SET ends_at = scheduled_at + make_interval(mins => duration_minutes)
WHERE ends_at IS NULL;

ALTER TABLE scheduled_visits
    ALTER COLUMN ends_at SET NOT NULL,
    ADD CONSTRAINT ck_scheduled_visit_duration
        CHECK (duration_minutes >= 1 AND duration_minutes <= 1440),
    ADD CONSTRAINT ck_scheduled_visit_ends_at
        CHECK (ends_at = scheduled_at + make_interval(mins => duration_minutes));

-- Índice parcial para consulta rápida de conflitos de intervalo (ignora CANCELLED)
CREATE INDEX ix_scheduled_visits_participant_active_interval
    ON scheduled_visits (participant_id, scheduled_at, ends_at)
    WHERE status <> 'CANCELLED';
```

> **Nota sobre `visit_reschedule_requests`:** como `visit_reschedule_requests` já referencia `scheduled_visit_id` (visita original) e `new_scheduled_visit_id` (nova visita criada em `ACCEPTED`), `originalDurationMinutes`/`originalEndsAt` e `newDurationMinutes`/`newEndsAt` podem ser lidos diretamente via `JOIN`/carregamento em lote de `scheduled_visits` (sem duplicar colunas), mantendo `visit_reschedule_requests` enxuta e consistente.

### 2.2 Alterações de domínio, serviços e DTOs na `T37.2`

- **Módulo `visits` (`PlannedVisit`, `PlannedVisitRequest`, `PlannedVisitResponse`, `PlannedVisitService`, `PlannedVisitLookup`):**
  - Persistir `duration_minutes` (default `60` no `POST` quando `null`; preservar o valor existente no `PUT` quando `null`).
  - Validar `1 <= durationMinutes <= 1440`; fora da faixa lançar `400` com `code = INVALID_VISIT_DURATION`.
  - Expor `durationMinutes` em `PlannedVisitResponse` e em `PlannedVisitLookup` para o módulo `scheduling` herdar o valor no agendamento.
- **Módulo `scheduling` (`ScheduledVisit`, `ScheduledVisitCreateRequest`, `ScheduledVisitResponse`, `RescheduleRequestDecisionRequest`, `VisitRescheduleRequestResponse`, `VisitRescheduleRequestSummaryResponse`):**
  - Persistir `duration_minutes` e `ends_at = scheduledAt.plus(durationMinutes, ChronoUnit.MINUTES)` (ambos normalizados com `truncatedTo(ChronoUnit.MICROS)`).
  - Validar `1 <= durationMinutes <= 1440` (`400 INVALID_VISIT_DURATION`) e proibir `durationMinutes` em `decision = DECLINED` (`400 RESCHEDULE_NEW_DURATION_NOT_ALLOWED`).
  - Validar janela do estudo cobrindo `scheduledAt` e `endsAt.minusNanos(1)` no fuso `America/Fortaleza` (`400 VISIT_DATE_OUTSIDE_STUDY_PERIOD`).
  - Expor `durationMinutes` e `endsAt` em `ScheduledVisitResponse` (automaticamente refletido no histórico `RF15`) e os campos aditivos de duração/término nos DTOs de reagendamento.
- **Módulo `me` (`ParticipantVisitResponse`, `ParticipantVisitView`, `ParticipantRescheduleRequestResponse`, `ParticipantSelfService`):**
  - Expor `durationMinutes` e `endsAt` em `ParticipantVisitResponse` e `newDurationMinutes`/`newEndsAt` em `ParticipantRescheduleRequestResponse` quando `status = ACCEPTED`.
- **Rotas OpenAPI (`OpenApiContractIntegrationTest.PLANNED`):** nenhuma nova rota foi criada; `PLANNED` permanece `Set.of()`.

---

## 3. Regra de Sobreposição e Concorrência (`T37.3` — João)

### 3.1 Predicado matemático de sobreposição

Duas visitas com intervalos semiabertos $[s_1, e_1)$ e $[s_2, e_2)$ se sobrepõem **se e somente se**:

$$s_1 < e_2 \;\land\; s_2 < e_1$$

Consulta no `ScheduledVisitRepository` (atendida pelo índice parcial `ix_scheduled_visits_participant_active_interval`):

```sql
-- Para novo agendamento (POST /participants/{participantId}/visits):
SELECT EXISTS (
    SELECT 1
    FROM scheduled_visits
    WHERE participant_id = :participantId
      AND status <> 'CANCELLED'
      AND scheduled_at < :newEndsAt
      AND ends_at > :newScheduledAt
)

-- Para aceite de reagendamento (POST /reschedule-requests/{requestId}/decision):
SELECT EXISTS (
    SELECT 1
    FROM scheduled_visits
    WHERE participant_id = :participantId
      AND id <> :excludedVisitId
      AND status <> 'CANCELLED'
      AND scheduled_at < :newEndsAt
      AND ends_at > :newScheduledAt
)
```

Verificações de borda garantidas por esse predicado:
- **Adjacência exata:** existente `[09:00, 10:00)`, nova `[10:00, 11:00)` → `09:00 < 11:00` (true) e `10:00 > 10:00` (**false**) → **permitido**.
- **Início antes e término exato no início da existente:** existente `[10:00, 11:00)`, nova `[09:00, 10:00)` → `10:00 < 10:00` (**false**) → **permitido**.
- **Sobreposição de 1 minuto:** existente `[09:00, 10:00)`, nova `[09:59, 10:59)` → `09:00 < 10:59` (true) e `10:00 > 09:59` (true) → **`409 VISIT_TIME_CONFLICT`**.
- **Visita `CANCELLED` no mesmo horário:** ignorada por `status <> 'CANCELLED'` → **permitido**.
- **Visita `DONE` ou `ABSENT` no mesmo horário:** bloqueia por `status <> 'CANCELLED'` → **`409 VISIT_TIME_CONFLICT`**.

### 3.2 Precedência de validações

1. Validações de formato e entrada (`400`): `INVALID_VISIT_DURATION`, `RESCHEDULE_NEW_DATE_REQUIRED`, `RESCHEDULE_NEW_DATE_NOT_ALLOWED`, `RESCHEDULE_NEW_DURATION_NOT_ALLOWED`, `VISIT_DATE_NOT_FUTURE`, `VISIT_DATE_OUTSIDE_STUDY_PERIOD`, `PLANNED_VISIT_NOT_IN_STUDY`.
2. Escopo e existência (`404`): estudo, participante ou solicitação inexistente.
3. Conflitos de estado (`409`, na ordem):
   - `VERSION_MISMATCH` (em decisão de reagendamento)
   - `STUDY_READ_ONLY` / `STUDY_STATUS_DOES_NOT_ALLOW_SCHEDULING`
   - `PARTICIPANT_WITHDRAWN`
   - `RESCHEDULE_REQUEST_NOT_PENDING` / `VISIT_OUTCOME_FINAL`
   - `VISIT_ALREADY_SCHEDULED` (mesma `plannedVisitId` já em `SCHEDULED` ou `DONE`)
   - **`VISIT_TIME_CONFLICT`** (sobreposição de intervalo com outra visita não cancelada da mesma participação)

### 3.3 Estratégia de concorrência (sem deadlock e sem extensão extra)

- Tanto `ScheduledVisitService.schedule` quanto `VisitRescheduleService.decideRequest` já adquirem bloqueio pessimista na ordem estável **`study -> participant`** (`studyService.lockForScheduling(studyId)` → `participantSchedulingLookup.lockForScheduling(studyId, participantId)`).
- Como toda escrita que cria ou reagenda uma visita daquela participação serializa sobre o lock `FOR UPDATE` da linha `participants (id = participantId)`:
  - Duas requisições simultâneas tentando agendar visitas distintas (`plannedVisit A` e `plannedVisit B`) em horários sobrepostos para o mesmo participante executam estritamente em sequência: a primeira persiste (`201`) e a segunda enxerga o registro commitado e falha com **`409 VISIT_TIME_CONFLICT`**.
  - Um agendamento concorrente com um aceite de reagendamento para o mesmo participante também serializa no mesmo lock, sem deadlock e sem depender de `CREATE EXTENSION btree_gist` (que exige superuser em ambientes gerenciados).

---

## 4. Impacto por Frente

### 4.1 Web 2 (`T37.4` — Gabi)

Arquivos mapeados no repositório:
- **Tipos e serviços:**
  - `web/src/types/visita-prevista.ts`, `web/src/services/visitas-previstas.ts`: adicionar `durationMinutes` no payload e no tipo retornado.
  - `web/src/types/visita-agendada.ts`, `web/src/services/visitas-agendadas.ts`: adicionar `durationMinutes` e `endsAt` em `ScheduledVisit` e `durationMinutes?` na criação.
  - `web/src/types/solicitacao-reagendamento.ts`, `web/src/services/solicitacoes-reagendamento.ts`: adicionar `originalDurationMinutes`, `originalEndsAt`, `newDurationMinutes`, `newEndsAt` e `durationMinutes?` na decisão `ACCEPTED`.
- **Protocolo (RF06):**
  - `web/src/components/estudos/visitas-previstas/ModalVisitaPrevista.tsx`: campo numérico "Duração prevista (minutos)" (default `60`, `min=1`, `max=1440`, validação inline clara).
  - `web/src/components/estudos/visitas-previstas/CartaoVisita.tsx`: exibir a duração prevista da visita.
- **Agenda e reagendamento (RF12/RF19/RF23):**
  - `web/src/components/visitas/ModalAgendarVisita.tsx`: pré-preencher `durationMinutes` com a duração da visita prevista selecionada, permitir ajuste (`1..1440`), exibir o **horário de término calculado** em tempo real e mapear `409 VISIT_TIME_CONFLICT` e `400 INVALID_VISIT_DURATION` para mensagens claras ao coordenador.
  - `web/src/components/visitas/ModalDecisaoReagendamento.tsx`: ao selecionar `ACCEPTED`, pré-preencher `durationMinutes` com `originalDurationMinutes`, exibir o término calculado e tratar `409 VISIT_TIME_CONFLICT` e `400 INVALID_VISIT_DURATION` (em `DECLINED`, não enviar `durationMinutes`).
  - `web/src/components/visitas/ListaVisitasAgendadas.tsx`, `VisitasParticipante.tsx` e `SolicitacoesReagendamento.tsx`: exibir faixa `início – fim` e duração (`ex.: 09:00 – 10:00 (60 min)`).

### 4.2 Mobile (`T37.5` — Leonardo)

Arquivos mapeados no repositório:
- **Tipos e formatação:**
  - `mobile/src/services/visits/visitTypes.ts`: adicionar `durationMinutes` e `endsAt` em `ParticipantVisit` (obrigatórios em `upcoming` e `history` no contrato RF23 após `V20`, podendo o app manter fallback defensivo apenas para versões anteriores da API), além de `newDurationMinutes?` e `newEndsAt?` em `ParticipantRescheduleRequest` (sempre presentes em conjunto com `newScheduledVisitId` e `newScheduledAt` quando `status = ACCEPTED`, e todos ausentes em `PENDING`, `DECLINED` e `CANCELLED`).
  - `mobile/src/services/protocol/protocolTypes.ts`: adicionar `durationMinutes?: number` em `PlannedVisit`.
  - `mobile/src/services/format/dateFormat.ts` e `mobile/src/services/visits/visitPresentation.ts`: formatar início, término (`endsAt`) e duração no fuso do projeto (`America/Fortaleza`) sem implementar lógica paralela de conflito no cliente (a fonte de verdade continua na API).
- **Telas e componentes:**
  - `mobile/src/app/visits/index.tsx` e `mobile/src/app/visits/[visitId].tsx`: exibir intervalo `início – fim` e duração da visita em `upcoming` e `history` (com tolerância defensiva caso consuma versão pré-RF23 da API).
  - `mobile/src/components/protocol/PlannedVisitCard.tsx` e `mobile/src/components/visits/RescheduleRequestSummary.tsx`: exibir duração prevista e, em reagendamento `ACCEPTED`, o novo intervalo (`newScheduledAt` – `newEndsAt`, `newDurationMinutes`) correspondente à nova visita em `upcoming`, sem confundir com a duração anterior da visita cancelada em `history`.

---

## 5. Tabela Consolidada de Códigos de Erro (RF23)

| HTTP | `code` | Rotas | Condição |
| :---: | --- | --- | --- |
| `400` | `INVALID_VISIT_DURATION` | `POST/PUT /api/studies/{studyId}/planned-visits*`, `POST /api/studies/{studyId}/participants/{participantId}/visits`, `POST /api/studies/{studyId}/reschedule-requests/{requestId}/decision` (`ACCEPTED`) | `durationMinutes <= 0` ou `durationMinutes > 1440`. |
| `400` | `RESCHEDULE_NEW_DURATION_NOT_ALLOWED` | `POST /api/studies/{studyId}/reschedule-requests/{requestId}/decision` | `durationMinutes` enviado junto com `decision=DECLINED`. |
| `400` | `VISIT_DATE_OUTSIDE_STUDY_PERIOD` | `POST .../participants/{participantId}/visits`, `POST .../reschedule-requests/{requestId}/decision` (`ACCEPTED`) | Data civil de `scheduledAt` ou de `endsAt - 1 ns` (no fuso `America/Fortaleza`) fora de `[startDate, endDate]`. |
| `409` | `VISIT_TIME_CONFLICT` | `POST .../participants/{participantId}/visits`, `POST .../reschedule-requests/{requestId}/decision` (`ACCEPTED`) | Intervalo `[scheduledAt, endsAt)` sobrepõe outra visita não cancelada (`status <> CANCELLED`) da mesma participação. |

---

## 6. Matriz de Testes e QA (`T37.6` — Nidlan)

| ID | Cenário | Critério RF23 | Resultado Esperado |
| --- | --- | :---: | --- |
| **CT-RF23-01** | Duração inválida (`0`, `-15`, `1441`) no protocolo, agendamento e aceite de reagendamento | 1, 5 | `400 INVALID_VISIT_DURATION` sem persistir alterações. |
| **CT-RF23-02** | Limites válidos de duração (`1` min e `1440` min) e omissão no `POST` de agendamento | 1 | `201`; omissão herda `plannedVisit.durationMinutes` e calcula `endsAt = scheduledAt + durationMinutes`. |
| **CT-RF23-03** | Sobreposição parcial (ex.: `09:00–10:00` existente e tentativa `09:30–10:30` ou `08:30–09:30`) | 2, 5 | `409 VISIT_TIME_CONFLICT` sem criar visita. |
| **CT-RF23-04** | Sobreposição contida ou idêntica (`09:00–11:00` vs `09:30–10:00` e vice-versa) | 2, 5 | `409 VISIT_TIME_CONFLICT`. |
| **CT-RF23-05** | Intervalos adjacentes exatos (`09:00–10:00` seguido de `10:00–11:00`, e `08:00–09:00` antes) | 4 | `201` (ambas aceitas sem conflito). |
| **CT-RF23-06** | Visita `CANCELLED` no mesmo horário (`09:00–10:00`) | 3 | `201` ao agendar outra visita em `09:00–10:00` (cancelada não bloqueia). |
| **CT-RF23-07** | Visita `DONE` ou `ABSENT` no mesmo horário (`09:00–10:00`) | 2, 3, 5 | `409 VISIT_TIME_CONFLICT` (somente `CANCELLED` libera horário). |
| **CT-RF23-08** | Reagendamento `ACCEPTED` sobrepondo outra visita ativa do mesmo participante | 2, 5 | `409 VISIT_TIME_CONFLICT`; visita original e pedido `PENDING` permanecem intactos. |
| **CT-RF23-09** | Reagendamento `ACCEPTED` deslocando a visita sobre seu próprio horário antigo (`09:00–10:00` → `09:30–10:30`) | 2, 3 | `200`; visita original passa a `CANCELLED` e nova visita `09:30–10:30` é criada atomicamente. |
| **CT-RF23-10** | Virada de meia-noite no `endDate` (`23:00` + `60 min` vs `23:30` + `60 min` em `America/Fortaleza`) | 2, 5 | `23:00–00:00` retorna `201`; `23:30–00:30` retorna `400 VISIT_DATE_OUTSIDE_STUDY_PERIOD`. |
| **CT-RF23-11** | Concorrência real: duas threads agendando horários sobrepostos simultaneamente para a mesma participação | 5 | Exatamente uma recebe `201` e a outra recebe `409 VISIT_TIME_CONFLICT`; apenas 1 registro sobreposto persiste. |
| **CT-RF23-12** | Migração `V20` e edição posterior da duração no protocolo | 6 | Visitas legadas recebem `durationMinutes=60` e `endsAt` consistente em `upcoming` e `history`; editar `PlannedVisit.durationMinutes` não altera visitas já agendadas. |
| **CT-RF23-13** | Visão do participante em `GET /api/me/visits` após reagendamento `ACCEPTED` com mudança de duração (`60 min` → `90 min`) | 1, 2, 6 | Visita original cancelada aparece em `history` com `durationMinutes=60`, `endsAt` original e `rescheduleRequest` (`status=ACCEPTED`) trazendo juntos `newScheduledVisitId`, `newScheduledAt`, `newDurationMinutes=90` e `newEndsAt` da nova visita; nova visita vigente aparece em `upcoming` com `durationMinutes=90` e mesmo `endsAt`. Em `PENDING`, `DECLINED` e `CANCELLED`, os quatro campos `new*` ficam ausentes. |

---

## 7. Compatibilidade e Reversão

- **Retrocompatibilidade de API:** todos os novos campos (`durationMinutes`, `endsAt`, `originalDurationMinutes`, `originalEndsAt`, `newDurationMinutes`, `newEndsAt`) são aditivos; requisições antigas que omitam `durationMinutes` continuam funcionando usando o default (`60` no protocolo, herança da visita prevista no agendamento e herança da visita original no reagendamento).
- **Compatibilidade de banco:** `V20` apenas adiciona colunas e índice parcial, sem renomear ou remover colunas existentes.
- **Reversão segura (se necessária antes do corte em produção):** reverter o código da aplicação e remover o índice/colunas adicionadas (`DROP INDEX IF EXISTS ix_scheduled_visits_participant_active_interval; ALTER TABLE scheduled_visits DROP COLUMN IF EXISTS ends_at, DROP COLUMN IF EXISTS duration_minutes; ALTER TABLE planned_visits DROP COLUMN IF EXISTS duration_minutes;`), preservando intactas todas as visitas, desfechos, solicitações e resultados existentes.
