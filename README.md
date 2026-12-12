# NETO → NETO Elimina Tarifas Oportunistas

## ¿Qué es NETO?

**NETO** (*NETO Elimina Tarifas Oportunistas*) es un **Sistema de Información de Mercados (SIM) en tiempo real** diseñado para que pequeños y medianos productores agrícolas y pesqueros conozcan el valor justo de sus mercancías perecederas según su región y contexto.

En el sector primario, la falta de referencias locales permite que los intermediarios impongan precios artificialmente bajos aprovechando la urgencia por vender productos frescos. **NETO** combate esa asimetría de información mediante tres pilares:

- **Estimación contextual en tiempo real (Machine Learning):** Calcula precios de referencia, rangos de negociación y tendencias (alza, baja o estable) a partir de la oferta registrada, los precios reales al cierre de venta (*revealed prices*), la estacionalidad y el clima local.
- **Red de confianza y validación (Neo4j):** Pondera la confiabilidad de cada reporte anclando la reputación en sociedades cooperativas verificadas y aplicando controles estadísticos para neutralizar intentos coordinados de manipulación de precios.
- **Contexto espacial y presentación accesible (PostgreSQL / PostGIS):** Agrupa la actividad por microrregiones productivas y traduce los modelos analíticos en indicadores visuales simples para que cualquier campesino o pescador pueda consultar el estado del mercado en campo o puerto.

## Arquitectura

Sistema con arquitectura de **persistencia políglota** que combina **PostgreSQL / PostGIS** (datos relacionales, tipos compuestos, triggers de validación y consultas espaciales), **Neo4j** (red de confianza y cálculo de TrustRank con GDS) y un **microservicio de Machine Learning** en **FastAPI / Scikit-learn** (regresión cuantílica), integrados mediante **Spring Boot 3.4 (Java 21)** con seguridad stateless **JWT** (`SYS_ADMIN`, `COOP_ADMIN`, `PRODUCER`). El servidor backend atiende las peticiones de la **interfaz Web** y de la aplicación móvil **Android**.

## Estructura del Repositorio

```text
.
├── data/
│   ├── main.py                # Orquestador ETL desacoplado para la población de la capa de persistencia (sintéticos e históricos)
│   ├── extractors/            # Scripts generadores de datos sintéticos mediante semillas y de carga mediante .csv
│   └── loaders/               # Cargadores de datos a la capa de persistencia mediante los drivers de Postgres y Neo4j
├── doc/                       # Documento técnico (PDF), diccionario de datos y diagramas
├── scripts/
│   ├── neo4j/                 # Restricciones, índices y consultas Cypher (.cypher)
│   ├── ml/                    # Microservicio de estimación cuantílica de precios con FastAPI y Scikit-learn
│   └── postgres/              # Esquemas DDL, tipos compuestos, triggers, vistas y consultas avanzadas (.sql)
├── src/
│   ├── android/               # Proyecto cliente móvil en Android Studio
│   └── backend/               # Proyecto Spring Boot 3.4 (API REST políglota y seguridad JWT)
│       ├── Dockerfile
│       ├── pom.xml
│       └── src/main/
│           ├── java/mx/uv/neto/
│           │   ├── NetoApplication.java
│           │   ├── config/        # RestClientConfig, SecurityConfig
│           │   ├── controller/    # SistemaController, AuthController, CatalogoController, MercadoController, GobernanzaController
│           │   ├── dto/           # AuthDtos, MercadoDtos, GobernanzaDtos
│           │   ├── exception/     # GlobalExceptionHandler (traducción de triggers PL/pgSQL)
│           │   ├── security/      # JwtAuthenticationFilter, JwtService, UsuarioPrincipal
│           │   └── service/       # AuthService, MercadoService, GobernanzaService
│           └── resources/
|               ├── static/        # Archivos HTML-CSS-JS para el manejo de la interfaz Web
│               └── application.yml
├── .env.example               # Plantilla de variables de entorno
├── .gitignore                 # Exclusiones de secretos, compilados y datasets pesados
├── docker-compose.yml         # Orquestación de servicios de base de datos, ML y API
└── README.md                  # El archivo que se está leyendo en este momento
```

---

## Requisitos Previos y Dependencias

- **Sistema Operativo:** Linux (probado en Ubuntu) o entorno compatible con contenedores.
- **Contenedores:** Docker Engine y Docker Compose v2 (`docker compose`).
- **Backend y Web:** JDK 21 y Maven 3.9+ (o compilación directa vía Docker).
- **Cliente Móvil:** Android Studio (SDK de Android, Kotlin/Java).
- **Scripts y Generadores:** Python 3.10+ (opcional, para ejecutar pipelines o generación de datos sintéticos).

