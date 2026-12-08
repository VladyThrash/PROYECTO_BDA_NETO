-- Se definen las Tablas, Types, Enums y relaciones basado en el analisis de entidades, clases y atributos.
-- Docker ejecuta todos los archivos SQL cuando el volumen se crea desde cero. Las siguientes sentencias son "idempotentes", 
-- es decir, pueden ser ejecutadas multiples veces sin producir errores.
-- Todas las restricciones de integridad se validan con Triggers (BEFORE y AFTER) y lógica transaccional con SP's.


-- Habilitar la extensión espacial (PostGIS) de forma segura.
CREATE EXTENSION IF NOT EXISTS postgis;

-- No se puede utilizar "IF NOT EXISTS" directamente sobre "CREATE TYPE". Para ello primero se verifica su existencia dentro 
-- del catálogo del sistema "pg_type" dentro de una sentencia "DO".
DO $$
BEGIN
    -- Type para el nombre completo
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'nombre_completo_type') THEN
        CREATE TYPE nombre_completo_type AS (
            nombre VARCHAR(60),
            apellido_paterno VARCHAR(60),
            apellido_materno VARCHAR(60)
        );
    END IF;

    -- Enum para el estado de la cuenta
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'estado_cuenta_enum') THEN
        CREATE TYPE estado_cuenta_enum AS ENUM (
            'activo',
            'suspendido',
            'pendiente'
        );
    END IF;

    -- Enum para cargos directivos
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'cargo_directivo_enum') THEN
    CREATE TYPE cargo_directivo_enum AS ENUM (
        'presidente',
        'secretario',
        'tesorero'
    );
    END IF;

    -- Enum para estado de validación de cooperativas y membresias
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'estado_aprobacion_enum') THEN
    CREATE TYPE estado_aprobacion_enum AS ENUM (
        'pendiente',
        'verificada',
        'rechazada',
        'suspendida',
        'baja'
    );
    END IF;

    -- Type para el centroide de una coordenada.
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'coordenada_type') THEN
    CREATE TYPE coordenada_type AS (
        latitud NUMERIC(9, 6),
        longitud NUMERIC(9, 6)
    );
    END IF;

    -- Enum para la unidad de medida del producto
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'unidad_medida_enum') THEN
        CREATE TYPE unidad_medida_enum AS ENUM (
            'kg',
            'g',
            'lbs',
            'ton',
            'caja',
            'l',
            'oz'
        );
    END IF;

    -- Enum para el estado del lote
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'estado_lote_enum') THEN
    CREATE TYPE estado_lote_enum AS ENUM (
        'disponible',
        'vendido',
        'expirado'
    );
    END IF;

    -- Type para la tupla de percentiles de precio estimado de estimación de mercado
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'precio_estimado_type') THEN
    CREATE TYPE precio_estimado_type AS (
        p25 NUMERIC(10, 2),
        p50 NUMERIC(10, 2),
        p75 NUMERIC(10, 2)
    );
    END IF;

    -- Enum para la tendencia del mercado
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'tendencia_enum') THEN
        CREATE TYPE tendencia_enum AS ENUM (
            'alza',
            'baja',
            'estable'
        );
    END IF;

    -- Enum para el nivel de demanda del mercado
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'nivel_demanda_enum') THEN
        CREATE TYPE nivel_demanda_enum AS ENUM (
            'baja',
            'equilibrada',
            'alta'
        );
    END IF;

    -- Enum para el estado de validación de un reporte
    IF NOT EXISTS (SELECT 1 FROM pg_type WHERE typname = 'estado_validacion_reporte_enum') THEN
    CREATE TYPE estado_validacion_reporte_enum AS ENUM (
        'aprobado',
        'sombra',
        'cuarentena'
    );
    END IF;
END $$;


