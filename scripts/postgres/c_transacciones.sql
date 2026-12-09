-- Este es el tercer bloque que ejecuta Docker al inicializar. Contiene las definiciones de los STORED PROCEDURE para aplicar  
-- los flujos transaccionales explícitos, gobernanza y tareas programadas de mantenimiento. 
-- Todos los scripts son indepotentes, es decir, podemos ejecutarlos varias veces sin producir errores, facilita el manejo del contenedor.


-- Alta atómica de jerarquía de usuarios

-- Dar de alta a un usuario de la subclase sys_admin
CREATE OR REPLACE PROCEDURE sp_registrar_sys_admin(
    IN p_nombre VARCHAR(60),
    IN p_apellido_paterno VARCHAR(60),
    IN p_apellido_materno VARCHAR(60),
    IN p_correo VARCHAR(150),
    IN p_telefono VARCHAR(20),
    IN p_contrasena_hash TEXT,
    IN p_clave_auditor VARCHAR(50),
    INOUT p_id_usuario INT DEFAULT NULL
)
LANGUAGE plpgsql
AS $$
BEGIN
    -- Insertamos dentro de la superclase Usuario
    INSERT INTO usuario (
        nombre_usuario,
        correo_electronico,
        telefono,
        contrasena_hash,
        estado_cuenta
    )
    VALUES (
        ROW(p_nombre, p_apellido_paterno, p_apellido_materno)::nombre_completo_type, -- Insertamos un type nombre_completo
        p_correo,
        p_telefono,
        p_contrasena_hash,
        'activo' -- La cuenta incia en estado activo
    )
    RETURNING id_usuario INTO p_id_usuario; -- Obtenemos el id del usuario

    -- Insertamos dentro de la subclase Sys_Admin
    INSERT INTO sys_admin (id_usuario, clave_auditor)
    VALUES (p_id_usuario, p_clave_auditor);
END;
$$;

-- Dar de alta a un usuario de la subclase producer
CREATE OR REPLACE PROCEDURE sp_registrar_productor(
    IN p_nombre VARCHAR(60),
    IN p_apellido_paterno VARCHAR(60),
    IN p_apellido_materno VARCHAR(60),
    IN p_correo VARCHAR(150),
    IN p_telefono VARCHAR(20),
    IN p_contrasena_hash TEXT,
    INOUT p_id_usuario INT DEFAULT NULL
)
LANGUAGE plpgsql
AS $$
BEGIN
    -- Insertamos dentro de la superclase usuario
    INSERT INTO usuario (
        nombre_usuario,
        correo_electronico,
        telefono,
        contrasena_hash,
        estado_cuenta
    )
    VALUES (
        ROW(p_nombre, p_apellido_paterno, p_apellido_materno)::nombre_completo_type, -- Es un type
        p_correo,
        p_telefono,
        p_contrasena_hash,
        'pendiente' -- La cuenta incia pendiente, debe de ser validada por un sys_admin
    )
    RETURNING id_usuario INTO p_id_usuario; -- Obtenemos el id del usuario

    -- Insertamos dentro de la subclase producer
    INSERT INTO producer (
        id_usuario,
        trust_score,
        es_independiente,
        total_reportes_validados
    )
    VALUES (p_id_usuario, 0.0000, TRUE, 0); -- La definición de la tabla ya trae DEFAULT
END;
$$;


-- Flujos de gobernanza y auditoría

-- Validar y dar de alta una cooperativa, solo un sys_admin puede realizar procedimiento.
CREATE OR REPLACE PROCEDURE sp_validar_cooperativa(
    IN p_id_cooperativa INT,
    IN p_id_sys_admin INT,
    IN p_id_productor_fundador INT,
    IN p_aprobar BOOLEAN
)
LANGUAGE plpgsql
AS $$
DECLARE
    v_estado_actual estado_aprobacion_enum;
