package clinicalstudypb.auth.application;

import clinicalstudypb.memberships.domain.StudyMembershipSummaryView;
import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.memberships.infrastructure.StudyMembershipQueryRepository;
import clinicalstudypb.shared.CurrentActor;
import clinicalstudypb.users.application.UserService;
import clinicalstudypb.users.domain.User;
import clinicalstudypb.users.domain.UserRole;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Monta o contexto atual de identidade e vínculos por estudo a partir do banco (RF31, T36.3).
 *
 * @author João Roberto
 * @since 2026-12-21
 * @version 0.0.1
 */
@Service
public class AuthContextService {

    private final CurrentActor currentActor;
    private final UserService userService;
    private final StudyMembershipQueryRepository membershipQueryRepository;

    /**
     * Recebe o ator autenticado, o serviço de usuários e a consulta de vínculos por estudo.
     *
     * @param currentActor identificador da conta autenticada
     * @param userService leitura dos dados atuais da conta
     * @param membershipQueryRepository consulta ordenada de vínculos da conta
     */
    public AuthContextService(CurrentActor currentActor,
                              UserService userService,
                              StudyMembershipQueryRepository membershipQueryRepository) {
        this.currentActor = currentActor;
        this.userService = userService;
        this.membershipQueryRepository = membershipQueryRepository;
    }

    /**
     * Consulta o contexto atual da conta autenticada em uma única transação consistente.
     *
     * @return retrato atual da conta, indicadores contextuais e vínculos ordenados
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuthContextSnapshot currentContext() {
        User user = userService.getUser(currentActor.userId());
        return resolveForUser(user);
    }

    /**
     * Calcula os indicadores contextuais e os vínculos ordenados para a conta informada.
     * Contas {@code ADMINISTRATOR} e {@code COORDINATOR} recebem ambos indicadores {@code false}
     * e lista vazia de vínculos.
     *
     * @param user conta já carregada do banco
     * @return contexto pronto para serialização em {@code LoginResponse} ou {@code AuthContext}
     */
    @Transactional(readOnly = true)
    public AuthContextSnapshot resolveForUser(User user) {
        UserRole role = user.getRole();
        if (role == UserRole.ADMINISTRATOR || role == UserRole.COORDINATOR) {
            return new AuthContextSnapshot(user, false, false, List.of());
        }
        List<StudyMembershipSummaryView> memberships =
                membershipQueryRepository.findAccountSummaries(user.getId());
        boolean hasResearcherAccess = role == UserRole.RESEARCHER
                || memberships.stream().anyMatch(m -> m.role() == StudyRole.RESEARCHER);
        boolean hasParticipantAccess = role == UserRole.PARTICIPANT
                || memberships.stream().anyMatch(m -> m.role() == StudyRole.PARTICIPANT);
        return new AuthContextSnapshot(user, hasResearcherAccess, hasParticipantAccess, memberships);
    }

    /**
     * Retrato interno do contexto autenticado antes da conversão para DTO HTTP.
     *
     * @param user conta autenticada
     * @param hasResearcherAccess {@code true} quando há acesso em modo pesquisador
     * @param hasParticipantAccess {@code true} quando há acesso em modo participante
     * @param memberships vínculos da conta por estudo ordenados por {@code studyId}
     */
    public record AuthContextSnapshot(
            User user,
            boolean hasResearcherAccess,
            boolean hasParticipantAccess,
            List<StudyMembershipSummaryView> memberships) {
    }
}
