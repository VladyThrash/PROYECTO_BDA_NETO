# NETO → NETO Elimina Tarifas Oportunistas

## ¿Qué es NETO?

**NETO** (*NETO Elimina Tarifas Oportunistas*) es un **Sistema de Información de Mercados (SIM) en tiempo real** diseñado para que pequeños y medianos productores agrícolas y pesqueros conozcan el valor justo de sus mercancías perecederas según su región y contexto.

En el sector primario, la falta de referencias locales permite que los intermediarios impongan precios artificialmente bajos aprovechando la urgencia por vender productos frescos. **NETO** combate esa asimetría de información mediante tres pilares:

* **Estimación contextual en tiempo real (Machine Learning):** Calcula precios de referencia, rangos de negociación y tendencias (alza, baja o estable) a partir de la oferta registrada, los precios reales al cierre de venta (*revealed prices*), la estacionalidad y el clima local.
* **Red de confianza y validación (Neo4j):** Pondera la confiabilidad de cada reporte anclando la reputación en sociedades cooperativas verificadas y aplicando controles estadísticos para neutralizar intentos coordinados de manipulación de precios.
* **Contexto espacial y presentación accesible (PostgreSQL / PostGIS):** Agrupa la actividad por microrregiones productivas y traduce los modelos analíticos en indicadores visuales simples para que cualquier campesino o pescador pueda consultar el estado del mercado en campo o puerto.

## Arquitectura

Sistema con arquitectura de **persistencia políglota** que combina **PostgreSQL** (datos relacionales y transaccionales) y **Neo4j** (relaciones y análisis de grafos), gestionados mediante **Spring Data Repositories** y expuestos a través de una **API REST en Spring Boot**. El servidor backend aloja directamente la **interfaz Web** y atiende las peticiones de la aplicación móvil **Android**.

## Estructura del Repositorio

```text
.
├── data/
|   ├── main.py            # Orquestador ETL desacoplado para la población de la capa de persistencia (sinteticos e historicos) 
│   ├── extractors/        # Scripts generadores de datos sintéticos mediante semillas y de carga mediante .csv
│   └── loaders/           # Cargadores de datos a la capa de persistancia mediante los drivers de Postgres y Neo4j
├── doc/                   # Documento técnico (PDF), diccionario de datos y diagramas
├── scripts/
│   ├── neo4j/             # Restricciones, índices y consultas Cypher (.cypher)
│   ├── ml/                # Scripts manejadores microservicio de estimacion cuantílica de precios con FastAPI y Sklearn
│   └── postgres/          # Esquemas DDL, vistas y consultas avanzadas (.sql)
├── src/
│   ├── android/           # Proyecto cliente móvil en Android Studio
│   └── backend/           # Proyecto Spring Boot (API REST, Repositorios e Interfaz Web)
├── .env.example           # Plantilla de variables de entorno
├── .gitignore             # Exclusiones de secretos, compilados y datasets pesados
├── docker-compose.yml     # Orquestación de servicios de base de datos y API
└── README.md              # El archivo que se está leyendo en este momento
```

---

## Requisitos Previos y Dependencias

* **Sistema Operativo:** Linux (probado en Ubuntu) o entorno compatible con contenedores.
* **Contenedores:** Docker Engine y Docker Compose v2 (`docker compose`).
* **Backend y Web:** JDK 17 o superior, Maven o Gradle (incluido vía wrapper).
* **Cliente Móvil:** Android Studio (SDK de Android, Kotlin/Java).
* **Scripts y Generadores:** Python 3.10+ (opcional, para ejecutar pipelines o generación de datos sintéticos).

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
   * `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_PORT`
   * `NEO4J_AUTH` (formato `neo4j/contraseña_segura`), `NEO4J_HTTP_PORT`, `NEO4J_BOLT_PORT`
   * `API_PORT`, `SPRING_PROFILES_ACTIVE`

---

## Despliegue y Ciclo de Vida del Sistema (Docker Compose)

Toda la infraestructura del servidor (**PostgreSQL**, **Neo4j**, **API REST** e **Interfaz Web**) se gestiona de forma unificada desde la raíz del repositorio:

* **Levantar todo el ecosistema (primera vez o tras cambios en el código):**
  ```bash
  docker compose up -d --build
  ```
  *(Construye el backend en Spring Boot, levanta ambos motores de base de datos, inicializa los esquemas y expone la aplicación).*

* **Pausar todos los servicios (libera RAM/CPU conservando el estado):**
  ```bash
  docker compose stop
  ```

* **Reanudar todos los servicios detenidos:**
  ```bash
  docker compose start
  ```

* **Detener y eliminar contenedores (conservando los volúmenes de datos):**
  ```bash
  docker compose down
  ```

### Servicios disponibles tras el arranque

* **Interfaz Web:** `http://localhost:8080/`
* **API REST:** `http://localhost:8080/api/...`
* **Neo4j Browser (administración de grafos):** `http://localhost:7474/`

#### Endpoints principales

| Método | Ruta | Descripción | Motor consultado |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/recurso` | Lista registros principales | PostgreSQL |
| `GET` | `/api/v1/recurso/{id}/relaciones` | Obtiene nodos y relaciones asociadas | Neo4j |
| `POST` | `/api/v1/recurso` | Registra entidad y sincroniza grafo | PostgreSQL + Neo4j |

*(Actualizar esta tabla conforme se definan los recursos y controladores REST).*
*Esta tabla es de ejemplo, no se en que me estoy metiendo :)*

## Cliente Móvil (Android)

1. Abre la carpeta `src/android/` en **Android Studio**.
2. Configura la URL base del servidor según el entorno de prueba:
   * **Emulador Android (en el mismo equipo Linux):** `http://10.0.2.2:8080/`
   * **Dispositivo físico (en la misma red Wi-Fi/LAN):** `http://<IP_LOCAL_LINUX>:8080/` *(asegúrate de permitir el puerto `8080` en el firewall local)*.
3. Sincroniza Gradle y ejecuta la aplicación en el emulador o dispositivo conectado.

---

## Documentación Técnica

Los entregables de diseño y modelado se encuentran en el directorio `doc/`:

* **Documento técnico final:** `doc/documento_final.pdf`
* **Diccionario de datos:** `doc/diccionario_datos.pdf`
* **Diagramas:** Arquitectura del sistema, Modelo Entidad-Relación (PostgreSQL) y Modelo de Grafo (Neo4j).

---