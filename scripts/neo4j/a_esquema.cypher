
// Restricciones de unicidad e índices de búsqueda para el grafo de confianza de NETO (Idempotente para Neo4j).
// las restricciones UNIQUE crean automáticamente índices de respaldo ultrarrápidos para las operaciones MERGE.


CREATE CONSTRAINT uq_productor_id IF NOT EXISTS
FOR (p:Productor) REQUIRE p.id_usuario IS UNIQUE;

CREATE CONSTRAINT uq_cooperativa_id IF NOT EXISTS
FOR (c:Cooperativa) REQUIRE c.id_cooperativa IS UNIQUE;

CREATE CONSTRAINT uq_producto_id IF NOT EXISTS
FOR (pr:Producto) REQUIRE pr.id_producto IS UNIQUE;

CREATE CONSTRAINT uq_region_id IF NOT EXISTS
FOR (r:Region) REQUIRE r.id_region IS UNIQUE;

CREATE INDEX idx_cooperativa_estado IF NOT EXISTS
FOR (c:Cooperativa) ON (c.estado_validacion);

CREATE INDEX idx_productor_independiente IF NOT EXISTS
FOR (p:Productor) ON (p.es_independiente);