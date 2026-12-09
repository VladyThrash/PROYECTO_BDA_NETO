# Generador de datos sintéticos realistas para las pesquerías de Veracruz.
# Produce actores, cooperativas, series meteorológicas con eventos de "Norte",
# lotes, estimaciones de mercado y cierres de venta respetando todas las
# invariantes temporales y de dominio definidas en b_reglas.sql.    
# (By brujo hechicero mágico :0)

from datetime import datetime, timedelta, timezone
from typing import Any
from zoneinfo import ZoneInfo
from faker import Faker
import numpy as np
import bcrypt


TZ_MEXICO = ZoneInfo("America/Mexico_City")

# Precios base de referencia en MXN (por kg o caja según catálogo semilla)
PRECIOS_REFERENCIA_MXN: dict[str, float] = {
    "Jaiba azul entera fresca": 82.0,
    "Pulpa de jaiba azul": 310.0,
    "Robalo blanco entero": 195.0,
    "Huachinango del Golfo entero": 225.0,
    "Sierra del Golfo entera": 90.0,
    "Camarón blanco con cabeza": 185.0,
    "Ostión en concha (Arpilla)": 340.0,
    "Mojarra tilapia fresca": 78.0,
    "Pulpo veracruzano fresco": 170.0,
    "Acamaya de río fresca": 390.0,
}

# Nombres realistas de Sociedades Cooperativas de Producción Pesquera (SCPP)
COOPERATIVAS_VERACRUZ: list[dict[str, str]] = [
    {
        "nombre": "SCPP Pescadores de la Laguna de Tamiahua",
        "codigo": "RNPA-3001-TAM-2021",
        "rfc": "SPT210412VER",
    },
    {
        "nombre": "SCPP Barra de Tuxpan y Arrecifes del Norte",
        "codigo": "RNPA-3002-TUX-2020",
        "rfc": "SBT200819VER",
    },
    {
        "nombre": "SCPP Ostioneros y Jaiberos de Mandinga",
        "codigo": "RNPA-3003-MAN-2019",
        "rfc": "SOJ190225VER",
    },
    {
        "nombre": "SCPP Ribereños del Sistema Lagunar de Alvarado",
        "codigo": "RNPA-3004-ALV-2022",
        "rfc": "SRS220610VER",
    },
    {
        "nombre": "SCPP Costa de Los Tuxtlas y Sontecomapan",
        "codigo": "RNPA-3005-CAT-2021",
        "rfc": "SCL211103VER",
    },
]

def generar_hash_bcrypt(clave_plana: str = "NetoPesca2026!") -> str:
    salt = bcrypt.gensalt(rounds=10)
    return bcrypt.hashpw(clave_plana.encode("utf-8"), salt).decode("utf-8")

# Se calcula una sola vez (~70 ms) y Spring Security lo valida de forma nativa ($2b$10$...)
HASH_PRUEBA = generar_hash_bcrypt("NetoPesca2026!")