-- Superclase Usuario
CREATE TABLE IF NOT EXISTS usuario (
    id_usuario INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, -- Like as SERIAL
    nombre_usuario nombre_completo_type NOT NULL,
    correo_electronico VARCHAR(150) UNIQUE NOT NULL,
    telefono VARCHAR(20) NOT NULL,
    contrasena_hash TEXT NOT NULL,
    fecha_registro TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    estado_cuenta estado_cuenta_enum NOT NULL DEFAULT 'pendiente' -- Todos inician como pendientes a validar
);

-- Subclase Sys_admin (Usuario -> Sys_admin)
CREATE TABLE IF NOT EXISTS sys_admin (
    id_usuario INT PRIMARY KEY REFERENCES usuario(id_usuario) ON DELETE CASCADE, -- Como "FOREING KEY() REFERENCES TABLE()" pero menos verboso
    clave_auditor VARCHAR(50),
    fecha_ultima_auditoria TIMESTAMPTZ
);

-- Subclase Producer (Usuario -> Producer)
CREATE TABLE IF NOT EXISTS producer (
    id_usuario INT PRIMARY KEY REFERENCES usuario(id_usuario) ON DELETE CASCADE,
    trust_score NUMERIC(5, 4) DEFAULT 0.0000, -- Peso o confianza el producer sobre la estimación del sistema, todos inician en cero.
    es_independiente BOOLEAN DEFAULT TRUE, -- Todos inician sin estar asociados a una cooperativa
    total_reportes_validados INT DEFAULT 0
);

-- Entidad Cooperativa
CREATE TABLE IF NOT EXISTS cooperativa (
    id_cooperativa INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    validado_por INT REFERENCES sys_admin(id_usuario),
    codigo_registro_oficial VARCHAR(100),
    nombre_cooperativa VARCHAR(150),
    rfc VARCHAR(15),
    estado_validacion estado_aprobacion_enum DEFAULT 'pendiente', -- Todas inician sin ser validadas
    fecha_solicitud TIMESTAMPTZ DEFAULT NOW(),
    fecha_validacion TIMESTAMPTZ
);

-- Subclase Coop_admin (Usuario -> Producer -> Coop_admin)
CREATE TABLE IF NOT EXISTS coop_admin (
    id_usuario INT PRIMARY KEY REFERENCES producer(id_usuario) ON DELETE CASCADE,
    id_cooperativa INT REFERENCES cooperativa(id_cooperativa),
    cargo_directivo cargo_directivo_enum,
    estado_facultad_admin BOOLEAN DEFAULT TRUE
);

-- Entidad Region (brujo hechicero mágico)
CREATE TABLE IF NOT EXISTS region (
    id_region INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    nombre_region VARCHAR(120),
    municipio VARCHAR(100),
    estado VARCHAR(100),
    poligono_geografico GEOMETRY(Polygon, 4326), -- Tipo especial de PostGIS (brujo hechicero mágico)
    centroide coordenada_type
);
-- para que PostGIS resuelva consultas geográficas (ST_Contains, ST_Within) sin escanear toda la tabla (brujo hechicero mágico).
CREATE INDEX IF NOT EXISTS idx_region_poligono ON region USING GIST (poligono_geografico);

-- Diccionario de categorías de Productos (Catálogo)
CREATE TABLE IF NOT EXISTS categoria_producto (
    id_categoria INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    nombre_categoria VARCHAR(80),
    descripcion TEXT,
    activo BOOLEAN DEFAULT TRUE
);

-- Enitdad Producto
CREATE TABLE IF NOT EXISTS producto (
    id_producto INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_categoria INT REFERENCES categoria_producto(id_categoria), -- Referencia al diccionario de categorías
    nombre_producto VARCHAR(120), -- Nombre comercial del producto
    producto_base VARCHAR(100), -- Nombre del producto base con el que se elaboro el actual
    unidad_medida unidad_medida_enum,
    vida_util_horas INT,
    activo BOOLEAN DEFAULT TRUE
);

