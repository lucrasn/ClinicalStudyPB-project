package clinicalstudypb.monitoring.api;

import clinicalstudypb.monitoring.application.MonitoringService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expõe o painel consolidado de acompanhamento gerencial (RF21, T30.2).
 *
 * @author Júlio
 * @since 2026-11-29
 * @version 0.0.1
 */
@RestController
@RequestMapping("/api/monitoring")
@Tag(name = "Monitoramento", description = "Painel consolidado e relatórios agregados de acompanhamento")
@SecurityRequirement(name = "bearerAuth")
public class MonitoringController {

    private final MonitoringService monitoringService;

    /**
     * Recebe o serviço de cálculo das métricas de acompanhamento.
     *
     * @param monitoringService serviço de consulta agregada do painel
     */
    public MonitoringController(MonitoringService monitoringService) {
        this.monitoringService = monitoringService;
    }

    /**
     * Consulta o painel consolidado e detalhado por estudo com filtro opcional por {@code studyId}.
     *
     * @param studyId identificador opcional do estudo a filtrar
     * @return fotografia consolidada de métricas reais
     */
    @GetMapping("/dashboard")
    @PreAuthorize("@studyAccess.canAccessResearchEndpoints()")
    @Operation(summary = "Consulta o painel consolidado de acompanhamento (RF21, T30.2)",
            description = "Somente RESEARCHER e COORDINATOR. Retorna métricas agregadas reais do banco "
                    + "em summary e detalhadas por estudo em ordem crescente de studyId.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Indicadores consolidados e por estudo",
                        content = @Content(schema = @Schema(implementation = MonitoringDashboardResponse.class))),
                @ApiResponse(responseCode = "400", description = "Parâmetro studyId inválido"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo filtrado não encontrado")
            })
    public MonitoringDashboardResponse getDashboard(
            @Parameter(description = "Filtra o painel para um único estudo; estudo inexistente responde 404")
            @RequestParam(required = false) Long studyId) {
        return MonitoringDashboardResponse.from(monitoringService.getDashboard(studyId));
    }
}
