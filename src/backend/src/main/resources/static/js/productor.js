// Controlador del panel operativo del productor (Rol PRODUCER)
// Alineado con MercadoDtos (CrearLoteRequest, LoteResponse, RegistrarReporteRequest)
// y GobernanzaDtos (RegistrarProductoPerfilRequest, SolicitudMembresiaRequest, EmitirAvalRequest).

import { apiFetch, formatearMoneda, mostrarToast, tieneRol } from "./api.js";
import { buscarOfertas } from "./mercado.js";

document.addEventListener("DOMContentLoaded", () => {
    configurarFormulariosProductor();

    window.addEventListener("neto:sesion-actualizada", () => {
        if (tieneRol("PRODUCER", "SYS_ADMIN")) {
            cargarPanelProductor();
        }
    });

    window.addEventListener("neto:vista-cambiada", (e) => {
        const vista = typeof e.detail === "string" ? e.detail : e.detail?.vista;
        if (vista === "productor" && tieneRol("PRODUCER", "SYS_ADMIN")) {
            cargarPanelProductor();
        }
    });
});

async function cargarPanelProductor() {
    await Promise.all([
        cargarPerfilGeneralProductor(),
        cargarMisProductos(),
        cargarMisLotes(),
    ]);
}

function configurarFormulariosProductor() {
    const inputFecha = document.getElementById("loteFechaCosecha");
    if (inputFecha && !inputFecha.value) {
        const ahora = new Date();
        ahora.setMinutes(ahora.getMinutes() - ahora.getTimezoneOffset());
        inputFecha.value = ahora.toISOString().slice(0, 16);
    }

    // Publicar nuevo lote (CrearLoteRequest) y mostrar banda ML de LoteResponse
    document.getElementById("formNuevoLote")?.addEventListener("submit", async (e) => {
        e.preventDefault();
        const cajaResultado = document.getElementById("resultadoEstimacionLote");

        try {
            const fechaLocal = document.getElementById("loteFechaCosecha").value;
            const fechaIsoOffset = new Date(fechaLocal).toISOString();

            const loteCreado = await apiFetch("/api/lotes", {
                method: "POST",
                body: JSON.stringify({
                    idProducto: Number(document.getElementById("loteProducto").value),
                    idRegion: Number(document.getElementById("loteRegion").value),
                    cantidadInicial: Number(document.getElementById("loteCantidad").value),
                    fechaCosechaCaptura: fechaIsoOffset,
                }),
            });

            const est = loteCreado?.estimacion;
            if (est?.p50 != null) {
                cajaResultado.classList.remove("hidden");
                cajaResultado.innerHTML = `
                    <strong>Lote #${loteCreado.idLote} publicado con banda ML:</strong><br>
                    P25: <strong>${formatearMoneda(est.p25)}</strong> ·
                    P50: <strong>${formatearMoneda(est.p50)}</strong> ·
                    P75: <strong>${formatearMoneda(est.p75)}</strong>
                    (${est.tendencia ?? "estable"})
                `;
            }

            mostrarToast("Lote publicado en el mercado.");
            await cargarMisLotes();
            await buscarOfertas();
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });

    // Habilitar producto en perfil productivo (RegistrarProductoPerfilRequest)
    document.getElementById("formAgregarProducto")?.addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
            const capRaw = document.getElementById("capacidadJornada").value;
            await apiFetch("/api/productores/productos", {
                method: "POST",
                body: JSON.stringify({
                    idProducto: Number(document.getElementById("selectProductoPerfil").value),
                    capacidadMaximaJornada: capRaw ? Number(capRaw) : null,
                }),
            });
            document.getElementById("capacidadJornada").value = "";
            mostrarToast("Producto habilitado en tu perfil productivo.");
            await Promise.all([cargarMisProductos(), cargarPerfilGeneralProductor()]);
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });

    // Solicitar afiliación a una cooperativa (SolicitudMembresiaRequest)
    document.getElementById("formSolicitarMembresia")?.addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
            await apiFetch("/api/cooperativas/membresias", {
                method: "POST",
                body: JSON.stringify({
                    idCooperativa: Number(document.getElementById("selectCooperativaMembresia").value),
                }),
            });
            mostrarToast("Solicitud de afiliación enviada al administrador de la cooperativa.");
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });

    // Otorgar aval comunitario (EmitirAvalRequest)
    document.getElementById("formOtorgarAval")?.addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
            const resp = await apiFetch("/api/cooperativas/avales", {
                method: "POST",
                body: JSON.stringify({
                    idProductorAvalado: Number(document.getElementById("avalIdProductor").value),
                }),
            });
            document.getElementById("formOtorgarAval").reset();
            mostrarToast(resp?.mensaje || "Aval comunitario registrado en la red de confianza.");
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });

    // Modal para registrar cierre de venta real (RegistrarReporteRequest)
    const modalCierre = document.getElementById("cierreModal");
    document.getElementById("btnCerrarCierre")?.addEventListener("click", () => {
        modalCierre.classList.add("hidden");
    });

    document.getElementById("formRegistrarCierre")?.addEventListener("submit", async (e) => {
        e.preventDefault();
        try {
            const reporte = await apiFetch("/api/reportes", {
                method: "POST",
                body: JSON.stringify({
                    idLote: Number(document.getElementById("cierreIdLote").value),
                    precioUnitarioCierre: Number(document.getElementById("cierrePrecioUnitario").value),
                    cantidadVendida: Number(document.getElementById("cierreCantidad").value),
                    fechaCierre: new Date().toISOString(),
                }),
            });

            modalCierre.classList.add("hidden");
            const estado = reporte?.estadoValidacion ?? "registrado";
            const tipoToast = estado === "aprobado" ? "success" : "warn";
            mostrarToast(`Cierre registrado · Clasificación automática: ${estado.toUpperCase()}`, tipoToast);

            await cargarMisLotes();
            await buscarOfertas();
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });
}

