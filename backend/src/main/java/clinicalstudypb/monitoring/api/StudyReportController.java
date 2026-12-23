package clinicalstudypb.monitoring.api;

import clinicalstudypb.monitoring.application.MonitoringService;
import clinicalstudypb.monitoring.application.StudyReportCsvExporter;
import clinicalstudypb.monitoring.domain.StudyReport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expõe a geração de relatório simplificado agregado e a exportação CSV segura por estudo (RF22, T31.1).
 *
 * @author Júlio
 * @since 2026-11-29
 * @version 0.0.1
 */
@RestController
@RequestMapping("/api/studies/{studyId}")
@Tag(name = "Monitoramento")
@SecurityRequirement(name = "bearerAuth")
public class StudyReportController {

    private static final MediaType TEXT_CSV_UTF8 = MediaType.parseMediaType("text/csv;charset=UTF-8");

    private final MonitoringService monitoringService;
    private final StudyReportCsvExporter csvExporter;

    /**
     * Recebe o serviço de cálculo compartilhado e o exportador CSV seguro.
     *
     * @param monitoringService serviço de consulta agregada do estudo
     * @param csvExporter serializador CSV com proteção contra formula injection
     */
    public StudyReportController(MonitoringService monitoringService, StudyReportCsvExporter csvExporter) {
        this.monitoringService = monitoringService;
        this.csvExporter = csvExporter;
    }

    /**
     * Gera o relatório simplificado agregado do estudo em JSON, com recorte opcional de período.
     *
     * @param studyId identificador do estudo
     * @param startDate data inicial opcional no fuso {@code America/Fortaleza}
     * @param endDate data final opcional no fuso {@code America/Fortaleza}
     * @return relatório agregado sem listagem nominal de pacientes
     */
    @GetMapping("/report")
    @PreAuthorize("@studyAccess.canAccessResearchEndpoints()")
    @Operation(summary = "Gera o relatório simplificado do estudo em JSON (RF22, T31.1)",
            description = "Somente RESEARCHER e COORDINATOR. Retorna exclusivamente agregados gerenciais "
                    + "do estudo com as mesmas definições matemáticas do painel RF21.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Relatório agregado do estudo",
                        content = @Content(schema = @Schema(implementation = StudyReportResponse.class))),
                @ApiResponse(responseCode = "400", description = "Período ou identificador de estudo inválido"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo não encontrado")
            })
    public StudyReportResponse getReport(
            @PathVariable Long studyId,
            @Parameter(description = "Data inicial opcional do recorte (YYYY-MM-DD, inclusive, America/Fortaleza)")
            @RequestParam(required = false) LocalDate startDate,
            @Parameter(description = "Data final opcional do recorte (YYYY-MM-DD, inclusive, America/Fortaleza)")
            @RequestParam(required = false) LocalDate endDate) {
        return StudyReportResponse.from(monitoringService.getStudyReport(studyId, startDate, endDate));
    }

    /**
     * Exporta o relatório simplificado agregado do estudo em arquivo CSV UTF-8 para download.
     *
     * @param studyId identificador do estudo
     * @param startDate data inicial opcional no fuso {@code America/Fortaleza}
     * @param endDate data final opcional no fuso {@code America/Fortaleza}
     * @return anexo CSV {@code text/csv;charset=UTF-8} com os indicadores agregados
     */
    @GetMapping("/report.csv")
    @PreAuthorize("@studyAccess.canAccessResearchEndpoints()")
    @Operation(summary = "Exporta o relatório simplificado do estudo em CSV (RF22, T31.1)",
            description = "Somente RESEARCHER e COORDINATOR. Aplica exatamente os mesmos filtros e "
                    + "agregações de GET /api/studies/{studyId}/report com proteção contra CSV formula injection.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Arquivo CSV com os indicadores agregados",
                        headers = @Header(name = HttpHeaders.CONTENT_DISPOSITION,
                                description = "Anexo attachment; filename=\"relatorio-estudo-{studyId}.csv\"",
                                schema = @Schema(type = "string")),
                        content = @Content(mediaType = "text/csv",
                                schema = @Schema(type = "string"))),
                @ApiResponse(responseCode = "400", description = "Período ou identificador de estudo inválido"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo não encontrado")
            })
    public ResponseEntity<byte[]> exportReportCsv(
            @PathVariable Long studyId,
            @Parameter(description = "Data inicial opcional do recorte (YYYY-MM-DD, inclusive, America/Fortaleza)")
            @RequestParam(required = false) LocalDate startDate,
            @Parameter(description = "Data final opcional do recorte (YYYY-MM-DD, inclusive, America/Fortaleza)")
            @RequestParam(required = false) LocalDate endDate) {
        StudyReport report = monitoringService.getStudyReport(studyId, startDate, endDate);
        byte[] content = csvExporter.export(report).getBytes(StandardCharsets.UTF_8);
        String disposition = "attachment; filename=\"relatorio-estudo-" + studyId + ".csv\"";
        return ResponseEntity.ok()
                .contentType(TEXT_CSV_UTF8)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .body(content);
    }
}
