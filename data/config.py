# Carga centralizada de configuración desde el archivo .env en la raíz del
# repositorio y fábricas de conexión para PostgreSQL (psycopg 3) y Neo4j (Bolt).


from dataclasses import dataclass
import os
from pathlib import Path

from dotenv import load_dotenv
from neo4j import Driver, GraphDatabase
import psycopg


# Rutas base del repositorio (data/config.py -> raíz del proyecto)
DATA_DIR = Path(__file__).resolve().parent
REPO_ROOT = DATA_DIR.parent
ENV_PATH = REPO_ROOT / ".env"
NEO4J_SCRIPTS_DIR = REPO_ROOT / "scripts" / "neo4j"

# Cargar variables desde la raíz del proyecto sin sobrescribir entorno activo
load_dotenv(dotenv_path=ENV_PATH, override=False)


def _require_env(var_name: str) -> str:
    # Obtiene una variable obligatoria o detiene la ejecución con mensaje claro.
    value = os.getenv(var_name)
    if not value:
        raise EnvironmentError(
            f"Falta la variable obligatoria '{var_name}'. "
            f"Verifica tu archivo .env en: {ENV_PATH}"
        )
    return value


@dataclass(frozen=True)
class Settings:
    # PostgreSQL / PostGIS
    pg_host: str
    pg_port: int
    pg_db: str
    pg_user: str
    pg_password: str

    # Neo4j (Bolt)
    neo4j_host: str
    neo4j_bolt_port: int
    neo4j_user: str
    neo4j_password: str

    @property
    def neo4j_uri(self) -> str:
        return f"bolt://{self.neo4j_host}:{self.neo4j_bolt_port}"


def load_settings() -> Settings:
    return Settings(
        pg_host=os.getenv("POSTGRES_HOST", "localhost"),
        pg_port=int(os.getenv("POSTGRES_PORT", "5432")),
        pg_db=_require_env("POSTGRES_DB"),
        pg_user=_require_env("POSTGRES_USER"),
        pg_password=_require_env("POSTGRES_PASSWORD"),
        neo4j_host=os.getenv("NEO4J_HOST", "localhost"),
        neo4j_bolt_port=int(os.getenv("NEO4J_BOLT_PORT", "7687")),
        neo4j_user=_require_env("NEO4J_USER"),
        neo4j_password=_require_env("NEO4J_PASSWORD"),
    )


settings = load_settings()


def get_pg_connection(autocommit: bool = False) -> psycopg.Connection:
    #Abre una conexión transaccional hacia PostgreSQL.
    return psycopg.connect(
        host=settings.pg_host,
        port=settings.pg_port,
        dbname=settings.pg_db,
        user=settings.pg_user,
        password=settings.pg_password,
        autocommit=autocommit,
    )


def get_neo4j_driver() -> Driver:
    # Crea y verifica un driver Bolt hacia el contenedor de Neo4j.
    driver = GraphDatabase.driver(
        settings.neo4j_uri,
        auth=(settings.neo4j_user, settings.neo4j_password),
    )
    driver.verify_connectivity()
    return driver