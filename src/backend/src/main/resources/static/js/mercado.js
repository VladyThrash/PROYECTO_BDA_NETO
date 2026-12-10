// Controlador de Mercado en Vivo, autenticación y salud políglota
// Muestra el resumen estadístico por producto y región (promedio P50, banda P25-P75
// y tendencia a la alza/baja/estable) para PRODUCER y consulta pública, y desbloquea
// la auditoría completa lote por lote cuando el usuario autenticado es SYS_ADMIN.

import {
    apiFetch,
    estadoSesion,
    formatearMoneda,
    guardarToken,
    mostrarToast,
    tieneRol,
} from "./api.js";

let catalogoRegiones = [];
let catalogoProductos = [];

document.addEventListener("DOMContentLoaded", async () => {
    configurarNavegacion();
    configurarModalAuth();
    configurarEventosMercado();

    await verificarSaludPoliglota();
    await cargarCatalogos();
    await cargarCooperativas();

    if (estadoSesion.token) {
        await sincronizarPerfilUsuario();
    }

    await buscarOfertas();
});

function configurarNavegacion() {
    document.querySelectorAll(".nav-tab").forEach((tab) => {
        tab.addEventListener("click", () => {
            const vistaDestino = tab.dataset.view;

            document.querySelectorAll(".nav-tab").forEach((t) => t.classList.remove("active"));
            tab.classList.add("active");

            document.querySelectorAll(".view-section").forEach((sec) => sec.classList.add("hidden"));
            document.getElementById(`view-${vistaDestino}`)?.classList.remove("hidden");

            window.dispatchEvent(new CustomEvent("neto:vista-cambiada", { detail: vistaDestino }));
        });
    });

    document.getElementById("btnSaludPoliglota")?.addEventListener("click", () => {
        document.getElementById("saludDrawer")?.classList.toggle("hidden");
    });
}

export async function verificarSaludPoliglota() {
    const dot = document.getElementById("healthDot");
    const label = document.getElementById("healthLabel");
    const detalle = document.getElementById("saludDetalle");

    try {
        const salud = await apiFetch("/api/sistema/salud-poliglota");
        const pgOk = Boolean(salud?.postgres?.conectado);
        const neoOk = Boolean(salud?.neo4j?.conectado);
        const mlOk = Boolean(salud?.ml_service?.modelo_cargado);

        dot.className = `dot ${pgOk && neoOk && mlOk ? "dot-ok" : "dot-warn"}`;
        label.textContent = mlOk
            ? `Motores OK · ${salud.ml_service.version}`
            : "Motores activos (ML sin modelo)";

        detalle.innerHTML = `
            <div class="salud-item">
                <strong>PostgreSQL / PostGIS</strong><br>
                Estado: ${pgOk ? "Conectado" : "Desconectado"} · Ofertas activas: ${salud?.postgres?.ofertas_activas ?? 0}
            </div>
            <div class="salud-item">
                <strong>Neo4j Graph (GDS)</strong><br>
                Estado: ${neoOk ? "Conectado" : "Desconectado"} · Productores en grafo: ${salud?.neo4j?.productores_en_grafo ?? 0}
            </div>
            <div class="salud-item">
                <strong>FastAPI Quantile ML</strong><br>
                Modelo: ${salud?.ml_service?.version ?? "N/A"} · MAE p50: ${salud?.ml_service?.metricas_validacion?.mae_p50_mxn ?? "--"} MXN
            </div>
        `;
    } catch {
        dot.className = "dot dot-err";
        label.textContent = "Sin conexión con backend";
    }
}

async function cargarCatalogos() {
    try {
        const [productos, regiones] = await Promise.all([
            apiFetch("/api/catalogos/productos"),
            apiFetch("/api/catalogos/regiones"),
        ]);

        catalogoProductos = Array.isArray(productos) ? productos : [];
        catalogoRegiones = Array.isArray(regiones) ? regiones : [];

        ["filtroProducto", "loteProducto", "selectProductoPerfil"].forEach((idSel) => {
            const el = document.getElementById(idSel);
            if (!el) return;
            const opcionBase = idSel === "filtroProducto" ? '<option value="">Todos los productos</option>' : "";
            el.innerHTML =
                opcionBase +
                catalogoProductos
                    .map((p) => `<option value="${p.idProducto}">${p.nombreProducto} (${p.unidadMedida})</option>`)
                    .join("");
        });

        ["filtroRegion", "loteRegion"].forEach((idSel) => {
            const el = document.getElementById(idSel);
            if (!el) return;
            const opcionBase = idSel === "filtroRegion" ? '<option value="">Todas las regiones</option>' : "";
            el.innerHTML =
                opcionBase +
                catalogoRegiones
                    .map((r) => `<option value="${r.idRegion}">${r.nombreRegion} — ${r.municipio}</option>`)
                    .join("");
        });
    } catch (err) {
        mostrarToast(`No se pudieron cargar los catálogos: ${err.message}`, "error");
    }
}

