package clinicalstudypb.me.api;

import clinicalstudypb.me.application.ParticipantSelfService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expõe ao app os estudos, as visitas e as ações de confirmação/reagendamento do participante
 * autenticado (RF17, RF18 e RF19). Só o perfil PARTICIPANT acessa; a conta vem do token.
 *
 * @author Allan Guilherme
 * @author Lucas N. de Araújo
 * @since 2026-11-17
 * @version 0.0.2
 */
@RestController
@RequestMapping("/api/me")
@Tag(name = "Dados do participante", description = "Estudos e visitas do participante autenticado (app)")
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("@studyAccess.hasParticipantAccess()")
public class ParticipantSelfController {

    private final ParticipantSelfService participantSelfService;

    /**
     * Recebe o serviço da conta autenticada.
     *
     * @param participantSelfService estudos, visitas e ações da conta
     */
    public ParticipantSelfController(ParticipantSelfService participantSelfService) {
        this.participantSelfService = participantSelfService;
    }

    /**
     * Lista os estudos em que a conta autenticada participa.
     *
     * @return participações ativas ou retiradas, da inclusão mais recente para a mais antiga
     */
    @GetMapping("/studies")
    @Operation(summary = "Lista os estudos do participante autenticado (RF17, T23.1)",
            description = "Somente PARTICIPANT. Participações ativas ou retiradas da própria conta "
                    + "com visitas previstas do protocolo; retorna [] sem inclusão.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Estudos do participante",
                        content = @Content(array = @ArraySchema(
                                schema = @Schema(implementation = ParticipantStudyResponse.class)))),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão ou troca de senha pendente")
            })
    public List<ParticipantStudyResponse> listStudies() {
        return participantSelfService.listStudies().stream().map(ParticipantStudyResponse::from).toList();
    }

    /**
     * Registra uma solicitação de retirada voluntária para uma participação ativa da conta autenticada.
     *
     * @param participantId identificador da participação no estudo
     * @param request motivo opcional informado pelo participante
     * @return solicitação registrada em estado {@code PENDING}
     */
    @PostMapping("/studies/{participantId}/withdrawal-request")
    @Operation(summary = "Solicita a retirada voluntária do estudo (RF20, T29.2)",
            description = "Somente PARTICIPANT dono da participação. Abre no máximo uma solicitação "
                    + "PENDING por participação ACTIVE; a efetivação ocorre via RF16 sem opção de recusa.",
            responses = {
                @ApiResponse(responseCode = "201", description = "Solicitação de retirada voluntária registrada",
                        content = @Content(
                                schema = @Schema(implementation = ParticipantWithdrawalRequestViewResponse.class))),
                @ApiResponse(responseCode = "400", description = "Corpo malformado ou motivo maior que 500 caracteres"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão ou troca de senha pendente"),
                @ApiResponse(responseCode = "404", description = "Participação inexistente ou de outra conta"),
                @ApiResponse(responseCode = "409",
                        description = "STUDY_READ_ONLY, PARTICIPANT_ALREADY_WITHDRAWN ou "
                                + "WITHDRAWAL_REQUEST_ALREADY_PENDING")
            })
    public ResponseEntity<ParticipantWithdrawalRequestViewResponse> requestVoluntaryWithdrawal(
            @PathVariable Long participantId,
            @RequestBody(required = false) VoluntaryWithdrawalRequestCreateRequest request) {
        String reason = request != null ? request.reason() : null;
        ParticipantWithdrawalRequestViewResponse created = ParticipantWithdrawalRequestViewResponse.from(
                participantSelfService.requestVoluntaryWithdrawal(participantId, reason));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * Lista as próximas visitas e o histórico de desfechos da conta autenticada.
     *
     * @return visitas separadas em próximas e histórico
     */
    @GetMapping("/visits")
    @Operation(summary = "Lista as visitas do participante autenticado (RF18, T23.1)",
            description = "Somente PARTICIPANT. Próximas visitas (SCHEDULED) e histórico de desfechos "
                    + "(DONE, ABSENT, CANCELLED) de todos os estudos da própria conta, "
                    + "com atividades previstas, confirmação de presença e solicitação de reagendamento.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Visitas do participante",
                        content = @Content(schema = @Schema(implementation = ParticipantVisitsResponse.class))),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão ou troca de senha pendente")
            })
    public ParticipantVisitsResponse listVisits() {
        return ParticipantVisitsResponse.from(participantSelfService.listVisits());
    }

    /**
     * Confirma de forma idempotente a presença prevista em uma visita futura da conta autenticada.
     *
     * @param visitId identificador da visita agendada
     * @return visita atualizada com {@code presenceConfirmedAt} preservando {@code status=SCHEDULED}
     */
    @PostMapping("/visits/{visitId}/confirmation")
    @Operation(summary = "Confirma a presença prevista em visita agendada (RF19, T28.2)",
            description = "Somente PARTICIPANT dono da participação. Operação idempotente que registra "
                    + "presenceConfirmedAt sem alterar status=SCHEDULED nem ScheduledVisit.version.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Presença prevista confirmada",
                        content = @Content(schema = @Schema(implementation = ParticipantVisitResponse.class))),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão ou troca de senha pendente"),
                @ApiResponse(responseCode = "404", description = "Visita inexistente ou de outra conta"),
                @ApiResponse(responseCode = "409", description = "Estudo somente leitura, retirado, final ou passada")
            })
    public ParticipantVisitResponse confirmVisitPresence(@PathVariable Long visitId) {
        return ParticipantVisitResponse.from(participantSelfService.confirmVisitPresence(visitId));
    }

    /**
     * Solicita o reagendamento de uma visita futura da conta autenticada.
     *
     * @param visitId identificador da visita agendada
     * @param request motivo obrigatório e data sugerida opcional
     * @return solicitação criada em estado {@code PENDING}
     */
    @PostMapping("/visits/{visitId}/reschedule-request")
    @Operation(summary = "Solicita o reagendamento de uma visita agendada (RF19, T28.2)",
            description = "Somente PARTICIPANT dono da participação. Abre no máximo uma solicitação "
                    + "PENDING por visita futura SCHEDULED, mantendo a visita original válida até decisão.",
            responses = {
                @ApiResponse(responseCode = "201", description = "Solicitação de reagendamento registrada",
                        content = @Content(
                                schema = @Schema(implementation = ParticipantRescheduleRequestResponse.class))),
                @ApiResponse(responseCode = "400", description = "Motivo ou data sugerida inválidos"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão ou troca de senha pendente"),
                @ApiResponse(responseCode = "404", description = "Visita inexistente ou de outra conta"),
                @ApiResponse(responseCode = "409", description = "Estado incompatível ou já existe pedido PENDING")
            })
    public ResponseEntity<ParticipantRescheduleRequestResponse> requestVisitReschedule(
            @PathVariable Long visitId,
            @RequestBody VisitRescheduleRequestCreateRequest request) {
        Instant suggested = request.suggestedScheduledAt() != null
                ? request.suggestedScheduledAt().toInstant()
                : null;
        ParticipantRescheduleRequestResponse created = ParticipantRescheduleRequestResponse.from(
                participantSelfService.requestVisitReschedule(visitId, request.reason(), suggested));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }
}