-- Entidad Membresia_Cooperativa
CREATE TABLE IF NOT EXISTS membresia_cooperativa (
    id_membresia INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_usuario INT REFERENCES producer(id_usuario) ON DELETE CASCADE,
    id_cooperativa INT REFERENCES cooperativa(id_cooperativa) ON DELETE CASCADE,
    aprobado_por INT REFERENCES coop_admin(id_usuario),
    estado_solicitud estado_aprobacion_enum DEFAULT 'pendiente', -- Todas inician sin ser validadas
    fecha_solicitud TIMESTAMPTZ DEFAULT NOW(),
    fecha_resolucion TIMESTAMPTZ
);

-- Entidad Producto_Productor
CREATE TABLE IF NOT EXISTS productor_producto (
    id_usuario INT REFERENCES producer(id_usuario) ON DELETE CASCADE,
    id_producto INT REFERENCES producto(id_producto) ON DELETE CASCADE,
    capacidad_maxima_jornada NUMERIC(10, 2),
    fecha_alta TIMESTAMPTZ DEFAULT NOW(),
    PRIMARY KEY (id_usuario, id_producto) -- PK compuesta, evita que los contratos entre Producto y Producer se repitan para el mismo par.
);

-- Entidad Especialidad_Cooperativa
CREATE TABLE IF NOT EXISTS especialidad_cooperativa (
    id_cooperativa INT REFERENCES cooperativa(id_cooperativa) ON DELETE CASCADE,
    id_producto INT REFERENCES producto(id_producto) ON DELETE CASCADE,
    fecha_asignacion TIMESTAMPTZ DEFAULT NOW(),
    PRIMARY KEY (id_cooperativa, id_producto) -- PK compuesta, evita que los contratos entre Producto y Cooperativa se repitan para el mismo par.
);

-- Entidad transaccional Lote
CREATE TABLE IF NOT EXISTS lote (
    id_lote INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_usuario INT REFERENCES producer(id_usuario) ON DELETE CASCADE,
    id_region INT REFERENCES region(id_region),
    id_producto INT REFERENCES producto(id_producto),
    cantidad_inicial NUMERIC(10, 2),
    cantidad_remanente NUMERIC(10, 2),
    fecha_cosecha_captura TIMESTAMPTZ,
    fecha_publicacion TIMESTAMPTZ DEFAULT NOW(),
    estado_lote estado_lote_enum DEFAULT 'disponible' -- Un lote simpre inicia disponible
);

-- Entidad transaccional Contexto_Climatico
CREATE TABLE IF NOT EXISTS contexto_climatico (
    id_contexto INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_region INT REFERENCES region(id_region),
    fecha_hora_registro TIMESTAMPTZ DEFAULT NOW(),
    temperatura_celsius NUMERIC(5, 2),
    precipitacion_mm NUMERIC(6, 2),
    velocidad_viento NUMERIC(5, 2),
    alerta_meteorologica BOOLEAN DEFAULT FALSE
);

-- Entidad Estimacion_Mercado
CREATE TABLE IF NOT EXISTS estimacion_mercado (
    id_estimacion INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_lote INT REFERENCES lote(id_lote) ON DELETE CASCADE, -- Da contexto de mercado a un Lote completo
    fecha_hora_calculo TIMESTAMPTZ DEFAULT NOW(),
    precio_estimado precio_estimado_type, -- Percentiles
    tendencia tendencia_enum,
    variacion_porcentual NUMERIC(6, 2),
    nivel_demanda_relativa nivel_demanda_enum
);

-- Entidad Reporte_Precio
CREATE TABLE IF NOT EXISTS reporte_precio (
    id_reporte INT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    id_lote INT REFERENCES lote(id_lote) ON DELETE CASCADE, -- Indica las transacciones realizadas sobre un Lote
    precio_unitario_cierre NUMERIC(10, 2),
    cantidad_vendida NUMERIC(10, 2),
    fecha_cierre TIMESTAMPTZ DEFAULT NOW(),
    tiempo_absorcion_horas NUMERIC(8, 2),
    estado_validacion estado_validacion_reporte_enum,
    peso_confianza_aplicado NUMERIC(5, 4) -- Instantánea trust_score del producer
);