-- Este es el segundo bloque que ejecuta Docker el iniciar. Contiene las definiciones de los triggers (BEFORE Y AFTER) para validar las 
-- restricciones de integridad, validación del dominio de los datos y automatización de actualizaciones tras cambios. 
-- Todos los scripts son indepotentes, es decir, podemos ejecutarlos varias veces sin producir errores, facilita el manejo del contenedor.


-- Geometría espacial (Entidad: region)

-- Valida que el polígono sea una geometría de formato valido en PostGIS
CREATE OR REPLACE FUNCTION fun_region_calcular_centroide()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    v_punto GEOMETRY; -- Tipo de PostGIS
BEGIN
    IF NEW.poligono_geografico IS NOT NULL THEN
        IF NOT ST_IsValid(NEW.poligono_geografico) THEN
            RAISE EXCEPTION 'El polígono geográfico de la región "%" no es una geometría válida.', NEW.nombre_region;
        END IF;

        v_punto := ST_Centroid(NEW.poligono_geografico);
        -- En SRID 4326 (WGS 84): Y = latitud, X = longitud
        -- (brujo hechicero mágico)
        NEW.centroide := ROW(
            ROUND(ST_Y(v_punto)::NUMERIC, 6),
            ROUND(ST_X(v_punto)::NUMERIC, 6)
        )::coordenada_type;
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_region_calcular_centroide ON region;
CREATE TRIGGER trg_region_calcular_centroide
BEFORE INSERT OR UPDATE OF poligono_geografico ON region
FOR EACH ROW
EXECUTE FUNCTION fun_region_calcular_centroide();


-- Jerarquía y Afiliación (Entidades: coop_admin, membresia_cooperativa)

-- Valida que las entidades coop_admin puedan suscribirse a una cooperativa como directivos
CREATE OR REPLACE FUNCTION fun_coop_admin_validar_facultad()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    v_estado_coop estado_aprobacion_enum;
BEGIN
    -- Obtenemos el estado de aprobación de la cooperativa
    SELECT estado_validacion INTO v_estado_coop
    FROM cooperativa
    WHERE id_cooperativa = NEW.id_cooperativa;

    -- Si la consulta anterior regresa NULL, entonces no existe.
    IF v_estado_coop IS NULL THEN
        RAISE EXCEPTION 'La cooperativa con ID % no existe.', NEW.id_cooperativa;
    END IF;

    -- Si aun no esta verificada, no se pueden asignar directivos.
    IF v_estado_coop <> 'verificada' THEN
        RAISE EXCEPTION 'No se pueden asignar directivos a una cooperativa con estado "%".', v_estado_coop;
    END IF;

    -- Si no existe el contrato en membresia_cooperativa, no puede ser admin de una cooperativa a la que no pertenece.
    IF NEW.estado_facultad_admin = TRUE AND NOT EXISTS (
        SELECT 1
        FROM membresia_cooperativa
        WHERE id_usuario = NEW.id_usuario
          AND id_cooperativa = NEW.id_cooperativa
          AND estado_solicitud = 'verificada'
    ) THEN
        RAISE EXCEPTION 'El productor % debe tener una membresía verificada en la cooperativa % para ejercer como directivo.',
            NEW.id_usuario, NEW.id_cooperativa;
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_coop_admin_validar_facultad ON coop_admin;
CREATE TRIGGER trg_coop_admin_validar_facultad
BEFORE INSERT OR UPDATE ON coop_admin
FOR EACH ROW
EXECUTE FUNCTION fun_coop_admin_validar_facultad();

-- Garantizar que un productor solo tenga una membresía activa o en trámite a la vez
CREATE OR REPLACE FUNCTION fun_membresia_validar_unicidad()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    -- Solo si el estado de la membresia esta en "pendiente" o "verificada"
    IF NEW.estado_solicitud IN ('pendiente', 'verificada') THEN
        -- Si un registro coincide con NEW, entonces ya existe una membresía para ese producer
        IF EXISTS (
            SELECT 1
            FROM membresia_cooperativa
            WHERE id_usuario = NEW.id_usuario
              AND estado_solicitud IN ('pendiente', 'verificada')
        ) THEN
            RAISE EXCEPTION 'El productor % ya cuenta con una afiliación activa o solicitud pendiente en otra cooperativa.',
                NEW.id_usuario;
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_membresia_validar_unicidad ON membresia_cooperativa;
CREATE TRIGGER trg_membresia_validar_unicidad
BEFORE INSERT ON membresia_cooperativa
FOR EACH ROW
EXECUTE FUNCTION fun_membresia_validar_unicidad();

