package clinicalstudypb.support;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Aderência entre o contrato estático backend/openapi.yaml e as rotas reais que o Springdoc
 * expõe em /v3/api-docs (T27.6). Compara método HTTP e caminho de cada operação sob /api.
 *
 * <p>Falha quando: (1) a aplicação expõe uma operação que não está no contrato; (2) o contrato
 * descreve uma operação que a aplicação não expõe (rota removida ou divergente), salvo se ela
 * estiver em {@link #PLANNED}; (3) uma operação de {@link #PLANNED} já foi implementada ou saiu
 * do contrato, para a lista não ficar desatualizada.
 *
 * @author Júlia Pamplona
 * @since 2026-12-08
 * @version 0.0.1
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenApiContractIntegrationTest extends IntegrationTestSupport {

    /**
     * Operações acordadas no contrato e ainda em construção, no formato de
     * {@link OpenApiOperations#operation(String, String)}, por exemplo
     * {@code "POST /api/studies/{}/exemplo"}. Inclua a rota ao publicar o contrato antes da
     * implementação e retire-a no PR que a implementa.
     */
    private static final Set<String> PLANNED = Set.of(
            "GET /api/me/context");

    private Set<String> contract;
    private Set<String> runtime;

    @BeforeAll
    void loadDocuments() throws Exception {
        contract = OpenApiOperations.fromContract();
        String apiDocs = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        runtime = OpenApiOperations.fromDocument(objectMapper.readTree(apiDocs));
    }

    @Test
    void everyExposedOperationIsInTheContract() {
        Set<String> undocumented = difference(runtime, contract);

        assertTrue(undocumented.isEmpty(),
                "Rotas expostas pela aplicação e ausentes do backend/openapi.yaml: " + undocumented);
    }

    @Test
    void everyContractOperationIsExposedUnlessPlanned() {
        Set<String> missing = difference(contract, runtime);
        missing.removeAll(PLANNED);

        assertTrue(missing.isEmpty(),
                "Rotas do backend/openapi.yaml que a aplicação não expõe (removidas ou divergentes): " + missing);
    }

    @Test
    void plannedOperationsAreStillPendingAndInTheContract() {
        Set<String> implemented = intersection(PLANNED, runtime);
        Set<String> outsideContract = difference(PLANNED, contract);

        assertTrue(implemented.isEmpty(), "Rotas já implementadas; retire-as de PLANNED: " + implemented);
        assertTrue(outsideContract.isEmpty(), "Rotas de PLANNED ausentes do contrato: " + outsideContract);
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        Set<String> result = new TreeSet<>(left);
        result.removeAll(right);
        return result;
    }

    private static Set<String> intersection(Set<String> left, Set<String> right) {
        Set<String> result = new TreeSet<>(left);
        result.retainAll(right);
        return result;
    }
}