function configurarEventosMercado() {
    const sliderConfianza = document.getElementById("filtroConfianza");
    const valorConfianza = document.getElementById("valorConfianza");

    sliderConfianza?.addEventListener("input", () => {
        valorConfianza.textContent = Number(sliderConfianza.value).toFixed(2);
    });

    document.getElementById("formFiltrosMercado")?.addEventListener("submit", async (e) => {
        e.preventDefault();
        await buscarOfertas();
    });

    document.getElementById("btnUsarGps")?.addEventListener("click", () => {
        if (!navigator.geolocation) {
            mostrarToast("Tu navegador no soporta geolocalización.", "warn");
            return;
        }
        navigator.geolocation.getCurrentPosition(
            (pos) => {
                document.getElementById("filtroLat").value = pos.coords.latitude.toFixed(6);
                document.getElementById("filtroLon").value = pos.coords.longitude.toFixed(6);
                if (!document.getElementById("filtroRadioKm").value) {
                    document.getElementById("filtroRadioKm").value = "30";
                }
                mostrarToast("Coordenadas GPS cargadas para búsqueda espacial PostGIS.");
            },
            () => mostrarToast("No se pudo obtener la ubicación GPS.", "warn")
        );
    });

    document.getElementById("btnCentroideRegion")?.addEventListener("click", () => {
        const idRegion = Number(document.getElementById("filtroRegion").value);
        const region = catalogoRegiones.find((r) => r.idRegion === idRegion);
        if (!region) {
            mostrarToast("Selecciona primero una microrregión en el filtro.", "warn");
            return;
        }
        document.getElementById("filtroLat").value = region.latitud ?? "";
        document.getElementById("filtroLon").value = region.longitud ?? "";
        if (!document.getElementById("filtroRadioKm").value) {
            document.getElementById("filtroRadioKm").value = "35";
        }
        mostrarToast(`Centroide cargado: ${region.nombreRegion}`);
    });

    document.getElementById("btnLimpiarFiltros")?.addEventListener("click", async () => {
        document.getElementById("formFiltrosMercado").reset();
        valorConfianza.textContent = "0.00";
        await buscarOfertas();
    });
}

// Consulta mercado diferenciando visibilidad entre PRODUCER/público y SYS_ADMIN
export async function buscarOfertas() {
    const esSysAdmin = tieneRol("SYS_ADMIN");
    const params = new URLSearchParams();
    const productoId = document.getElementById("filtroProducto")?.value;
    const regionId = document.getElementById("filtroRegion")?.value;
    const confianzaMin = document.getElementById("filtroConfianza")?.value;
    const lat = document.getElementById("filtroLat")?.value;
    const lon = document.getElementById("filtroLon")?.value;
    const radioKm = document.getElementById("filtroRadioKm")?.value;

    if (productoId) params.set("idProducto", productoId);
    if (regionId) params.set("idRegion", regionId);
    if (Number(confianzaMin) > 0) params.set("trustMinimo", confianzaMin);
    if (esSysAdmin && lat && lon && radioKm) {
        params.set("lat", lat);
        params.set("lon", lon);
        params.set("radioKm", radioKm);
    }

    const queryString = params.toString() ? `?${params.toString()}` : "";
    const resumenGrid = document.getElementById("resumenProductosGrid");
    const ofertasGrid = document.getElementById("ofertasGrid");

    try {
        let resumenes = [];
        let lotesDetallados = [];

        if (esSysAdmin) {
            // SYS_ADMIN consulta todos los lotes individuales y deriva también el resumen regional
            const ofertas = await apiFetch(`/api/ofertas${queryString}`);
            lotesDetallados = Array.isArray(ofertas) ? ofertas : [];
            resumenes = agruparResumenPorProductoYRegion(lotesDetallados);
        } else {
            // PRODUCER / público consulta el resumen agregado por producto y microrregión
            try {
                const respResumen = await apiFetch(`/api/ofertas/resumen${queryString}`);
                resumenes = Array.isArray(respResumen) ? respResumen : [];
            } catch {
                // Respaldo automático si /api/ofertas/resumen aún no está compilado en Java
                const ofertas = await apiFetch(`/api/ofertas${queryString}`);
                resumenes = agruparResumenPorProductoYRegion(Array.isArray(ofertas) ? ofertas : []);
            }
        }

        renderizarResumenRegional(resumenes, productoId, regionId);

        if (esSysAdmin) {
            document.getElementById("contadorOfertas").textContent = `${lotesDetallados.length} lotes individuales`;
            ofertasGrid.innerHTML = lotesDetallados.length
                ? lotesDetallados.map(renderizarTarjetaLoteAdmin).join("")
                : `<div class="card">No hay lotes activos con los filtros seleccionados.</div>`;
        }
    } catch (err) {
        resumenGrid.innerHTML = `<div class="card">Error al consultar precios: ${err.message}</div>`;
    }
}