async function cargarPerfilGeneralProductor() {
    const idEl = document.getElementById("perfilIdUsuario");
    if (!idEl) return;

    try {
        const perfil = await apiFetch("/api/productor/perfil");

        idEl.textContent = `#${perfil.idUsuario}`;
        document.getElementById("perfilNombreCompleto").textContent = perfil.nombreCompleto || "--";
        document.getElementById("perfilTrustScore").textContent =
            perfil.trustScore != null ? Number(perfil.trustScore).toFixed(4) : "--";

        const badge = document.getElementById("perfilCondicionBadge");
        const coopEl = document.getElementById("perfilCooperativa");

        if (perfil.esIndependiente) {
            badge.textContent = "Productor Independiente";
            badge.className = "status-tag tag-mid";
            coopEl.textContent = "Sin cooperativa (Independiente)";
        } else {
            badge.textContent = "Afiliado a Cooperativa";
            badge.className = "status-tag tag-low";
            coopEl.textContent = perfil.nombreCooperativa
                ? `${perfil.nombreCooperativa} (#${perfil.idCooperativa})`
                : "Afiliado";
        }

        const listaEl = document.getElementById("perfilProductosLista");
        if (!Array.isArray(perfil.productos) || perfil.productos.length === 0) {
            listaEl.innerHTML = `<span class="offer-region">Sin productos registrados en tu perfil.</span>`;
        } else {
            listaEl.innerHTML = perfil.productos
                .map((p) => {
                    const detalleCap = p.capacidadMaximaJornada
                        ? ` · máx. ${p.capacidadMaximaJornada} ${p.unidadMedida}/jornada`
                        : "";
                    return `<span class="status-tag tag-low">${p.nombreProducto}${detalleCap}</span>`;
                })
                .join("");
        }
    } catch (err) {
        idEl.textContent = "Error al cargar";
        mostrarToast(err.message, "error");
    }
}

async function cargarMisProductos() {
    const contenedor = document.getElementById("misProductosLista");
    if (!contenedor) return;

    try {
        const productos = await apiFetch("/api/productores/productos");
        const lista = Array.isArray(productos) ? productos : [];
        contenedor.innerHTML = lista.length
            ? lista
                .map(
                    (p) =>
                        `<span class="chip">${p.nombreProducto}${
                            p.capacidadMaximaJornada ? ` (${p.capacidadMaximaJornada} ${p.unidadMedida}/j)` : ""
                        }</span>`
                )
                .join("")
            : `<span class="offer-region">Aún no has habilitado productos en tu perfil.</span>`;
    } catch {
        // Silencioso si no hay productos habilitados
    }
}

async function cargarMisLotes() {
    const grid = document.getElementById("misLotesGrid");
    if (!grid) return;

    try {
        const lotes = await apiFetch("/api/lotes/mios");
        const lista = Array.isArray(lotes) ? lotes : [];

        if (lista.length === 0) {
            grid.innerHTML = `<div class="card">No tienes lotes publicados todavía.</div>`;
            return;
        }

        grid.innerHTML = lista
            .map((l) => {
                const remanente = Number(l.cantidadRemanente ?? 0);
                const inicial = Number(l.cantidadInicial ?? remanente);
                const p25 = l.estimacion?.p25;
                const p50 = l.estimacion?.p50;
                const p75 = l.estimacion?.p75;

                return `
                    <article class="offer-card">
                        <div class="offer-top">
                            <div>
                                <div class="offer-title">${l.nombreProducto} (Lote #${l.idLote})</div>
                                <div class="offer-region">${l.nombreRegion}</div>
                            </div>
                            <span class="status-tag ${remanente > 0 ? "tag-fair" : "tag-low"}">
                                ${l.estadoLote ?? (remanente > 0 ? "activo" : "agotado")}
                            </span>
                        </div>

                        <div>
                            <div class="price-highlight">${p50 != null ? formatearMoneda(p50) : "--"} <small>P50 / ${l.unidadMedida}</small></div>
                            <p class="offer-region">
                                Remanente: <strong>${remanente}</strong> / ${inicial} ${l.unidadMedida}
                                ${p25 != null && p75 != null ? ` · Banda [${formatearMoneda(p25)} – ${formatearMoneda(p75)}]` : ""}
                            </p>
                        </div>

                        ${
                    remanente > 0
                        ? `<button type="button" class="btn btn-primary btn-sm btn-reportar-cierre"
                                     data-id="${l.idLote}" data-producto="${l.nombreProducto}"
                                     data-disp="${remanente}" data-precio="${p50 ?? ""}">
                                     Registrar Cierre de Venta
                                   </button>`
                        : ""
                }
                    </article>
                `;
            })
            .join("");

        grid.querySelectorAll(".btn-reportar-cierre").forEach((btn) => {
            btn.addEventListener("click", () => {
                document.getElementById("cierreIdLote").value = btn.dataset.id;
                document.getElementById("cierreCantidad").value = btn.dataset.disp;
                document.getElementById("cierreCantidad").max = btn.dataset.disp;
                document.getElementById("cierrePrecioUnitario").value = btn.dataset.precio;
                document.getElementById("cierreLoteInfo").textContent =
                    `${btn.dataset.producto} (Lote #${btn.dataset.id}) · Disponible: ${btn.dataset.disp}`;
                document.getElementById("cierreModal").classList.remove("hidden");
            });
        });
    } catch (err) {
        grid.innerHTML = `<div class="card">No se pudieron cargar tus lotes: ${err.message}</div>`;
    }
}