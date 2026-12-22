package clinicalstudypb.memberships.application;

import clinicalstudypb.memberships.domain.StudyRole;
import clinicalstudypb.shared.CurrentActor;
import clinicalstudypb.users.domain.UserRole;
import org.springframework.stereotype.Component;

/**
 * Avalia pré-condições de acesso de pesquisa para consulta de vínculos por estudo (RF31).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Component("studyMembershipAccess")
public class StudyMembershipAccess {

    private final CurrentActor currentActor;
    private final StudyMembershipSyncService membershipSyncService;

    /**
     * Recebe o ator autenticado e o serviço de consulta de vínculos.
     *
     * @param currentActor identificador e perfil base do JWT
     * @param membershipSyncService consulta de vínculos em {@code study_memberships}
     */
    public StudyMembershipAccess(CurrentActor currentActor, StudyMembershipSyncService membershipSyncService) {
        this.currentActor = currentActor;
        this.membershipSyncService = membershipSyncService;
    }

    /**
     * Permite a entrada na rota de listagem de vínculos para administradores, coordenadores e
     * contas com acesso de pesquisador ({@code users.role=RESEARCHER} ou vínculo {@code RESEARCHER}).
     * A verificação por estudo (404 antes de 403) é aplicada no serviço.
     *
     * @return {@code true} quando a conta pode consultar vínculos de estudos
     */
    public boolean canAccessStudyMemberships() {
        UserRole role = currentActor.role();
        if (role == UserRole.ADMINISTRATOR || role == UserRole.COORDINATOR || role == UserRole.RESEARCHER) {
            return true;
        }
        return membershipSyncService.existsByUserIdAndRole(currentActor.userId(), StudyRole.RESEARCHER);
    }
}