// Agrupa ofertas activas por (idProducto, idRegion) para calcular promedios y tendencia
function agruparResumenPorProductoYRegion(ofertas) {
    const mapa = new Map();

    ofertas.forEach((o) => {
        const clave = `${o.idProducto}-${o.idRegion}`;
        if (!mapa.has(clave)) {
            mapa.set(clave, {
                idProducto: o.idProducto,
                nombreProducto: o.nombreProducto,
                unidadMedida: o.unidadMedida,
                idRegion: o.idRegion,
                nombreRegion: o.nombreRegion,
                municipio: o.municipio,
                totalLotesActivos: 0,
                volumenTotalDisponible: 0,
                sumaP25: 0,
                sumaP50: 0,
                sumaP75: 0,
                sumaVar: 0,
                sumaTrust: 0,
                conteoTendencias: { alza: 0, baja: 0, estable: 0 },
            });
        }

        const acc = mapa.get(clave);
        acc.totalLotesActivos += 1;
        acc.volumenTotalDisponible += Number(o.cantidadRemanente ?? 0);
        acc.sumaP25 += Number(o.precioP25 ?? 0);
        acc.sumaP50 += Number(o.precioP50 ?? 0);
        acc.sumaP75 += Number(o.precioP75 ?? 0);
        acc.sumaVar += Number(o.variacionPorcentual ?? 0);
        acc.sumaTrust += Number(o.trustScore ?? 0);

        const tend = (o.tendencia || "estable").toLowerCase();
        if (tend.includes("alza")) acc.conteoTendencias.alza += 1;
        else if (tend.includes("baja")) acc.conteoTendencias.baja += 1;
        else acc.conteoTendencias.estable += 1;
    });

    return Array.from(mapa.values()).map((acc) => {
        const n = acc.totalLotesActivos || 1;
        const { alza, baja, estable } = acc.conteoTendencias;
        let tendenciaDominante = "estable";
        if (alza > baja && alza >= estable) tendenciaDominante = "alza";
        else if (baja > alza && baja >= estable) tendenciaDominante = "baja";

        return {
            idProducto: acc.idProducto,
            nombreProducto: acc.nombreProducto,
            unidadMedida: acc.unidadMedida,
            idRegion: acc.idRegion,
            nombreRegion: acc.nombreRegion,
            municipio: acc.municipio,
            totalLotesActivos: acc.totalLotesActivos,
            volumenTotalDisponible: acc.volumenTotalDisponible,
            promedioP25: acc.sumaP25 / n,
            promedioP50: acc.sumaP50 / n,
            promedioP75: acc.sumaP75 / n,
            variacionPorcentualPromedio: acc.sumaVar / n,
            tendenciaDominante,
            trustScorePromedio: acc.sumaTrust / n,
        };
    });
}