-- Sincronizar bandera es_independiente y facultades directivas al cambiar estado (AFTER)
CREATE OR REPLACE FUNCTION fun_membresia_sincronizar_estado()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    -- Si existe un cambio en el estado de la solicitud
    IF OLD.estado_solicitud IS DISTINCT FROM NEW.estado_solicitud THEN
        -- Si es "verificada", el productor ya no es independiente
        IF NEW.estado_solicitud = 'verificada' THEN
            UPDATE producer
            SET es_independiente = FALSE
            WHERE id_usuario = NEW.id_usuario;

        -- Si es un estado de exclusión, entonces el producer es marcado como independiente,
        -- además pierde sus facultades administrativas (si es que las tenia)
        ELSIF NEW.estado_solicitud IN ('baja', 'suspendida', 'rechazada') THEN
            UPDATE producer
            SET es_independiente = TRUE
            WHERE id_usuario = NEW.id_usuario;

            UPDATE coop_admin
            SET estado_facultad_admin = FALSE
            WHERE id_usuario = NEW.id_usuario
              AND id_cooperativa = NEW.id_cooperativa;
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_membresia_sincronizar_estado ON membresia_cooperativa;
CREATE TRIGGER trg_membresia_sincronizar_estado
AFTER UPDATE OF estado_solicitud ON membresia_cooperativa
FOR EACH ROW
EXECUTE FUNCTION fun_membresia_sincronizar_estado();


-- Oferta y ciclo de vida (Entidad: lote)

-- Valida todo el ciclo de Producer <--> Producto para validar Lote
CREATE OR REPLACE FUNCTION fun_lote_validar_insercion()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    v_estado_cuenta estado_cuenta_enum;
    v_es_independiente BOOLEAN;
    v_id_coop INT;
    v_prod_activo BOOLEAN;
    v_vida_util INT;
    v_capacidad_max NUMERIC(10, 2);