---

## Clonación y Configuración del Entorno

1. **Clonar el repositorio:**
   ```bash
   git clone https://github.com/VladyThrash/PROYECTO_BDA_NETO.git
   cd PROYECTO_BDA_NETO
   ```

2. **Configurar variables de entorno:**
   Crea tu archivo `.env` local a partir de la plantilla versionada y asigna tus credenciales:
   ```bash
   cp .env.example .env
   ```
   Variables principales a definir en `.env`:
   - `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_PORT`
   - `NEO4J_AUTH` (formato `neo4j/contraseña_segura`), `NEO4J_HTTP_PORT`, `NEO4J_BOLT_PORT`
   - `API_PORT`, `JWT_SECRET`, `ML_SERVICE_URL`

---

## Despliegue y Ciclo de Vida del Sistema (Docker Compose)

Toda la infraestructura del servidor (**PostgreSQL / PostGIS**, **Neo4j**, **Microservicio ML** y **API REST**) se gestiona de forma unificada desde la raíz del repositorio:

- **Levantar todo el ecosistema (primera vez o tras cambios en el código):**
  ```bash
  docker compose up -d --build
  ```
  *(Construye el backend en Spring Boot y el servicio ML, levanta ambos motores de base de datos, inicializa los esquemas y expone la aplicación).*

- **Pausar todos los servicios (libera RAM/CPU conservando el estado):**
  ```bash
  docker compose stop
  ```

- **Reanudar todos los servicios detenidos:**
  ```bash
  docker compose start
  ```

- **Detener y eliminar contenedores (conservando los volúmenes de datos):**
  ```bash
  docker compose down
  ```

### Servicios disponibles tras el arranque

- **API REST:** `http://localhost:8080/api/...`
- **Microservicio ML (FastAPI):** `http://localhost:8000/health`
- **Neo4j Browser (administración de grafos):** `http://localhost:7474/`

#### Endpoints principales

| Método | Ruta | Acceso | Descripción | Motor consultado |
| :--- | :--- | :--- | :--- | :--- |
| `GET` | `/api/sistema/salud-poliglota` | Público | Verifica conectividad y estado de los tres motores | PostgreSQL + Neo4j + ML |
| `POST` | `/api/auth/registro` | Público | Registra productor (`nombre_completo_type`), crea nodo en grafo y emite JWT | PostgreSQL + Neo4j |
| `POST` | `/api/auth/login` | Público | Autentica credenciales y devuelve token JWT con roles efectivos | PostgreSQL |
| `GET` | `/api/auth/me` | JWT | Obtiene perfil, roles y `trust_score` del usuario autenticado | PostgreSQL |
| `GET` | `/api/catalogos/productos` | Público | Lista productos activos, categoría y unidad de medida | PostgreSQL |
| `GET` | `/api/catalogos/regiones` | Público | Lista microrregiones y coordenadas de su centroide | PostgreSQL |
| `GET` | `/api/ofertas/resumen` | Público | Consulta precios promedio `(P25, P50, P75)`, volumen y tendencia agregados por producto y región | PostgreSQL |
| `GET` | `/api/ofertas` | `SYS_ADMIN` | Auditoría detallada de lotes activos con filtros de producto, región, confianza y radio PostGIS (`lat`, `lon`, `radioKm`) | PostgreSQL / PostGIS |
| `POST` | `/api/lotes` | `PRODUCER` | Publica un lote nuevo y calcula su banda cuantílica `(p25, p50, p75)` | PostgreSQL + ML |
| `GET` | `/api/lotes/mios` | `PRODUCER` | Lista los lotes publicados por el productor y su última estimación | PostgreSQL |
| `POST` | `/api/reportes` | `PRODUCER` | Registra cierre de venta; triggers SQL clasifican (`aprobado`, `sombra`, `cuarentena`) y descuentan inventario | PostgreSQL |
| `GET` | `/api/productor/perfil` | `PRODUCER` | Consulta ficha general del productor, condición de afiliación y productos autorizados | PostgreSQL |
| `POST` | `/api/productores/productos` | `PRODUCER` | Habilita un producto en el perfil productivo y sincroniza relación `(:Productor)-[:PRODUCE]->(:Producto)` | PostgreSQL + Neo4j |
| `GET` | `/api/productores/productos` | `PRODUCER` | Lista productos autorizados del productor, incluyendo especialidades heredadas de su cooperativa | PostgreSQL |
| `GET` | `/api/cooperativas` | Público | Lista cooperativas verificadas y conteo de miembros activos | PostgreSQL |
| `POST` | `/api/cooperativas/membresias` | `PRODUCER` | Solicita afiliación a una cooperativa | PostgreSQL |
| `GET` | `/api/cooperativas/membresias/pendientes` | `COOP_ADMIN` | Lista solicitudes de ingreso pendientes de la cooperativa administrada | PostgreSQL |
| `PATCH` | `/api/cooperativas/membresias/{id}` | `COOP_ADMIN` | Aprueba o rechaza membresía, hereda especialidades y proyecta `(:Productor)-[:AFILIADO_A]->(:Cooperativa)` | PostgreSQL + Neo4j |
| `GET` | `/api/cooperativas/miembros` | `COOP_ADMIN` | Lista el padrón de miembros verificados de la cooperativa administrada | PostgreSQL |
| `DELETE` | `/api/cooperativas/membresias/{id}` | `COOP_ADMIN` | Desafilia a un miembro de la cooperativa y actualiza su estado y grafo | PostgreSQL + Neo4j |
| `POST` | `/api/cooperativas/avales` | `PRODUCER` | Registra aval comunitario `(:Productor)-[:AVALADO_POR]->(:Productor)` | PostgreSQL + Neo4j |
| `GET` | `/api/admin/cooperativas` | `SYS_ADMIN` | Lista cooperativas pendientes y verificadas junto con su `COOP_ADMIN` designado | PostgreSQL |
| `PATCH` | `/api/admin/cooperativas/{id}/validar` | `SYS_ADMIN` | Valida o rechaza una cooperativa y asigna el rol `COOP_ADMIN` al directivo | PostgreSQL + Neo4j |
| `GET` | `/api/admin/reportes/cuarentena` | `SYS_ADMIN` | Lista reportes retenidos en cuarentena para auditoría | PostgreSQL |
| `PATCH` | `/api/admin/reportes/{id}` | `SYS_ADMIN` | Dictamina un reporte en cuarentena (`aprobado` o `sombra`) | PostgreSQL |
| `POST` | `/api/admin/trust-scores/recalcular` | `SYS_ADMIN` | Ejecuta PageRank sembrado en `:Cooperativa` (GDS) y sincroniza `trust_score` | Neo4j GDS + PostgreSQL |

