// Proyección en memoria (GDS), cálculo de TrustRank ponderado por consistencia histórica, actualización de nodos y generación de payload JSON para Postgres.

//El flujo proyecta la subred de avales en orientación REVERSE (para que la confianza fluya desde Cooperativa --> Productor y desde 
// el directivo Coop_admin --> Productor), ejecuta Personalized PageRank (TrustRank) partiendo de nodos semilla confiables, pondera el 
//resultado con un factor bayesiano de limpieza histórica y libera la proyección de memoria al terminar


// Limpiar proyección previa si existe
CALL gds.graph.drop('neto_confianza', false) YIELD graphName;

// Proyectar red de avales con orientación inversa (fuente -> receptor)
CALL gds.graph.project(
    'neto_confianza',
    ['Productor', 'Cooperativa'],
    {
        AFILIADO_A: {
            type: 'AFILIADO_A',
            orientation: 'REVERSE'
        },
        AVALADO_POR: {
            type: 'AVALADO_POR',
            orientation: 'REVERSE'
        }
    }
)
YIELD graphName, nodeCount, relationshipCount;

// Ejecutar TrustRank desde semillas verificadas y combinar con historial
MATCH (c:Cooperativa {estado_validacion: 'verificada'})
WITH collect(c) AS coops_verificadas
OPTIONAL MATCH (p_vet:Productor)
WHERE coalesce(p_vet.reportes_aprobados, 0) >= 5
  AND coalesce(p_vet.reportes_cuarentena, 0) = 0
WITH coops_verificadas, collect(p_vet) AS productores_veteranos
WITH coops_verificadas + productores_veteranos AS semillas

CALL gds.pageRank.stream('neto_confianza', {
    maxIterations: 20,
    dampingFactor: 0.85,
    sourceNodes: semillas
})
YIELD nodeId, score

WITH gds.util.asNode(nodeId) AS nodo, score
WHERE nodo:Productor

WITH collect({nodo: nodo, raw_score: score}) AS filas,
     max(score) AS max_score

UNWIND filas AS f
WITH f.nodo AS p,
     CASE WHEN max_score > 0 THEN f.raw_score / max_score ELSE 0.0 END AS s_norm,
     coalesce(f.nodo.reportes_aprobados, 0) AS aprobados,
     coalesce(f.nodo.reportes_cuarentena, 0) AS cuarentena

// Factor bayesiano: penaliza 3x cada reporte en cuarentena (suavizado alfa = 2)
WITH p,
     s_norm,
     (toFloat(aprobados + 2) / toFloat(aprobados + (3 * cuarentena) + 2)) AS factor_historial

// Piso base de 0.15 para productores nuevos + hasta 0.85 por centralidad en grafo
WITH p,
     round(((0.15 + (0.85 * s_norm)) * factor_historial) * 10000.0) / 10000.0 AS trust_final

WITH p,
     CASE
         WHEN trust_final > 1.0 THEN 1.0
         WHEN trust_final < 0.0 THEN 0.0
         ELSE trust_final
     END AS trust_acotado

SET p.trust_score = trust_acotado,
    p.ultima_actualizacion = datetime()

RETURN apoc.convert.toJson(
    collect({
        id_usuario: p.id_usuario,
        trust_score: p.trust_score
    })
) AS payload_postgres;

// Liberar memoria del grafo proyectado en GDS
CALL gds.graph.drop('neto_confianza', false) YIELD graphName;