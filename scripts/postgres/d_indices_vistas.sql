-- Cuarto bloque que ejecuta Docker. Contiene índices de rendimiento sobre llaves foráneas, series temporales y vistas
-- de proyección para la capa de orquestación y extracción de features para ML. Formas idempotentes para facilitar la ejecución 
-- del contenedor de docker.


-- Índices de rendimiento (FK's, Triggers y Series temporales)

-- Acelera la búsqueda de la última estimación en el trigger de reporte_precio
CREATE INDEX IF NOT EXISTS idx_estimacion_lote_fecha
    ON estimacion_mercado (id_lote, fecha_hora_calculo DESC);


-- Acelera validaciones de afiliación única y resolución de membresías
CREATE INDEX IF NOT EXISTS idx_membresia_usuario_estado
    ON membresia_cooperativa (id_usuario, estado_solicitud);

CREATE INDEX IF NOT EXISTS idx_membresia_coop_estado
    ON membresia_cooperativa (id_cooperativa, estado_solicitud);

CREATE INDEX IF NOT EXISTS idx_coop_admin_coop_facultad
    ON coop_admin (id_cooperativa, estado_facultad_admin);


-- Acelera filtros del marketplace y paneles de inventario por productor
CREATE INDEX IF NOT EXISTS idx_lote_estado_prod_reg
    ON lote (estado_lote, id_producto, id_region);

CREATE INDEX IF NOT EXISTS idx_lote_usuario_estado
    ON lote (id_usuario, estado_lote);


-- Índice parcial exclusivo para la tarea programada sp_expirar_lotes_vencidos
CREATE INDEX IF NOT EXISTS idx_lote_disponible_cosecha
    ON lote (fecha_cosecha_captura)
    WHERE estado_lote = 'disponible';


-- Acelera cruces temporales de clima y auditoría-entrenamiento de reportes
CREATE INDEX IF NOT EXISTS idx_contexto_region_fecha
    ON contexto_climatico (id_region, fecha_hora_registro DESC);

CREATE INDEX IF NOT EXISTS idx_reporte_lote_validacion_fecha
    ON reporte_precio (id_lote, estado_validacion, fecha_cierre DESC);

CREATE INDEX IF NOT EXISTS idx_reporte_validacion_fecha
    ON reporte_precio (estado_validacion, fecha_cierre DESC);


-- Acelera consultas de catálogo y colas de validación administrativa
CREATE INDEX IF NOT EXISTS idx_producto_categoria_activo
    ON producto (id_categoria, activo);

CREATE INDEX IF NOT EXISTS idx_cooperativa_estado
    ON cooperativa (estado_validacion);


-- Vistas de aplicación (Abstracción de herencia y catálogos)

-- Perfil unificado de productores (aplana Usuario + Producer + Cooperativa activa)
CREATE OR REPLACE VIEW vw_productores_detalle AS
SELECT
    u.id_usuario,
    (u.nombre_usuario).nombre AS nombre,
    (u.nombre_usuario).apellido_paterno AS apellido_paterno,
    (u.nombre_usuario).apellido_materno AS apellido_materno,
    u.correo_electronico,
    u.telefono,
    u.fecha_registro,
    u.estado_cuenta,
    p.trust_score,
    p.es_independiente,
    p.total_reportes_validados,
    mc.id_cooperativa,
    c.nombre_cooperativa
FROM usuario u
JOIN producer p ON p.id_usuario = u.id_usuario
LEFT JOIN membresia_cooperativa mc
    ON mc.id_usuario = p.id_usuario
   AND mc.estado_solicitud = 'verificada'
LEFT JOIN cooperativa c
    ON c.id_cooperativa = mc.id_cooperativa;

-- Perfil unificado de directivos de cooperativas
CREATE OR REPLACE VIEW vw_directivos_cooperativa AS
SELECT
    u.id_usuario,
    (u.nombre_usuario).nombre AS nombre,
    (u.nombre_usuario).apellido_paterno AS apellido_paterno,
    (u.nombre_usuario).apellido_materno AS apellido_materno,
    u.correo_electronico,
    u.estado_cuenta,
    p.trust_score,
    ca.id_cooperativa,
    c.nombre_cooperativa,
    c.estado_validacion AS estado_cooperativa,
    ca.cargo_directivo,
    ca.estado_facultad_admin
FROM usuario u
JOIN producer p ON p.id_usuario = u.id_usuario
JOIN coop_admin ca ON ca.id_usuario = p.id_usuario
JOIN cooperativa c ON c.id_cooperativa = ca.id_cooperativa;

-- Catálogo maestro de productos con su categoría resuelta
CREATE OR REPLACE VIEW vw_catalogo_productos AS
SELECT
    pr.id_producto,
    pr.nombre_producto,
    pr.producto_base,
    pr.id_categoria,
    cp.nombre_categoria,
    pr.unidad_medida,
    pr.vida_util_horas,
    pr.activo AS producto_activo,
    cp.activo AS categoria_activa
FROM producto pr
JOIN categoria_producto cp ON cp.id_categoria = pr.id_categoria;

-- Tablero de oferta activa con la última estimación de mercado del lote
CREATE OR REPLACE VIEW vw_ofertas_activas AS
SELECT
    l.id_lote,
    l.id_usuario,
    (u.nombre_usuario).nombre || ' ' || (u.nombre_usuario).apellido_paterno AS productor,
    p.trust_score,
    p.es_independiente,
    l.id_producto,
    pr.nombre_producto,
    pr.producto_base,
    cp.nombre_categoria,
    pr.unidad_medida,
    l.id_region,
    reg.nombre_region,
    reg.municipio,
    reg.estado,
    (reg.centroide).latitud AS latitud,
    (reg.centroide).longitud AS longitud,
    l.cantidad_inicial,
    l.cantidad_remanente,
    l.fecha_cosecha_captura,
    l.fecha_publicacion,
    (em.precio_estimado).p25 AS precio_p25,
    (em.precio_estimado).p50 AS precio_p50,
    (em.precio_estimado).p75 AS precio_p75,
    em.tendencia,
    em.variacion_porcentual,
    em.nivel_demanda_relativa,
    em.fecha_hora_calculo AS fecha_estimacion
FROM lote l
JOIN usuario u ON u.id_usuario = l.id_usuario
JOIN producer p ON p.id_usuario = l.id_usuario
JOIN producto pr ON pr.id_producto = l.id_producto
JOIN categoria_producto cp ON cp.id_categoria = pr.id_categoria
JOIN region reg ON reg.id_region = l.id_region
LEFT JOIN LATERAL ( -- Ejecuta esta subconsulta para cada registro de la consulta primaria
    SELECT
        precio_estimado,
        tendencia,
        variacion_porcentual,
        nivel_demanda_relativa,
        fecha_hora_calculo
    FROM estimacion_mercado
    WHERE id_lote = l.id_lote
    ORDER BY fecha_hora_calculo DESC
    LIMIT 1
) em ON TRUE
WHERE l.estado_lote = 'disponible';


-- Vista analítica (Dataset limpio para entrenamiento y evaluación de ML)
CREATE OR REPLACE VIEW vw_dataset_ml AS
SELECT
    r.id_reporte,
    r.id_lote,
    r.precio_unitario_cierre,
    r.cantidad_vendida,
    r.fecha_cierre,
    r.tiempo_absorcion_horas,
    r.peso_confianza_aplicado,
    l.id_producto,
    pr.producto_base,
    pr.id_categoria,
    cp.nombre_categoria,
    pr.unidad_medida,
    pr.vida_util_horas,
    EXTRACT(EPOCH FROM (r.fecha_cierre - l.fecha_cosecha_captura)) / 3600.0 AS edad_producto_horas,
    l.id_region,
    reg.municipio,
    reg.estado,
    (reg.centroide).latitud AS latitud,
    (reg.centroide).longitud AS longitud,
    p.es_independiente,
    cc.temperatura_celsius,
    cc.precipitacion_mm,
    cc.velocidad_viento,
    cc.alerta_meteorologica,
    ROUND(
        (EXTRACT(EPOCH FROM (r.fecha_cierre - cc.fecha_hora_registro)) / 3600.0)::NUMERIC,
        2
    ) AS antiguedad_clima_horas
FROM reporte_precio r
JOIN lote l ON l.id_lote = r.id_lote
JOIN producer p ON p.id_usuario = l.id_usuario
JOIN producto pr ON pr.id_producto = l.id_producto
JOIN categoria_producto cp ON cp.id_categoria = pr.id_categoria
JOIN region reg ON reg.id_region = l.id_region
LEFT JOIN LATERAL ( -- Ejecuta esta subconsulta para cada registro de la consulta primaria
    SELECT
        temperatura_celsius,
        precipitacion_mm,
        velocidad_viento,
        alerta_meteorologica,
        fecha_hora_registro
    FROM contexto_climatico
    WHERE id_region = l.id_region
      AND fecha_hora_registro <= r.fecha_cierre
    ORDER BY fecha_hora_registro DESC
    LIMIT 1
) cc ON TRUE
WHERE r.estado_validacion = 'aprobado';