## Cliente Móvil (Android)

La aplicación incorpora resolución dinámica de host en tiempo de ejecución, por lo que no es necesario editar archivos de Gradle ni recompilar el APK al cambiar de red o entorno de prueba.

1. **Compilar o ejecutar la aplicación:**
   - Abre la carpeta `src/android/` en **Android Studio** y sincroniza Gradle.
   - Ejecuta el proyecto en un emulador o genera el instalador desde **Build > Build App Bundle(s) / APK(s) > Build APK(s)** (`app/build/outputs/apk/debug/app-debug.apk`) para instalarlo en un dispositivo físico.

2. **Obtener la dirección del servidor (Host Linux):**
   - **Dispositivo físico (Zona Wi-Fi / LAN):** Conecta el equipo anfitrión y el teléfono a la misma red Wi-Fi o Hotspot móvil, verifica que el puerto `8080` esté permitido en el firewall local y consulta la IPv4 asignada a tu interfaz inalámbrica (`wlp...` / `wlan...`) con:
     ```bash
     ip -4 -br a
     ```
   - **Emulador Android (mismo equipo):** Utiliza `10.0.2.2:8080` (o `localhost:8080` ejecutando `adb reverse tcp:8080 tcp:8080`).

3. **Registrar la IP dentro de la app:**
   - Abre **NETO** y pulsa **Entrar** en la barra superior.
   - En el campo **Dirección del servidor (IP:Puerto)**, ingresa `<IP_LOCAL_LINUX>:8080` (por ejemplo, `192.168.43.50:8080`) y toca **Guardar** (o inicia sesión directamente con una cuenta `ROLE_PRODUCER`).

---

## Documentación Técnica

Los entregables de diseño y modelado se encuentran en el directorio `doc/`:

- **Documento técnico final:** `doc/BDA_Documento_Final.pdf`
- **Diccionario de datos:** `doc/NETO_Diccionario_Datos.pdf`
- **Arquitectura general:** `doc/NETO_ARQUITECTURA_GENERAL.jpeg`  
- **Modelo entidad-relación:** `NETO_ER-OO.png` 
- **Flujo políglota:** `NETO_FLUJO_POLIGLOTA.png` 
- **Topologia modelo del grafo:** `NETO_TOPOLOGIA_GRAFO.png` 
