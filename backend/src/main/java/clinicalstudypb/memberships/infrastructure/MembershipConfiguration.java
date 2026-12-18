package clinicalstudypb.memberships.infrastructure;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Configura o relógio UTC dedicado ao registro de vínculos por estudo (RF31).
 *
 * @author João Roberto
 * @since 2026-12-18
 * @version 0.0.1
 */
@Configuration
public class MembershipConfiguration {

    /** Cria a configuração do módulo de vínculos por estudo. */
    public MembershipConfiguration() {
    }

    /**
     * Fornece o relógio UTC substituível em testes de vínculos por estudo.
     *
     * @return relógio padrão em UTC
     */
    @Bean("membershipClock")
    public Clock membershipClock() {
        return Clock.systemUTC();
    }
}