BEGIN
    -- Validar que el sys_admin exista y se encuentre activo
    IF NOT EXISTS (
        SELECT 1
        FROM sys_admin s
        JOIN usuario u ON u.id_usuario = s.id_usuario
        WHERE s.id_usuario = p_id_sys_admin
          AND u.estado_cuenta = 'activo'
    ) THEN
        RAISE EXCEPTION 'El administrador de sistema % no existe o no está activo.', p_id_sys_admin;
    END IF;

    -- Obtener el estado de la cooperativa y bloquear la fila hasta que termine la transacción
    SELECT estado_validacion INTO v_estado_actual
    FROM cooperativa
    WHERE id_cooperativa = p_id_cooperativa
    FOR UPDATE;

    -- No se encontró el registro de la cooperativa
    IF NOT FOUND THEN
        RAISE EXCEPTION 'La cooperativa % no existe.', p_id_cooperativa;
    END IF;

    -- Si el estado de la cooperativa no es pendiente, el alta ya fue dictaminada
    IF v_estado_actual <> 'pendiente' THEN
        RAISE EXCEPTION 'La cooperativa % ya fue dictaminada previamente (estado: %).',
            p_id_cooperativa, v_estado_actual;
    END IF;

    -- Validar el registro
    IF p_aprobar THEN
        -- Atualizamos el registro de la cooperativa para darla como verificada
        UPDATE cooperativa
        SET estado_validacion = 'verificada',
            validado_por = p_id_sys_admin,
            fecha_validacion = NOW()
        WHERE id_cooperativa = p_id_cooperativa;

        -- Establecer el contrato cooperativa - producer en membresia_cooperativa para el fundador
        INSERT INTO membresia_cooperativa (
            id_usuario,
            id_cooperativa,
            estado_solicitud,
            fecha_resolucion
        )
        VALUES (
            p_id_productor_fundador,
            p_id_cooperativa,
            'verificada',
            NOW()
        );

        -- El fundador ya no es independiente
        UPDATE producer
        SET es_independiente = FALSE
        WHERE id_usuario = p_id_productor_fundador;

        -- Ahora coop_admin se suscribe al producer para identificarlo como directivo de la cooperativa
        INSERT INTO coop_admin (
            id_usuario,
            id_cooperativa,
            cargo_directivo,
            estado_facultad_admin
        )
        VALUES (
            p_id_productor_fundador,
            p_id_cooperativa,
            'presidente',
            TRUE
        );

    -- Rechazar el registro
    ELSE
        UPDATE cooperativa
        SET estado_validacion = 'rechazada',
            validado_por = p_id_sys_admin,
            fecha_validacion = NOW()
        WHERE id_cooperativa = p_id_cooperativa;
    END IF;

    -- Guardar ultima auditoria del sys_admin
    UPDATE sys_admin
    SET fecha_ultima_auditoria = NOW()
    WHERE id_usuario = p_id_sys_admin;
END;
$$;

-- Validar las solicitudes para adhesión a cooperativa por parte de los producer
CREATE OR REPLACE PROCEDURE sp_resolver_membresia(
    IN p_id_membresia INT,
    IN p_id_coop_admin INT,
    IN p_aprobar BOOLEAN
)
LANGUAGE plpgsql
AS $$
DECLARE
    v_id_coop INT;
    v_estado_sol estado_aprobacion_enum;
BEGIN
    -- Obtenemos el id de la cooperativa y el estado de la solicitud dada la id de la membresia,
    -- bloquea la fila hasta que termine la transacción
    SELECT id_cooperativa, estado_solicitud
    INTO v_id_coop, v_estado_sol
    FROM membresia_cooperativa
    WHERE id_membresia = p_id_membresia
    FOR UPDATE;

    -- No existe el registro
    IF NOT FOUND THEN
        RAISE EXCEPTION 'La solicitud de membresía % no existe.', p_id_membresia;
    END IF;

    -- Si el estado de la solicitud no es pendiente, esta ya fue resuelta
    IF v_estado_sol <> 'pendiente' THEN
        RAISE EXCEPTION 'La solicitud % ya fue resuelta (estado: %).', p_id_membresia, v_estado_sol;
    END IF;

    -- Validar que el coop_admin tenga facultades administrativas y este asociado a la dicha
    IF NOT EXISTS (
        SELECT 1
        FROM coop_admin
        WHERE id_usuario = p_id_coop_admin
          AND id_cooperativa = v_id_coop
          AND estado_facultad_admin = TRUE
    ) THEN
        RAISE EXCEPTION 'El usuario % no tiene facultades administrativas vigentes en la cooperativa %.',
            p_id_coop_admin, v_id_coop;
    END IF;

    -- Aceptar o rechazar la membresia dado p_aprobar aplicando un ternario
    UPDATE membresia_cooperativa
    SET aprobado_por = p_id_coop_admin,
        estado_solicitud = (CASE WHEN p_aprobar THEN 'verificada' ELSE 'rechazada' END)::estado_aprobacion_enum,
        fecha_resolucion = NOW()
    WHERE id_membresia = p_id_membresia;
END;
$$;

-- Dar de baja a un producer de una cooperativa si es que pertence a ella
CREATE OR REPLACE PROCEDURE sp_solicitar_baja_cooperativa(
    IN p_id_usuario INT
)
LANGUAGE plpgsql
AS $$
DECLARE
    v_id_membresia INT;
BEGIN
    -- Obtener el id de la membresia dado el id del usuario y que se encuentre verificada, 
    -- bloquea la fila hasta que termine la transacción
    SELECT id_membresia INTO v_id_membresia
    FROM membresia_cooperativa
    WHERE id_usuario = p_id_usuario
      AND estado_solicitud = 'verificada'
    FOR UPDATE;

    -- No se encontro el registro
    IF NOT FOUND THEN
        RAISE EXCEPTION 'El productor % no cuenta con una afiliación activa para dar de baja.', p_id_usuario;
    END IF;

    -- Marcamos la membresia como baja y cambiamos la fecha de resolución
    UPDATE membresia_cooperativa
    SET estado_solicitud = 'baja',
        fecha_resolucion = NOW()
    WHERE id_membresia = v_id_membresia;