class GeneradorSinteticoVeracruz:
    def __init__(self, seed: int = 42) -> None:
        self.rng = np.random.default_rng(seed)
        self.faker = Faker("es_MX")
        self.faker.seed_instance(seed)

    # Planificación de actores y cooperativas
    def preparar_actores_y_cooperativas(
        self,
        productos: list[dict[str, Any]],
        n_productores: int = 30,
        n_cooperativas: int = 4,
        proporcion_afiliados: float = 0.70,
    ) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
        # Diseña los productores y planes de cooperativas asegurando que:
        # - Ningún productor pertenezca a más de una cooperativa activa.
        # - Todo productor afiliado tenga en su perfil productivo las especies
        #   de especialidad de su cooperativa (cumpliendo trg_lote_validar_insercion).
        
        if n_productores < n_cooperativas * 2:
            raise ValueError("Se requieren al menos 2 productores por cooperativa.")

        n_coops = min(n_cooperativas, len(COOPERATIVAS_VERACRUZ))
        ids_productos = [int(p["id_producto"]) for p in productos]

        # Definir especialidades por cooperativa (3 a 5 especies cada una)
        planes_coop: list[dict[str, Any]] = []
        for idx in range(n_coops):
            meta = COOPERATIVAS_VERACRUZ[idx]
            n_esp = int(self.rng.integers(3, min(6, len(ids_productos) + 1)))
            especialidades = sorted(
                int(x) for x in self.rng.choice(ids_productos, size=n_esp, replace=False)
            )
            planes_coop.append(
                {
                    "codigo_registro_oficial": meta["codigo"],
                    "nombre_cooperativa": meta["nombre"],
                    "rfc": meta["rfc"],
                    "especialidades": especialidades,
                    "indices_miembros": [],
                }
            )

        # Repartir índices de productores entre cooperativas e independientes
        indices_todos = list(range(n_productores))
        self.rng.shuffle(indices_todos)

        n_afiliados = max(n_coops * 2, int(round(n_productores * proporcion_afiliados)))
        n_afiliados = min(n_afiliados, n_productores)

        idx_coop_por_productor: dict[int, int] = {}
        for pos, idx_prod in enumerate(indices_todos[:n_afiliados]):
            coop_idx = pos % n_coops
            planes_coop[coop_idx]["indices_miembros"].append(idx_prod)
            idx_coop_por_productor[idx_prod] = coop_idx

        # Construir payload de productores
        productores: list[dict[str, Any]] = []
        for i in range(n_productores):
            nombre = self.faker.first_name()
            ap_pat = self.faker.last_name()
            ap_mat = self.faker.last_name()
            correo = f"pescador.{i + 1:03d}.{ap_pat.lower().replace(' ', '')}@neto-ver.mx"
            telefono = f"229{int(self.rng.integers(1000000, 9999999))}"

            if i in idx_coop_por_productor:
                esp_coop = planes_coop[idx_coop_por_productor[i]]["especialidades"]
                # Toma 2 a 4 especies de su cooperativa
                k = min(len(esp_coop), int(self.rng.integers(2, 5)))
                prods_asignados = sorted(
                    int(x) for x in self.rng.choice(esp_coop, size=k, replace=False)
                )
            else:
                # Productor independiente: 2 a 4 especies libres del catálogo
                k = min(len(ids_productos), int(self.rng.integers(2, 5)))
                prods_asignados = sorted(
                    int(x) for x in self.rng.choice(ids_productos, size=k, replace=False)
                )

            perfil_productos = [
                {
                    "id_producto": pid,
                    "capacidad_maxima_jornada": round(float(self.rng.uniform(80.0, 450.0)), 2),
                }
                for pid in prods_asignados
            ]

            productores.append(
                {
                    "nombre": nombre,
                    "apellido_paterno": ap_pat,
                    "apellido_materno": ap_mat,
                    "correo_electronico": correo,
                    "telefono": telefono,
                    "contrasena_hash": HASH_PRUEBA,
                    "activar_cuenta": True,
                    "productos": perfil_productos,
                    "_coop_idx": idx_coop_por_productor.get(i),
                }
            )

        return productores, planes_coop

    @staticmethod
    def vincular_ids_cooperativas(
        productores_registrados: list[dict[str, Any]],
        planes_coop: list[dict[str, Any]],
    ) -> list[dict[str, Any]]:
        # Asigna id_fundador y miembros_ids reales una vez que PostgreSQL generó
        # los id_usuario mediante sp_registrar_productor.
        
        cooperativas_listas: list[dict[str, Any]] = []
        for plan in planes_coop:
            miembros_ids = [
                int(productores_registrados[idx]["id_usuario"])
                for idx in plan["indices_miembros"]
            ]
            if not miembros_ids:
                continue

            cooperativas_listas.append(
                {
                    "codigo_registro_oficial": plan["codigo_registro_oficial"],
                    "nombre_cooperativa": plan["nombre_cooperativa"],
                    "rfc": plan["rfc"],
                    "id_fundador": miembros_ids[0],
                    "especialidades": plan["especialidades"],
                    "miembros_ids": miembros_ids,
                }
            )
        return cooperativas_listas

    # Series climáticas de veracruz (Con eventos de "Norte")
    def generar_contexto_climatico(
        self,
        regiones: list[dict[str, Any]],
        dias_historial: int = 30,
    ) -> tuple[list[dict[str, Any]], dict[tuple[int, str], bool]]:
        # Genera lecturas meteorológicas cada 6 horas por región.
        # Simula episodios de 'Norte' (viento > 45 km/h y alerta_meteorologica=True)
        # que encarecen la captura en los días afectados.
        
        ahora = datetime.now(TZ_MEXICO).replace(minute=0, second=0, microsecond=0)
        inicio = ahora - timedelta(days=dias_historial)

        registros: list[dict[str, Any]] = []
        mapa_alertas: dict[tuple[int, str], bool] = {}

        # Generar ventanas aleatorias de evento de Norte (2 a 3 episodios en el periodo)
        dias_norte: set[int] = set()
        for _ in range(max(1, dias_historial // 10)):
            dia_inicio = int(self.rng.integers(2, max(3, dias_historial - 3)))
            dias_norte.update({dia_inicio, dia_inicio + 1})

        for reg in regiones:
            id_region = int(reg["id_region"])
            # Ligero gradiente térmico norte-sur según latitud
            lat = float(reg.get("latitud") or 19.5)
            offset_lat = (20.0 - lat) * 0.6

            cursor = inicio
            while cursor <= ahora:
                dia_rel = (cursor - inicio).days
                es_norte = dia_rel in dias_norte

                if es_norte:
                    temp = round(float(self.rng.normal(21.5 + offset_lat, 1.5)), 2)
                    precip = round(float(self.rng.exponential(14.0)), 2)
                    viento = round(float(self.rng.uniform(46.0, 74.0)), 2)
                    alerta = viento >= 48.0
                else:
                    temp = round(float(self.rng.normal(28.5 + offset_lat, 2.2)), 2)
                    precip = round(float(max(0.0, self.rng.normal(1.2, 2.5))), 2)
                    viento = round(float(self.rng.uniform(10.0, 28.0)), 2)
                    alerta = False

                registros.append(
                    {
                        "id_region": id_region,
                        "fecha_hora_registro": cursor,
                        "temperatura_celsius": temp,
                        "precipitacion_mm": precip,
                        "velocidad_viento": viento,
                        "alerta_meteorologica": alerta,
                    }
                )

                clave_dia = (id_region, cursor.strftime("%Y-%m-%d"))
                mapa_alertas[clave_dia] = mapa_alertas.get(clave_dia, False) or alerta
                cursor += timedelta(hours=6)

        return registros, mapa_alertas

    # Lotes, estimaciones y reportes de cierre
    def generar_lotes_y_reportes(
        self,
        productores_registrados: list[dict[str, Any]],
        cooperativas_creadas: list[dict[str, Any]],
        regiones: list[dict[str, Any]],
        productos: list[dict[str, Any]],
        mapa_alertas: dict[tuple[int, str], bool],
        dias_historial: int = 30,
        lotes_por_productor: int = 8,
    ) -> list[dict[str, Any]]:
        # Genera el historial transaccional en orden causal estricto:
        # - 85% de lotes históricos con cierres (mezclando ventas normales,
        #   casos cold-start sin estimación y anomalías para probar cuarentena).
        # - 15% de lotes recientes activos (disponibles en el marketplace).
        
        ahora = datetime.now(TZ_MEXICO)
        catalogo_prod = {int(p["id_producto"]): p for p in productos}
        ids_regiones = [int(r["id_region"]) for r in regiones]

        # Mapa rápido: id_usuario -> especialidades permitidas si está afiliado
        esp_por_usuario: dict[int, set[int]] = {}
        for coop in cooperativas_creadas:
            esp_set = {int(x) for x in coop["especialidades"]}
            for uid in coop["miembros_ids"]:
                esp_por_usuario[int(uid)] = esp_set

        lotes_salida: list[dict[str, Any]] = []

        for prod in productores_registrados:
            id_usuario = int(prod["id_usuario"])
            esp_permitidas = esp_por_usuario.get(id_usuario)

            # Filtrar productos válidos del productor
            candidatos = [
                item
                for item in prod["productos"]
                if esp_permitidas is None or int(item["id_producto"]) in esp_permitidas
            ]
            if not candidatos:
                continue

            # Asignar una región base principal por productor (80% local, 20% vecina)
            region_principal = int(self.rng.choice(ids_regiones))

            for idx_lote in range(lotes_por_productor):
                item_prod = candidatos[int(self.rng.integers(0, len(candidatos)))]
                id_producto = int(item_prod["id_producto"])
                cap_max = float(item_prod["capacidad_maxima_jornada"])
                info_prod = catalogo_prod[id_producto]
                vida_util = int(info_prod["vida_util_horas"] or 36)

                id_region = (
                    region_principal
                    if self.rng.random() < 0.80
                    else int(self.rng.choice(ids_regiones))
                )

                # Último 15% de lotes se publican hoy para quedar activos en marketplace
                es_lote_reciente = idx_lote >= int(lotes_por_productor * 0.85)
                if es_lote_reciente:
                    horas_atras = float(self.rng.uniform(1.0, min(6.0, vida_util * 0.25)))
                else:
                    horas_atras = float(
                        self.rng.uniform(vida_util + 4.0, dias_historial * 24.0)
                    )

                fecha_cosecha = ahora - timedelta(hours=horas_atras)
                demora_pub = float(self.rng.uniform(0.5, min(3.0, vida_util * 0.12)))
                fecha_pub = fecha_cosecha + timedelta(hours=demora_pub)

                # Cantidad inicial estrictamente <= capacidad_maxima_jornada
                cantidad_inicial = round(
                    float(self.rng.uniform(max(10.0, cap_max * 0.20), cap_max * 0.95)),
                    2,
                )

                # Precio base afectado por clima (alerta de Norte sube precio ~18%)
                precio_base = PRECIOS_REFERENCIA_MXN.get(info_prod["nombre_producto"], 120.0)
                hay_alerta = mapa_alertas.get(
                    (id_region, fecha_pub.strftime("%Y-%m-%d")), False
                )
                factor_clima = 1.18 if hay_alerta else 1.0
                ruido_mercado = float(self.rng.normal(1.0, 0.05))
                p50 = round(precio_base * factor_clima * ruido_mercado, 2)
                p25 = round(p50 * 0.90, 2)
                p75 = round(p50 * 1.10, 2)

                # 10% de lotes sin estimación previa para ejercitar Cold Start ('sombra')
                tiene_estimacion = self.rng.random() >= 0.10
                estimacion: dict[str, Any] | None = None
                if tiene_estimacion:
                    fecha_est = fecha_pub + timedelta(minutes=int(self.rng.integers(5, 25)))
                    variacion = round(((factor_clima * ruido_mercado) - 1.0) * 100.0, 2)
                    if variacion > 4.0:
                        tendencia, demanda = "alza", "alta"
                    elif variacion < -4.0:
                        tendencia, demanda = "baja", "baja"
                    else:
                        tendencia, demanda = "estable", "equilibrada"

                    estimacion = {
                        "fecha_hora_calculo": fecha_est,
                        "p25": p25,
                        "p50": p50,
                        "p75": p75,
                        "tendencia": tendencia,
                        "variacion_porcentual": variacion,
                        "nivel_demanda_relativa": demanda,
                    }
                else:
                    fecha_est = fecha_pub

                # Generar cierres de venta dentro de la vida útil del lote
                reportes: list[dict[str, Any]] = []
                if not es_lote_reciente and self.rng.random() < 0.88:
                    remanente = cantidad_inicial
                    n_ventas = int(self.rng.integers(1, 3))
                    cursor_venta = fecha_est + timedelta(minutes=20)
                    limite_vida = fecha_cosecha + timedelta(hours=vida_util - 0.5)

                    for _ in range(n_ventas):
                        if remanente < 2.0 or cursor_venta >= limite_vida:
                            break

                        # Vender entre 40% y 100% del remanente
                        if self.rng.random() < 0.55:
                            cant_venta = remanente
                        else:
                            cant_venta = round(remanente * float(self.rng.uniform(0.35, 0.75)), 2)

                        if cant_venta <= 0 or cant_venta > remanente:
                            cant_venta = remanente

                        # Escenario de precio:
                        # 82% dentro de banda normal, 10% desvío moderado (sombra), 8% anomalía (cuarentena)
                        roll = self.rng.random()
                        if roll < 0.82:
                            precio_cierre = round(float(self.rng.uniform(p25, p75)), 2)
                        elif roll < 0.92:
                            precio_cierre = round(p75 * float(self.rng.uniform(1.05, 1.18)), 2)
                        else:
                            # Anomalía severa (+45% sobre p75 o -45% bajo p25)
                            if self.rng.random() < 0.5:
                                precio_cierre = round(p75 * 1.45, 2)
                            else:
                                precio_cierre = round(max(1.0, p25 * 0.55), 2)

                        reportes.append(
                            {
                                "precio_unitario_cierre": precio_cierre,
                                "cantidad_vendida": cant_venta,
                                "fecha_cierre": cursor_venta,
                                "estado_validacion": None,  # Lo clasifica b_reglas.sql
                            }
                        )

                        remanente = round(remanente - cant_venta, 2)
                        cursor_venta += timedelta(hours=float(self.rng.uniform(1.5, 4.5)))

                lotes_salida.append(
                    {
                        "id_usuario": id_usuario,
                        "id_region": id_region,
                        "id_producto": id_producto,
                        "cantidad_inicial": cantidad_inicial,
                        "fecha_cosecha_captura": fecha_cosecha,
                        "fecha_publicacion": fecha_pub,
                        "estimacion": estimacion,
                        "reportes": reportes,
                    }
                )

        # Ordenar cronológicamente para que el historial se inserte en secuencia natural
        lotes_salida.sort(key=lambda x: x["fecha_publicacion"])
        return lotes_salida