BEGIN
    -- Se obtiene el estado de la cuenta de usuario->producer y el valor de independencia
    SELECT u.estado_cuenta, p.es_independiente
    INTO v_estado_cuenta, v_es_independiente
    FROM usuario u
    JOIN producer p ON p.id_usuario = u.id_usuario
    WHERE u.id_usuario = NEW.id_usuario;

    -- Si el registro no existe o la cuenta esta inactiva, se desvalida la inserción del lote
    IF v_estado_cuenta IS NULL OR v_estado_cuenta <> 'activo' THEN
        RAISE EXCEPTION 'El productor % no tiene una cuenta activa para publicar lotes.', NEW.id_usuario;
    END IF;

    -- Validar producto activo en catálogo
    SELECT activo, vida_util_horas
    INTO v_prod_activo, v_vida_util
    FROM producto
    WHERE id_producto = NEW.id_producto;

    IF v_prod_activo IS NOT TRUE THEN
        RAISE EXCEPTION 'El producto % no existe o se encuentra deshabilitado.', NEW.id_producto;
    END IF;

    -- Se valida el contrato producto <--> producer y se obtiene la capacidad de producción
    SELECT capacidad_maxima_jornada
    INTO v_capacidad_max
    FROM productor_producto
    WHERE id_usuario = NEW.id_usuario
      AND id_producto = NEW.id_producto;

    -- No se encontró el registro del contrato
    IF NOT FOUND THEN
        RAISE EXCEPTION 'El producto % no forma parte del perfil productivo del usuario %.',
            NEW.id_producto, NEW.id_usuario;
    END IF;

    -- La cantidad ingresada para el lote es menor o igual a cero.
    IF NEW.cantidad_inicial IS NULL OR NEW.cantidad_inicial <= 0 THEN
        RAISE EXCEPTION 'La cantidad inicial del lote debe ser mayor a cero.';
    END IF;

    -- La cantidad ingresada para el lote excede la capacidad registrada en el contrato
    IF v_capacidad_max IS NOT NULL AND NEW.cantidad_inicial > v_capacidad_max THEN
        RAISE EXCEPTION 'La cantidad publicada (%) excede la capacidad máxima por jornada (%) del productor.',
            NEW.cantidad_inicial, v_capacidad_max;
    END IF;

    -- Si está afiliado a una cooperativa, validar que corresponda a su especialidad
    IF NOT v_es_independiente THEN
        -- Se obtiene el id de la cooperativa a la que esta suscrito el producer
        SELECT id_cooperativa INTO v_id_coop
        FROM membresia_cooperativa
        WHERE id_usuario = NEW.id_usuario
          AND estado_solicitud = 'verificada'
        LIMIT 1;

        -- Si el producto del lote no esta registrado como especialidad de la cooperativa, se invalida la inserción
        IF v_id_coop IS NOT NULL AND NOT EXISTS (
            SELECT 1
            FROM especialidad_cooperativa
            WHERE id_cooperativa = v_id_coop
              AND id_producto = NEW.id_producto
        ) THEN
            RAISE EXCEPTION 'El producto % no está registrado dentro de las especialidades de la cooperativa %.',
                NEW.id_producto, v_id_coop;
        END IF;
    END IF;

    -- Si no se define fecha de publicación, es establece NOW
    NEW.fecha_publicacion := COALESCE(NEW.fecha_publicacion, NOW());
    -- Si no se define fecha de cosecha-captura se establece como la fecha de publicación
    NEW.fecha_cosecha_captura := COALESCE(NEW.fecha_cosecha_captura, NEW.fecha_publicacion);

    -- No se puede publicar antes que cosechar-capturar
    IF NEW.fecha_cosecha_captura > NEW.fecha_publicacion THEN
        RAISE EXCEPTION 'La fecha de cosecha/captura no puede ser posterior a la fecha de publicación.';
    END IF;

    -- Si la vida util del producto se acaba antes o en el instante de la fecha de publicación, 
    -- no se puede registrar el lote por cuestiones sanitarias.
    IF v_vida_util IS NOT NULL
       AND (NEW.fecha_cosecha_captura + make_interval(hours => v_vida_util)) <= NEW.fecha_publicacion THEN
        RAISE EXCEPTION 'El lote ya superó su vida útil (% horas) y no puede publicarse.', v_vida_util;
    END IF;

    -- Inicializar remanente y estado
    NEW.cantidad_remanente := NEW.cantidad_inicial;
    NEW.estado_lote := 'disponible';

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_lote_validar_insercion ON lote;
CREATE TRIGGER trg_lote_validar_insercion
BEFORE INSERT ON lote
FOR EACH ROW
EXECUTE FUNCTION fun_lote_validar_insercion();

-- Bloquear mutaciones sobre lotes cerrados y cerrar al agotar inventario
CREATE OR REPLACE FUNCTION fun_lote_controlar_actualizacion()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    -- No se puede modificar el estado de un lote que ya fue completamente vendido o expiro
    IF OLD.estado_lote IN ('vendido', 'expirado') THEN
        RAISE EXCEPTION 'No se puede modificar un lote en estado "%".', OLD.estado_lote;
    END IF;

    -- La cantidad remanente no puede ser negativa
    IF NEW.cantidad_remanente < 0 THEN
        RAISE EXCEPTION 'La cantidad remanente del lote no puede ser negativa.';
    END IF;

    -- Si la cantidad remanente es cero y el estado sigue en disponible, entonces el lote se marca como 
    -- vendido
    IF NEW.cantidad_remanente = 0 AND NEW.estado_lote = 'disponible' THEN
        NEW.estado_lote := 'vendido';
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_lote_controlar_actualizacion ON lote;
CREATE TRIGGER trg_lote_controlar_actualizacion
BEFORE UPDATE ON lote
FOR EACH ROW
EXECUTE FUNCTION fun_lote_controlar_actualizacion();


-- Cierre de ventanas y control de anomalías (Entidad: reporte_precio)

