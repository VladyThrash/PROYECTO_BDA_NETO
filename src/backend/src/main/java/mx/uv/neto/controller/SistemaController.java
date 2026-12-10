package mx.uv.neto.controller;

import lombok.RequiredArgsConstructor;
import org.neo4j.driver.Driver;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/sistema")
@RequiredArgsConstructor
public class SistemaController {

    private final JdbcClient jdbcClient;
    private final Driver neo4jDriver;
    private final RestClient mlRestClient;

    @GetMapping("/salud-poliglota")
    public Map<String, Object> verificarSaludPoliglota() {
        Map<String, Object> estado = new LinkedHashMap<>();

        // 1. Verificar PostgreSQL + PostGIS
        try {
            Long lotesActivos = jdbcClient.sql("SELECT COUNT(*) FROM vw_ofertas_activas")
                    .query(Long.class)
                    .single();
            estado.put("postgres", Map.of("conectado", true, "ofertas_activas", lotesActivos));
        } catch (Exception e) {
            estado.put("postgres", Map.of("conectado", false, "error", e.getMessage()));
        }

        // 2. Verificar Neo4j (Bolt)
        try (var session = neo4jDriver.session()) {
            Long nodosProductor = session.run("MATCH (p:Productor) RETURN count(p) AS total")
                    .single()
                    .get("total")
                    .asLong();
            estado.put("neo4j", Map.of("conectado", true, "productores_en_grafo", nodosProductor));
        } catch (Exception e) {
            estado.put("neo4j", Map.of("conectado", false, "error", e.getMessage()));
        }

        // 3. Verificar Microservicio ML (FastAPI)
        try {
            Map<String, Object> mlHealth = mlRestClient.get()
                    .uri("/health")
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            estado.put("ml_service", mlHealth);
        } catch (Exception e) {
            estado.put("ml_service", Map.of("conectado", false, "error", e.getMessage()));
        }

        return estado;
    }
}