END;
$$;

-- Herramienta para que un sys_admin audite los reportes de cuarentena
CREATE OR REPLACE PROCEDURE sp_auditar_reporte_cuarentena(
    IN p_id_reporte INT,
    IN p_id_sys_admin INT,
    IN p_aprobar BOOLEAN
)
LANGUAGE plpgsql
AS $$
DECLARE
    v_estado_rep estado_validacion_reporte_enum;
    v_id_usuario INT;
BEGIN
    -- Validar la existencia del sys_admin
    IF NOT EXISTS (
        SELECT 1
        FROM sys_admin s
        JOIN usuario u ON u.id_usuario = s.id_usuario
        WHERE s.id_usuario = p_id_sys_admin
          AND u.estado_cuenta = 'activo'
    ) THEN
        RAISE EXCEPTION 'El administrador de sistema % no existe o no está activo.', p_id_sys_admin;
    END IF;

    -- Obtener el estado del reporte y el id del producer que lo generó
    -- bloquear la fila hasta que termine la transacción
    SELECT r.estado_validacion, l.id_usuario
    INTO v_estado_rep, v_id_usuario
    FROM reporte_precio r
    JOIN lote l ON l.id_lote = r.id_lote
    WHERE r.id_reporte = p_id_reporte
    FOR UPDATE;

    -- No existe el registro
    IF NOT FOUND THEN
        RAISE EXCEPTION 'El reporte de precio % no existe.', p_id_reporte;
    END IF;

    -- Validar que el reporte se encuentre en cuarentena
    IF v_estado_rep <> 'cuarentena' THEN
        RAISE EXCEPTION 'El reporte % no se encuentra en cuarentena (estado actual: %).',
            p_id_reporte, v_estado_rep;
    END IF;

    -- Para aprobar el reporte
    IF p_aprobar THEN
        -- Se cambia el estado del reporte a aprobado
        UPDATE reporte_precio
        SET estado_validacion = 'aprobado'
        WHERE id_reporte = p_id_reporte;

        -- Se valida como aprobado y se le marca a producer como un nuevo reporte validado
        UPDATE producer
        SET total_reportes_validados = total_reportes_validados + 1
        WHERE id_usuario = v_id_usuario;
    END IF;

    -- Guardamos la fecha de la ultima auditoria del sys_admin
    UPDATE sys_admin
    SET fecha_ultima_auditoria = NOW()
    WHERE id_usuario = p_id_sys_admin;
END;
$$;


-- Mantenimiento y sincronización con motores externos

-- Poner en estado expirado a todos los lotes que han vencido su vida util.
CREATE OR REPLACE PROCEDURE sp_expirar_lotes_vencidos(
    INOUT p_total_expirados INT DEFAULT 0
)
LANGUAGE plpgsql
AS $$
BEGIN
    -- Actauliza el registro de tods los lotes que han vencido su vida util marcandolos como expirados
    UPDATE lote l
    SET estado_lote = 'expirado'
    FROM producto p
    WHERE l.id_producto = p.id_producto
      AND l.estado_lote = 'disponible'
      AND p.vida_util_horas IS NOT NULL
      AND (l.fecha_cosecha_captura + make_interval(hours => p.vida_util_horas)) <= NOW();

    -- Obtiene el conteo de las filas actualizadas
    GET DIAGNOSTICS p_total_expirados = ROW_COUNT;
END;
$$;

-- Recibe dos arreglos paralelos unidimensionales (INT[] y NUMERIC(5, 4)[]) para actualizar todos los puntajes en una sola operación 
-- por lotes (batch), evitando hacer cientos de llamadas individuales desde el backend cada vez que Neo4j recalcula los pesos del grafo.
-- (brujo hechicero mágico)
CREATE OR REPLACE PROCEDURE sp_sincronizar_trust_scores(
    IN p_usuarios INT[],
    IN p_scores NUMERIC(5, 4)[],
    INOUT p_actualizados INT DEFAULT 0
)
LANGUAGE plpgsql
AS $$
BEGIN
    -- Verificar que las longitudes de los parámetros sean iguales
    IF array_length(p_usuarios, 1) IS DISTINCT FROM array_length(p_scores, 1) THEN
        RAISE EXCEPTION 'Los arreglos de usuarios y puntajes deben tener la misma longitud.';
    END IF;

    -- Combina posición por posición usuarios y scores generando una tabla virtual en memoria.
    -- Aplica la actualización para cada indice del batch en una sola pasada.
    UPDATE producer pr
    SET trust_score = LEAST(1.0000, GREATEST(0.0000, batch.nuevo_score))
    FROM unnest(p_usuarios, p_scores) AS batch(id_usuario, nuevo_score)
    WHERE pr.id_usuario = batch.id_usuario;

    -- Obtiene el total de filas actualizadas
    GET DIAGNOSTICS p_actualizados = ROW_COUNT;
END;
$$;