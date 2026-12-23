package clinicalstudypb.auth.api;

import clinicalstudypb.auth.application.AuthContextService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expõe a consulta em tempo real do contexto de identidade e vínculos por estudo da conta
 * autenticada ({@code GET /api/me/context}, RF31, T36.3).
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@RestController
@RequestMapping("/api/me/context")
@Tag(name = "Autenticação", description = "Endpoints de login e logout")
@SecurityRequirement(name = "bearerAuth")
public class AuthContextController {

    private final AuthContextService authContextService;

    /**
     * Recebe o serviço que resolve o contexto atual a partir do banco.
     *
     * @param authContextService consulta de identidade e vínculos por estudo
     */
    public AuthContextController(AuthContextService authContextService) {
        this.authContextService = authContextService;
    }

    /**
     * Retorna os dados públicos atuais, indicadores contextuais e vínculos por estudo da conta
     * autenticada com sessão ativa ({@code mustChangePassword=false}).
     *
     * @return contexto atual de identidade e vínculos por estudo
     */
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Consulta o contexto de identidade e vínculos por estudo da conta autenticada (RF31)",
            description = "Lê o estado atual do banco sem exigir novo login.",
            responses = {
                @ApiResponse(responseCode = "200", description = "Contexto atual da conta autenticada",
                        content = @Content(schema = @Schema(implementation = AuthContextResponse.class))),
                @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
                @ApiResponse(responseCode = "403", description = "Sessão restrita ao primeiro acesso")
            })
    public AuthContextResponse getContext() {
        return AuthContextResponse.from(authContextService.currentContext());
    }
}