// Renderiza la ficha narrativa destacada y las tarjetas de resumen por producto/región
function renderizarResumenRegional(resumenes, productoId, regionId) {
    const grid = document.getElementById("resumenProductosGrid");
    const contador = document.getElementById("contadorResumen");
    const callout = document.getElementById("resumenDestacado");

    contador.textContent = `${resumenes.length} plazas producto-región`;

    if (resumenes.length === 0) {
        callout.classList.add("hidden");
        grid.innerHTML = `<div class="card">No se encontraron registros de precios para los filtros seleccionados.</div>`;
        return;
    }

    // Genera una guía rápida y clara del precio justo para el productor
    if (productoId || regionId) {
        const principal = resumenes[0];
        const textoTendencia = formatearTendencia(principal.tendenciaDominante);
        const etiquetaLotes = principal.totalLotesActivos === 1 ? "lote" : "lotes";

        callout.classList.remove("hidden");
        callout.innerHTML = `
            <strong>${principal.nombreProducto}</strong> en <strong>${principal.nombreRegion}</strong> (${principal.municipio}):
            el precio justo de referencia es <strong>${formatearMoneda(principal.promedioP50)} / ${principal.unidadMedida}</strong>
            (rango habitual entre <strong>${formatearMoneda(principal.promedioP25)}</strong> y
            <strong>${formatearMoneda(principal.promedioP75)}</strong>).
            Tendencia <strong>${textoTendencia.toLowerCase()}</strong> ·
            ${principal.totalLotesActivos} ${etiquetaLotes} (${Number(principal.volumenTotalDisponible).toFixed(1)} ${principal.unidadMedida} en plaza).
        `;
    } else {
        callout.classList.add("hidden");
    }

    grid.innerHTML = resumenes
        .map((r) => {
            const textoTend = formatearTendencia(r.tendenciaDominante);
            const claseTag =
                r.tendenciaDominante === "alza"
                    ? "tag-high"
                    : r.tendenciaDominante === "baja"
                        ? "tag-low"
                        : "tag-fair";
            const varPct = Number(r.variacionPorcentualPromedio ?? 0);
            const signo = varPct > 0 ? "+" : "";

            return `
                <article class="offer-card">
                    <div class="offer-top">
                        <div>
                            <div class="offer-title">${r.nombreProducto}</div>
                            <div class="offer-region">${r.nombreRegion} (${r.municipio})</div>
                        </div>
                        <span class="status-tag ${claseTag}">${textoTend} (${signo}${varPct.toFixed(1)}%)</span>
                    </div>

                    <div class="price-highlight">
                        ${formatearMoneda(r.promedioP50)} <small>/ ${r.unidadMedida} (promedio P50)</small>
                    </div>

                    <div class="quantile-box">
                        <div class="quantile-labels">
                            <span>P25: ${formatearMoneda(r.promedioP25)}</span>
                            <strong>P50: ${formatearMoneda(r.promedioP50)}</strong>
                            <span>P75: ${formatearMoneda(r.promedioP75)}</span>
                        </div>
                        <div class="quantile-track">
                            <div class="quantile-range"></div>
                            <div class="quantile-marker" style="left: 50%;"></div>
                        </div>
                    </div>

                    <div class="offer-meta">
                        <span>Volumen: <strong>${Number(r.volumenTotalDisponible).toFixed(1)} ${r.unidadMedida}</strong> (${r.totalLotesActivos} lotes)</span>
                        <strong>Trust prom: ${Number(r.trustScorePromedio ?? 0).toFixed(2)}</strong>
                    </div>
                </article>
            `;
        })
        .join("");
}

function formatearTendencia(tendencia) {
    const t = (tendencia || "").toLowerCase();
    if (t.includes("alza")) return "A la alza";
    if (t.includes("baja")) return "A la baja";
    return "Estable";
}

