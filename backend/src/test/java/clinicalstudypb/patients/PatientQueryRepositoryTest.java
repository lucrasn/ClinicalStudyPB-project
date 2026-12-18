package clinicalstudypb.patients;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import clinicalstudypb.patients.infrastructure.PatientQueryRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifica os atalhos sem acesso ao banco e a leitura defensiva de {@link PatientQueryRepository}
 * (Backlog 2.2–2.4, T32.3); as consultas SQL são cobertas sobre PostgreSQL real em
 * {@link PatientManagementIntegrationTest}.
 *
 * @author Júlia Pamplona
 * @since 2026-12-08
 * @version 0.0.1
 */
@ExtendWith(MockitoExtension.class)
class PatientQueryRepositoryTest {

    @Mock
    private JdbcTemplate jdbc;

    @Test
    void findStudySummariesReturnsEmptyMapWithoutQueryingForNullOrEmptyUserIds() {
        PatientQueryRepository repository = new PatientQueryRepository(jdbc);

        assertTrue(repository.findStudySummariesByUserIds(null).isEmpty());
        assertTrue(repository.findStudySummariesByUserIds(List.of()).isEmpty());

        verifyNoInteractions(jdbc);
    }

    @Test
    void hasActiveParticipationTreatsNullOrFalseResultAsNoActiveParticipation() {
        PatientQueryRepository repository = new PatientQueryRepository(jdbc);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(1L))).thenReturn(null);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(2L))).thenReturn(Boolean.FALSE);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(3L))).thenReturn(Boolean.TRUE);

        assertFalse(repository.hasActiveParticipation(1L));
        assertFalse(repository.hasActiveParticipation(2L));
        assertTrue(repository.hasActiveParticipation(3L));
    }

    @Test
    void candidateAndResearcherChecksTreatNullOrFalseAsFalse() {
        PatientQueryRepository repository = new PatientQueryRepository(jdbc);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(1L))).thenReturn(null);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(2L))).thenReturn(Boolean.TRUE);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(1L), eq(1L))).thenReturn(Boolean.FALSE);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(2L), eq(2L))).thenReturn(Boolean.TRUE);

        assertFalse(repository.hasCandidateOrParticipation(1L));
        assertTrue(repository.hasCandidateOrParticipation(2L));
        assertFalse(repository.hasResearcherMembership(1L));
        assertTrue(repository.hasResearcherMembership(2L));
    }
}