-- Validar la inserción de un reporte de precio y su suscripción a un lote valido.
CREATE OR REPLACE FUNCTION fun_reporte_precio_procesar_insercion()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    -- Umbrales provisionales (se ajustarán al integrar pesos de Neo4j)
    c_trust_min_aprobado CONSTANT NUMERIC(5, 4) := 0.3500;
    c_margen_sombra_pct  CONSTANT NUMERIC(5, 4) := 0.2500;

    v_id_usuario INT;
    v_remanente NUMERIC(10, 2);
    v_fecha_cosecha TIMESTAMPTZ;
    v_fecha_pub TIMESTAMPTZ;
    v_estado_lote estado_lote_enum;
    v_vida_util INT;
    v_trust_score NUMERIC(5, 4);
    v_precio_est precio_estimado_type;
    v_p25 NUMERIC(10, 2);
    v_p75 NUMERIC(10, 2);
BEGIN
    -- Obtenemos información del lote al que esta suscrito y del contrato producto <--> producer del lote
    SELECT l.id_usuario, l.cantidad_remanente, l.fecha_cosecha_captura,
           l.fecha_publicacion, l.estado_lote, pr.vida_util_horas, p.trust_score
    INTO v_id_usuario, v_remanente, v_fecha_cosecha,
         v_fecha_pub, v_estado_lote, v_vida_util, v_trust_score
    FROM lote l
    JOIN producto pr ON pr.id_producto = l.id_producto
    JOIN producer p ON p.id_usuario = l.id_usuario
    WHERE l.id_lote = NEW.id_lote;

    -- Si no existe el lote, no puede existir un reporte
    IF NOT FOUND THEN
        RAISE EXCEPTION 'El lote % no existe.', NEW.id_lote;
    END IF;

    -- Si el lote no esta disponible, no pueden hacerse reportes sobre dicho lote
    IF v_estado_lote <> 'disponible' THEN
        RAISE EXCEPTION 'No se pueden registrar ventas sobre un lote en estado "%".', v_estado_lote;
    END IF;

    -- Si no se define la fecha de cierre del reporte, entonces fecha cierre es NOW
    NEW.fecha_cierre := COALESCE(NEW.fecha_cierre, NOW());

    -- Si el lote expira antes que la fecha de cierre del reporte, no se puede proceder
    IF v_vida_util IS NOT NULL
       AND (v_fecha_cosecha + make_interval(hours => v_vida_util)) <= NEW.fecha_cierre THEN
        RAISE EXCEPTION 'El lote % ya expiró por vida útil y no admite cierres de venta.', NEW.id_lote;
    END IF;

    -- No se pueder regalar las cosas
    IF NEW.precio_unitario_cierre IS NULL OR NEW.precio_unitario_cierre <= 0 THEN
        RAISE EXCEPTION 'El precio unitario de cierre debe ser mayor a cero.';
    END IF;

    -- Validaciones para cantidad vendidad: No se puede vender nada y no se puede vender más de lo que queda del lote
    IF NEW.cantidad_vendida IS NULL OR NEW.cantidad_vendida <= 0 OR NEW.cantidad_vendida > v_remanente THEN
        RAISE EXCEPTION 'Cantidad vendida (%) inválida frente al remanente disponible (%).',
            NEW.cantidad_vendida, v_remanente;
    END IF;

    -- No se pueden vender cosas antes de publicarlas
    IF NEW.fecha_cierre < v_fecha_pub THEN
        RAISE EXCEPTION 'La fecha de cierre no puede ser anterior a la publicación del lote.';
    END IF;

    -- Se calcula el tiempo que tarda un lote en ser vendido (sirve para calculos de demanda)
    NEW.tiempo_absorcion_horas := ROUND(
        (EXTRACT(EPOCH FROM (NEW.fecha_cierre - v_fecha_pub)) / 3600.0)::NUMERIC,
        2
    );
    -- Peso confianza del producer a aplicar sobre su reporte
    NEW.peso_confianza_aplicado := COALESCE(v_trust_score, 0.0000);

    -- Clasificación automática si no fue forzada explícitamente
    IF NEW.estado_validacion IS NULL THEN
        -- Obtenemos el precio estimado para el lote sobre el que se aplica el reporte
        SELECT precio_estimado INTO v_precio_est
        FROM estimacion_mercado
        WHERE id_lote = NEW.id_lote
        ORDER BY fecha_hora_calculo DESC
        LIMIT 1;

        -- Caso Cold Start (sin estimación previa de ML para el lote)
        IF v_precio_est IS NULL THEN
            NEW.estado_validacion := 'sombra';
        ELSE
            v_p25 := (v_precio_est).p25;
            v_p75 := (v_precio_est).p75;

            -- Se aplican los pesos temporales para ver que tanto se desvia el precio reportado del precio estimado
            IF NEW.precio_unitario_cierre < (v_p25 * (1.0 - c_margen_sombra_pct))
               OR NEW.precio_unitario_cierre > (v_p75 * (1.0 + c_margen_sombra_pct)) THEN
                NEW.estado_validacion := 'cuarentena';
            ELSIF NEW.precio_unitario_cierre < v_p25
               OR NEW.precio_unitario_cierre > v_p75
               OR NEW.peso_confianza_aplicado < c_trust_min_aprobado THEN
                NEW.estado_validacion := 'sombra';
            ELSE
                NEW.estado_validacion := 'aprobado';
            END IF;
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_reporte_precio_procesar_insercion ON reporte_precio;
CREATE TRIGGER trg_reporte_precio_procesar_insercion
BEFORE INSERT ON reporte_precio
FOR EACH ROW
EXECUTE FUNCTION fun_reporte_precio_procesar_insercion();

