package clinicalstudypb.scheduling.api;

import clinicalstudypb.scheduling.application.VisitRescheduleService;
import clinicalstudypb.scheduling.domain.InvalidScheduledVisitException;
import clinicalstudypb.scheduling.domain.RescheduleRequestStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expõe a consulta e o atendimento pela equipe das solicitações de reagendamento de visitas (RF19).
 *
 * @author Lucas N. de Araújo
 * @since 2026-11-27
 * @version 0.0.1
 */
@RestController
@RequestMapping("/api/studies/{studyId}/reschedule-requests")
@Tag(name = "Visitas agendadas", description = "Consulta e decisão de solicitações de reagendamento (RF19)")
@SecurityRequirement(name = "bearerAuth")
public class VisitRescheduleController {

    private final VisitRescheduleService rescheduleService;

    /**
     * Recebe o serviço transacional de reagendamento.
     *
     * @param rescheduleService operações de consulta e decisão de solicitações
     */
    public VisitRescheduleController(VisitRescheduleService rescheduleService) {
        this.rescheduleService = rescheduleService;
    }

    /**
     * Lista as solicitações de reagendamento do estudo com filtros opcionais.
     *
     * @param studyId identificador do estudo
     * @param status filtro opcional por situação
     * @param participantId filtro opcional por participante do estudo
     * @return solicitações ordenadas com {@code PENDING} primeiro em FIFO
     */
    @GetMapping
    @PreAuthorize("@studyAccess.canReadStudy(#studyId)")
    @Operation(summary = "Lista as solicitações de reagendamento do estudo (RF19, T28.2)",
            description = "RESEARCHER ou COORDINATOR. Ordenação: PENDING primeiro (FIFO) e demais por "
                    + "createdAt decrescente, com desempate por id.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Solicitações de reagendamento do estudo",
                        content = @Content(array = @ArraySchema(
                                schema = @Schema(implementation = VisitRescheduleRequestResponse.class)))),
                @ApiResponse(responseCode = "400", description = "Parâmetro de filtro inválido"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo ou participante não encontrado")
            })
    public List<VisitRescheduleRequestResponse> listByStudy(
            @PathVariable Long studyId,
            @RequestParam(required = false) RescheduleRequestStatus status,
            @RequestParam(required = false) Long participantId) {
        return rescheduleService.listByStudy(studyId, status, participantId).stream()
                .map(VisitRescheduleRequestResponse::from)
                .toList();
    }

    /**
     * Aceita ou recusa uma solicitação de reagendamento em aberto com controle otimista via {@code If-Match}.
     *
     * @param studyId identificador do estudo
     * @param requestId identificador da solicitação
     * @param ifMatch versão atual da solicitação entre aspas
     * @param request decisão, nova data (em aceite) e observação/justificativa
     * @return decisão consolidada e nova {@code ETag} da solicitação
     */
    @PostMapping("/{requestId}/decision")
    @PreAuthorize("hasRole('COORDINATOR')")
    @Operation(summary = "Aceita ou recusa uma solicitação de reagendamento (RF19, T28.2)",
            description = "Somente COORDINATOR. ACCEPTED cancela a visita original e cria novo agendamento "
                    + "na mesma transação; DECLINED exige justificativa e preserva a visita original.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Decisão registrada",
                        headers = @Header(name = "ETag", description = "Nova versão da solicitação",
                                schema = @Schema(type = "string")),
                        content = @Content(schema = @Schema(implementation = RescheduleRequestDecisionResponse.class))),
                @ApiResponse(responseCode = "400", description = "If-Match, decisão, data ou justificativa inválidos"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo ou solicitação não encontrada"),
                @ApiResponse(responseCode = "409", description = "Conflito de versão, estado ou agendamento duplicado")
            })
    public ResponseEntity<RescheduleRequestDecisionResponse> decide(
            @PathVariable Long studyId,
            @PathVariable Long requestId,
            @Parameter(name = "If-Match", in = ParameterIn.HEADER, required = true,
                    description = "ETag forte com VisitRescheduleRequest.version entre aspas, ex.: \"0\"")
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody RescheduleRequestDecisionRequest request) {
        Long expectedVersion = parseRequestVersion(ifMatch);
        Instant newScheduledAt = request.newScheduledAt() != null
                ? request.newScheduledAt().toInstant()
                : null;
        RescheduleRequestDecisionResponse response = RescheduleRequestDecisionResponse.from(
                rescheduleService.decide(
                        studyId,
                        requestId,
                        expectedVersion,
                        request.decision(),
                        newScheduledAt,
                        request.note()));
        return ResponseEntity.ok()
                .eTag(String.valueOf(response.request().version()))
                .body(response);
    }

    private Long parseRequestVersion(String ifMatch) {
        if (ifMatch == null || !ifMatch.matches("\"[0-9]+\"")) {
            throw new InvalidScheduledVisitException(
                    "INVALID_IF_MATCH", "If-Match deve conter a versão entre aspas.");
        }
        try {
            return Long.valueOf(ifMatch.substring(1, ifMatch.length() - 1));
        } catch (NumberFormatException exception) {
            throw new InvalidScheduledVisitException(
                    "INVALID_IF_MATCH", "If-Match contém uma versão inválida.");
        }
    }
}
