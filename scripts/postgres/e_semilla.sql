-- Este es el ultimo bloque SQL que ejecuta Docker. Contendrá únicamente registros maestros de baja volatilidad necesarios para 
-- que el sistema opere desde el primer segundo y para que los scripts externos tengan llaves foráneas válidas contra las cuales mapear.
-- Scripts idempotentes para facilitar la ejecución del contenedor.


-- Carga inicial de datos semilla: SysAdmin raíz, catálogo de
-- categorías, regiones pesqueras de Veracruz (PostGIS) y catálogo comercial
-- de pesquerías veracruzanas.


-- Administrador raíz del sistema 
DO $$
DECLARE
    v_admin_id INT;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM usuario WHERE correo_electronico = 'admin@neto.mx'
    ) THEN
        CALL sp_registrar_sys_admin(
            'Administrador',
            'Sistema',
            'NETO',
            'admin@neto.mx',
            '2290000000',
            -- Hash BCrypt de prueba ('AdminNeto2026!')
            '$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy',
            'AUD-NETO-VER-001',
            v_admin_id
        );
    END IF;
END $$;


-- Diccionario de categorías de producto
INSERT INTO categoria_producto (nombre_categoria, descripcion, activo)
SELECT v.nombre, v.descripcion, TRUE
FROM (VALUES
    ('Pesca y Acuacultura', 'Especies marinas, estuarinas y dulceacuícolas de captura ribereña, altura o cultivo acuícola.'),
    ('Granos y Cereales',   'Semillas secas y cereales básicos de almacenamiento prolongado.'),
    ('Hortalizas',          'Cultivos herbáceos de huerta incluyendo bulbos, raíces y tallos comestibles.'),
    ('Frutas',              'Frutos frescos de clima tropical, subtropical y templado.'),
    ('Verduras',            'Hortalizas de hoja verde e inflorescencias frescas de ciclo corto.')
) AS v(nombre, descripcion)
WHERE NOT EXISTS (
    SELECT 1 FROM categoria_producto cp WHERE cp.nombre_categoria = v.nombre
);


-- (brujo hechicero mágico) 
-- REGIONES PESQUERAS DE VERACRUZ (Polígonos WGS 84 / SRID 4326)
-- Nota: El trigger trg_region_calcular_centroide calculará automáticamente
--       el campo compuesto centroide (latitud, longitud) al insertar.
INSERT INTO region (nombre_region, municipio, estado, poligono_geografico)
SELECT v.nombre_region, v.municipio, v.estado, ST_GeomFromText(v.wkt, 4326)
FROM (VALUES
    (
        'Laguna de Tamiahua',
        'Tamiahua',
        'Veracruz',
        'POLYGON((-97.5200 21.2500, -97.4200 21.2500, -97.4200 21.4500, -97.5200 21.4500, -97.5200 21.2500))'
    ),
    (
        'Costa y Barra de Tuxpan',
        'Tuxpan',
        'Veracruz',
        'POLYGON((-97.4200 20.9000, -97.2800 20.9000, -97.2800 21.0200, -97.4200 21.0200, -97.4200 20.9000))'
    ),
    (
        'Sistema Lagunar Mandinga - Antón Lizardo',
        'Alvarado',
        'Veracruz',
        'POLYGON((-96.1200 19.0100, -95.9500 19.0100, -95.9500 19.1200, -96.1200 19.1200, -96.1200 19.0100))'
    ),
    (
        'Sistema Lagunar de Alvarado',
        'Alvarado',
        'Veracruz',
        'POLYGON((-95.8800 18.7200, -95.7000 18.7200, -95.7000 18.8500, -95.8800 18.8500, -95.8800 18.7200))'
    ),
    (
        'Laguna de Sontecomapan y Costa de Los Tuxtlas',
        'Catemaco',
        'Veracruz',
        'POLYGON((-95.0800 18.4800, -94.9600 18.4800, -94.9600 18.5800, -95.0800 18.5800, -95.0800 18.4800))'
    )
) AS v(nombre_region, municipio, estado, wkt)
WHERE NOT EXISTS (
    SELECT 1 FROM region r
    WHERE r.nombre_region = v.nombre_region
      AND r.estado = v.estado
);


-- Catálogo de prodcutos pesqueros de veracruz
WITH cat_pesca AS (
    SELECT id_categoria
    FROM categoria_producto
    WHERE nombre_categoria = 'Pesca y Acuacultura'
    LIMIT 1
)
INSERT INTO producto (
    id_categoria,
    nombre_producto,
    producto_base,
    unidad_medida,
    vida_util_horas,
    activo
)
SELECT
    cp.id_categoria,
    v.nombre_producto,
    v.producto_base,
    v.unidad_medida::unidad_medida_enum,
    v.vida_util_horas,
    TRUE
FROM cat_pesca cp
CROSS JOIN (VALUES
    ('Jaiba azul entera fresca',      'Jaiba azul',      'kg',   36),
    ('Pulpa de jaiba azul',           'Jaiba azul',      'kg',   24),
    ('Robalo blanco entero',          'Robalo',          'kg',   48),
    ('Huachinango del Golfo entero',  'Huachinango',     'kg',   48),
    ('Sierra del Golfo entera',       'Sierra',          'kg',   36),
    ('Camarón blanco con cabeza',     'Camarón blanco',  'kg',   36),
    ('Ostión en concha (Arpilla)',    'Ostión',          'caja', 72),
    ('Mojarra tilapia fresca',        'Mojarra tilapia', 'kg',   48),
    ('Pulpo veracruzano fresco',      'Pulpo',           'kg',   48),
    ('Acamaya de río fresca',         'Acamaya',         'kg',   24)
) AS v(nombre_producto, producto_base, unidad_medida, vida_util_horas)
WHERE NOT EXISTS (
    SELECT 1 FROM producto p WHERE p.nombre_producto = v.nombre_producto
);