-- Descontar inventario en lote y actualizar contador de reportes validados (AFTER)
CREATE OR REPLACE FUNCTION fun_reporte_precio_post_insercion()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    v_id_usuario INT;
BEGIN
    -- Se actualiza la cantidad remanente del lote
    UPDATE lote
    SET cantidad_remanente = cantidad_remanente - NEW.cantidad_vendida
    WHERE id_lote = NEW.id_lote
    RETURNING id_usuario INTO v_id_usuario; -- Obtenemos el id del producer del lote

    -- Se actualiza la cantidad de reportes realizados por el producer
    IF NEW.estado_validacion = 'aprobado' THEN
        UPDATE producer
        SET total_reportes_validados = total_reportes_validados + 1
        WHERE id_usuario = v_id_usuario;
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_reporte_precio_post_insercion ON reporte_precio;
CREATE TRIGGER trg_reporte_precio_post_insercion
AFTER INSERT ON reporte_precio
FOR EACH ROW
EXECUTE FUNCTION fun_reporte_precio_post_insercion();


-- Coherencia analítica (Entidad: estimacion_mercado)

-- Validar que los valores de los percentiles estimados (capa ML) cumplan con:
-- p25 <= p50 <= p75
CREATE OR REPLACE FUNCTION fun_estimacion_validar_percentiles()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    -- Validar que los percentiles no sean NULL
    IF (NEW.precio_estimado).p25 IS NULL
       OR (NEW.precio_estimado).p50 IS NULL
       OR (NEW.precio_estimado).p75 IS NULL THEN
        RAISE EXCEPTION 'Los percentiles p25, p50 y p75 de la estimación son obligatorios.';
    END IF;

    -- Validar que el percentil bajo no sea cero o menor
    IF (NEW.precio_estimado).p25 <= 0 THEN
        RAISE EXCEPTION 'El percentil p25 debe ser mayor a cero.';
    END IF;

    -- Validar que se comple con: p25 <= p50 <= p75
    IF NOT ((NEW.precio_estimado).p25 <= (NEW.precio_estimado).p50
            AND (NEW.precio_estimado).p50 <= (NEW.precio_estimado).p75) THEN
        RAISE EXCEPTION 'Los percentiles deben cumplir la relación p25 <= p50 <= p75.';
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_estimacion_validar_percentiles ON estimacion_mercado;
CREATE TRIGGER trg_estimacion_validar_percentiles
BEFORE INSERT OR UPDATE ON estimacion_mercado
FOR EACH ROW
EXECUTE FUNCTION fun_estimacion_validar_percentiles();