// Tarjeta granular de lote individual visible únicamente para SYS_ADMIN
function renderizarTarjetaLoteAdmin(oferta) {
    const distancia = oferta.distanciaKm != null ? ` · ${Number(oferta.distanciaKm).toFixed(1)} km` : "";
    const trust = Number(oferta.trustScore ?? 0).toFixed(2);
    const p25 = Number(oferta.precioP25 ?? 0);
    const p50 = Number(oferta.precioP50 ?? 0);
    const p75 = Number(oferta.precioP75 ?? 0);
    const fechaCosecha = oferta.fechaCosechaCaptura
        ? new Date(oferta.fechaCosechaCaptura).toLocaleString("es-MX")
        : "--";

    return `
        <article class="offer-card">
            <div class="offer-top">
                <div>
                    <div class="offer-title">Lote #${oferta.idLote} · ${oferta.nombreProducto}</div>
                    <div class="offer-region">${oferta.nombreRegion} (${oferta.municipio})${distancia}</div>
                </div>
                <span class="status-tag tag-fair">${formatearTendencia(oferta.tendencia)}</span>
            </div>

            <div class="price-highlight">
                ${formatearMoneda(p50)} <small>/ ${oferta.unidadMedida} · Rem: ${oferta.cantidadRemanente}/${oferta.cantidadInicial}</small>
            </div>

            <div class="admin-lot-details">
                <span><strong>Productor:</strong> ${oferta.productor} (#${oferta.idUsuario})</span>
                <span><strong>Tipo:</strong> ${oferta.esIndependiente ? "Independiente" : "Cooperativa"}</span>
                <span><strong>Banda ML:</strong> ${formatearMoneda(p25)} – ${formatearMoneda(p75)}</span>
                <span><strong>Demanda:</strong> ${oferta.nivelDemandaRelativa ?? "normal"}</span>
                <span><strong>Cosecha:</strong> ${fechaCosecha}</span>
                <span><strong>Coords:</strong> ${oferta.latitud ?? "--"}, ${oferta.longitud ?? "--"}</span>
            </div>

            <div class="offer-meta">
                <span>Categoría: ${oferta.nombreCategoria ?? "General"}</span>
                <strong>TrustScore: ${trust}</strong>
            </div>
        </article>
    `;
}

// Carga CooperativaResponse en la vista pública y en los selectores
export async function cargarCooperativas() {
    const grid = document.getElementById("cooperativasGrid");
    const selectMembresia = document.getElementById("selectCooperativaMembresia");
    const selectAdminCoop = document.getElementById("adminCoopSelect");

    try {
        const cooperativas = await apiFetch("/api/cooperativas");
        const lista = Array.isArray(cooperativas) ? cooperativas : [];

        if (grid) {
            grid.innerHTML = lista.length
                ? lista
                    .map(
                        (c) => `
                        <div class="card">
                            <strong>${c.nombreCooperativa}</strong>
                            <p class="offer-region">Reg: ${c.codigoRegistroOficial} · ${c.estadoValidacion}</p>
                            <p style="font-size:0.84rem; margin-top:0.35rem;">
                                Miembros verificados: <strong>${c.miembrosVerificados ?? 0}</strong>
                            </p>
                        </div>
                    `
                    )
                    .join("")
                : `<div class="card">No hay cooperativas registradas aún.</div>`;
        }

        const opcionesHtml = lista
            .map((c) => `<option value="${c.idCooperativa}">${c.nombreCooperativa} (#${c.idCooperativa})</option>`)
            .join("");

        if (selectMembresia) selectMembresia.innerHTML = opcionesHtml;
        if (selectAdminCoop) selectAdminCoop.innerHTML = opcionesHtml;
    } catch {
        // Silencioso si no hay cooperativas aún
    }
}

