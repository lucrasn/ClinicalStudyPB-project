package clinicalstudypb.participants.api;

import clinicalstudypb.participants.application.WithdrawalRequestService;
import clinicalstudypb.participants.domain.WithdrawalRequestStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expõe a consulta pela equipe das solicitações de retirada voluntária do estudo (RF20).
 * A efetivação permanece centralizada em {@link ParticipantController#withdraw}.
 *
 * @author Lucas N. de Araújo
 * @since 2026-11-28
 * @version 0.0.1
 */
@RestController
@RequestMapping("/api/studies/{studyId}/withdrawal-requests")
@Tag(name = "Participantes", description = "Consulta de solicitações de retirada voluntária do estudo (RF20)")
@SecurityRequirement(name = "bearerAuth")
public class WithdrawalRequestController {

    private final WithdrawalRequestService withdrawalRequestService;

    /**
     * Recebe o serviço de consulta de solicitações de retirada voluntária.
     *
     * @param withdrawalRequestService serviço de solicitações de retirada voluntária
     */
    public WithdrawalRequestController(WithdrawalRequestService withdrawalRequestService) {
        this.withdrawalRequestService = withdrawalRequestService;
    }

    /**
     * Lista as solicitações de retirada voluntária do estudo com filtros opcionais.
     *
     * @param studyId identificador do estudo
     * @param status filtro opcional por situação
     * @param participantId filtro opcional por participante do estudo
     * @return solicitações ordenadas com {@code PENDING} primeiro em FIFO
     */
    @GetMapping
    @PreAuthorize("@studyAccess.canReadStudy(#studyId)")
    @Operation(summary = "Lista as solicitações de retirada voluntária do estudo (RF20, T29.2)",
            description = "RESEARCHER ou COORDINATOR. Ordenação: PENDING primeiro (FIFO por requestedAt) "
                    + "e demais (COMPLETED, CANCELLED) por requestedAt decrescente, com desempate por id.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Solicitações de retirada voluntária do estudo",
                        content = @Content(array = @ArraySchema(
                                schema = @Schema(implementation = WithdrawalRequestResponse.class)))),
                @ApiResponse(responseCode = "400", description = "Parâmetro de filtro inválido"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo ou participante não encontrado")
            })
    public List<WithdrawalRequestResponse> listByStudy(
            @PathVariable Long studyId,
            @RequestParam(required = false) WithdrawalRequestStatus status,
            @RequestParam(required = false) Long participantId) {
        return withdrawalRequestService.listByStudy(studyId, status, participantId).stream()
                .map(WithdrawalRequestResponse::from)
                .toList();
    }
}
