package clinicalstudypb.memberships.api;

import clinicalstudypb.memberships.application.StudyMembershipService;
import clinicalstudypb.memberships.domain.StudyRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expõe a consulta e a gestão administrativa dos vínculos de papel por estudo (RF31, T36.2).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@RestController
@RequestMapping("/api/studies/{studyId}/memberships")
@Tag(name = "Vínculos por estudo", description = "Consulta e gestão dos vínculos contextuais por estudo (RF31)")
@SecurityRequirement(name = "bearerAuth")
public class StudyMembershipController {

    private final StudyMembershipService membershipService;

    /**
     * Recebe o serviço transacional de vínculos por estudo.
     *
     * @param membershipService operações de negócio de vínculos
     */
    public StudyMembershipController(StudyMembershipService membershipService) {
        this.membershipService = membershipService;
    }

    /**
     * Lista os vínculos registrados em {@code study_memberships} para o estudo informado.
     *
     * @param studyId identificador do estudo
     * @param role filtro opcional pelo papel contextual
     * @return vínculos ordenados do estudo
     */
    @GetMapping
    @PreAuthorize("@studyMembershipAccess.canAccessStudyMemberships()")
    @Operation(summary = "Lista os vínculos de papel do estudo (RF31, T36.2)",
            description = "Leitura por ADMINISTRATOR, COORDINATOR ou conta com vínculo RESEARCHER neste estudo.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Vínculos do estudo",
                        content = @Content(array = @ArraySchema(
                                schema = @Schema(implementation = StudyMembershipResponse.class)))),
                @ApiResponse(responseCode = "400", description = "Parâmetro role inválido"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Conta sem permissão para consultar este estudo"),
                @ApiResponse(responseCode = "404", description = "Estudo não encontrado")
            })
    public List<StudyMembershipResponse> list(
            @PathVariable Long studyId,
            @RequestParam(required = false) StudyRole role) {
        return membershipService.list(studyId, role).stream()
                .map(StudyMembershipResponse::from)
                .toList();
    }

    /**
     * Concede vínculo {@code RESEARCHER} no estudo para uma conta elegível ativa.
     *
     * @param studyId identificador do estudo
     * @param request conta alvo e papel solicitado
     * @return vínculo criado com cabeçalho {@code Location}
     */
    @PostMapping
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Vincula uma conta como pesquisadora do estudo (RF31, T36.2)",
            description = "Restrito ao perfil ADMINISTRATOR. Concede vínculo RESEARCHER sem duplicar conta.",
            responses = {
                @ApiResponse(responseCode = "201", description = "Vínculo de pesquisador criado",
                        headers = @Header(name = "Location", description = "Caminho do vínculo criado",
                                schema = @Schema(type = "string")),
                        content = @Content(schema = @Schema(implementation = StudyMembershipResponse.class))),
                @ApiResponse(responseCode = "400", description = "Dados inválidos"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo ou usuário não encontrado"),
                @ApiResponse(responseCode = "409",
                        description = "Conflito de papel, conta inativa ou vínculo existente")
            })
    public ResponseEntity<StudyMembershipResponse> create(
            @PathVariable Long studyId,
            @Valid @RequestBody StudyMembershipCreateRequest request) {
        StudyMembershipResponse created = StudyMembershipResponse.from(
                membershipService.grantResearcher(studyId, request.userId(), request.role()));
        URI location = URI.create("/api/studies/" + studyId + "/memberships/" + created.userId());
        return ResponseEntity.created(location).body(created);
    }

    /**
     * Remove um vínculo {@code RESEARCHER} não responsável do estudo informado.
     *
     * @param studyId identificador do estudo
     * @param userId identificador da conta cujo vínculo será removido
     * @return resposta HTTP 204 sem corpo
     */
    @DeleteMapping("/{userId}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Remove o vínculo de pesquisador de uma conta no estudo (RF31, T36.2)",
            description = "Restrito ao perfil ADMINISTRATOR. Bloqueia remoção do responsável atual ou de PARTICIPANT.",
            responses = {
                @ApiResponse(responseCode = "204", description = "Vínculo removido"),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Perfil sem permissão"),
                @ApiResponse(responseCode = "404", description = "Estudo ou vínculo não encontrado"),
                @ApiResponse(responseCode = "409", description = "Responsável atual ou vínculo PARTICIPANT protegido")
            })
    public ResponseEntity<Void> delete(@PathVariable Long studyId, @PathVariable Long userId) {
        membershipService.revokeResearcher(studyId, userId);
        return ResponseEntity.noContent().build();
    }
}