function configurarModalAuth() {
    const modal = document.getElementById("authModal");
    const formLogin = document.getElementById("formLogin");
    const formRegistro = document.getElementById("formRegistro");

    const abrirModal = (tabInicial) => {
        modal.classList.remove("hidden");
        cambiarTabAuth(tabInicial);
    };

    const cambiarTabAuth = (tab) => {
        document.querySelectorAll(".modal-tab").forEach((t) => {
            t.classList.toggle("active", t.dataset.authTab === tab);
        });
        formLogin.classList.toggle("hidden", tab !== "login");
        formRegistro.classList.toggle("hidden", tab !== "registro");
    };

    document.getElementById("btnAbrirLogin")?.addEventListener("click", () => abrirModal("login"));
    document.getElementById("btnAbrirRegistro")?.addEventListener("click", () => abrirModal("registro"));
    document.getElementById("btnCerrarAuth")?.addEventListener("click", () => modal.classList.add("hidden"));

    document.querySelectorAll(".modal-tab").forEach((btn) => {
        btn.addEventListener("click", () => cambiarTabAuth(btn.dataset.authTab));
    });

    formLogin?.addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
            const resp = await apiFetch("/api/auth/login", {
                method: "POST",
                body: JSON.stringify({
                    correoElectronico: document.getElementById("loginCorreo").value.trim(),
                    contrasena: document.getElementById("loginPassword").value,
                }),
            });
            guardarToken(resp.token);
            estadoSesion.usuario = resp.usuario;
            modal.classList.add("hidden");
            formLogin.reset();
            actualizarInterfazSesion();
            await buscarOfertas();
            window.dispatchEvent(new CustomEvent("neto:sesion-actualizada", { detail: resp.usuario }));
            mostrarToast("Sesión iniciada correctamente.");
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });

    formRegistro?.addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
            const resp = await apiFetch("/api/auth/registro", {
                method: "POST",
                body: JSON.stringify({
                    nombre: document.getElementById("regNombre").value.trim(),
                    apellidoPaterno: document.getElementById("regPaterno").value.trim(),
                    apellidoMaterno: document.getElementById("regMaterno").value.trim() || null,
                    correoElectronico: document.getElementById("regCorreo").value.trim(),
                    telefono: document.getElementById("regTelefono").value.trim(),
                    contrasena: document.getElementById("regPassword").value,
                }),
            });
            guardarToken(resp.token);
            estadoSesion.usuario = resp.usuario;
            modal.classList.add("hidden");
            formRegistro.reset();
            actualizarInterfazSesion();
            await buscarOfertas();
            window.dispatchEvent(new CustomEvent("neto:sesion-actualizada", { detail: resp.usuario }));
            await verificarSaludPoliglota();
            mostrarToast("Cuenta creada y sincronizada en PostgreSQL y Neo4j.");
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });

    document.getElementById("btnLogout")?.addEventListener("click", async () => {
        guardarToken(null);
        actualizarInterfazSesion();
        await buscarOfertas();
        mostrarToast("Sesión cerrada.");
    });
}

export async function sincronizarPerfilUsuario() {
    try {
        const perfil = await apiFetch("/api/auth/me");
        estadoSesion.usuario = perfil;
        actualizarInterfazSesion();
        window.dispatchEvent(new CustomEvent("neto:sesion-actualizada", { detail: perfil }));
    } catch {
        guardarToken(null);
        actualizarInterfazSesion();
    }
}

function actualizarInterfazSesion() {
    const guestActions = document.getElementById("guestActions");
    const userBar = document.getElementById("userProfileBar");
    const tabProductor = document.getElementById("tabProductor");
    const tabCooperativa = document.getElementById("tabCooperativa");
    const tabAuditoria = document.getElementById("tabAuditoria");
    const seccionLotesAdmin = document.getElementById("seccionLotesDetallados");
    const avisoPrivacidad = document.getElementById("avisoPrivacidadProducer");
    const filtrosAdmin = document.querySelectorAll(".admin-only-filter");

    const esSysAdmin = tieneRol("SYS_ADMIN");

    seccionLotesAdmin?.classList.toggle("hidden", !esSysAdmin);
    avisoPrivacidad?.classList.toggle("hidden", esSysAdmin);
    filtrosAdmin.forEach((el) => el.classList.toggle("hidden", !esSysAdmin));

    if (!estadoSesion.usuario) {
        guestActions.classList.remove("hidden");
        userBar.classList.add("hidden");
        tabProductor?.classList.add("hidden");
        tabCooperativa?.classList.add("hidden");
        tabAuditoria?.classList.add("hidden");
        document.querySelector('.nav-tab[data-view="mercado"]')?.click();
        return;
    }

    const u = estadoSesion.usuario;
    guestActions.classList.add("hidden");
    userBar.classList.remove("hidden");

    document.getElementById("userDisplayName").textContent = `${u.nombreCompleto} (#${u.idUsuario})`;

    tabProductor?.classList.toggle("hidden", !tieneRol("PRODUCER", "SYS_ADMIN"));
    tabCooperativa?.classList.toggle("hidden", !tieneRol("COOP_ADMIN"));
    tabAuditoria?.classList.toggle("hidden", !tieneRol("SYS_ADMIN"));

    // Si la pestaña activa quedó oculta al cambiar de usuario, regresa a Mercado
    const tabActiva = document.querySelector(".nav-tab.active");
    if (tabActiva?.classList.contains("hidden")) {
        document.querySelector('.nav-tab[data-view="mercado"]')?.click();
    }
}