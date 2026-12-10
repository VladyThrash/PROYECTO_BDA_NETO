// Controlador de gobernanza y auditoría (Roles COOP_ADMIN y SYS_ADMIN)
// - Vista 'cooperativa' (COOP_ADMIN): aprueba/rechaza solicitudes de ingreso y gestiona/desafilia miembros activos.
// - Vista 'auditoria' (SYS_ADMIN): valida cooperativas, designa responsables COOP_ADMIN,
//   dictamina reportes en cuarentena y ejecuta TrustRank en Neo4j GDS.

import { apiFetch, estadoSesion, formatearMoneda, mostrarToast, tieneRol } from "./api.js";
import { cargarCooperativas, sincronizarPerfilUsuario, verificarSaludPoliglota } from "./mercado.js";

document.addEventListener("DOMContentLoaded", () => {
    configurarEventosAdmin();

    window.addEventListener("neto:sesion-actualizada", () => {
        if (tieneRol("COOP_ADMIN")) {
            cargarVistaCooperativa();
        }
        if (tieneRol("SYS_ADMIN")) {
            cargarVistaAuditoria();
        }
    });

    window.addEventListener("neto:vista-cambiada", (e) => {
        const vista = typeof e.detail === "string" ? e.detail : e.detail?.vista;

        if (vista === "cooperativa" && tieneRol("COOP_ADMIN")) {
            cargarVistaCooperativa();
        } else if (vista === "auditoria" && tieneRol("SYS_ADMIN")) {
            cargarVistaAuditoria();
        }
    });
});

function configurarEventosAdmin() {
    document.getElementById("btnRefrescarMembresias")?.addEventListener("click", cargarMembresiasPendientes);
    document.getElementById("btnRefrescarMiembrosCoop")?.addEventListener("click", cargarMiembrosActivosCooperativa);
    document.getElementById("btnRefrescarCuarentena")?.addEventListener("click", cargarReportesCuarentena);
    document.getElementById("btnRefrescarCoopsAdmin")?.addEventListener("click", cargarCooperativasAdmin);

    // Designa y valida directamente un COOP_ADMIN para una cooperativa desde SYS_ADMIN
    document.getElementById("formAsignarCoopAdmin")?.addEventListener("submit", async (e) => {
        e.preventDefault();
        const idCooperativa = Number(document.getElementById("adminCoopSelect").value);
        const idUsuarioAdmin = Number(document.getElementById("adminCoopIdUsuario").value);

        try {
            await apiFetch(`/api/admin/cooperativas/${idCooperativa}/validar`, {
                method: "PATCH",
                body: JSON.stringify({
                    nuevoEstado: "verificada",
                    idUsuarioAdmin,
                }),
            });
            document.getElementById("adminCoopIdUsuario").value = "";
            mostrarToast(`Usuario #${idUsuarioAdmin} validado como COOP_ADMIN de la cooperativa #${idCooperativa}.`);
            await Promise.all([cargarCooperativasAdmin(), cargarCooperativas()]);
        } catch (err) {
            mostrarToast(err.message, "error");
        }
    });

    // Dispara PageRank sembrado en cooperativas (Neo4j GDS) y sincroniza PostgreSQL
    document.getElementById("btnRecalcularTrust")?.addEventListener("click", async () => {
        const btn = document.getElementById("btnRecalcularTrust");
        btn.disabled = true;
        btn.textContent = "Ejecutando Neo4j GDS...";

        try {
            const res = await apiFetch("/api/admin/trust-scores/recalcular", {
                method: "POST",
            });
            mostrarToast(
                `TrustRank sincronizado (${res.productoresActualizados} productores · rango ${Number(
                    res.trustScoreMinimo
                ).toFixed(2)} – ${Number(res.trustScoreMaximo).toFixed(2)}).`
            );
            await sincronizarPerfilUsuario();
            await verificarSaludPoliglota();
        } catch (err) {
            mostrarToast(err.message, "error");
        } finally {
            btn.disabled = false;
            btn.textContent = "Recalcular TrustRank Ahora";
        }
    });
}

async function cargarVistaCooperativa() {
    if (!tieneRol("COOP_ADMIN")) return;
    await Promise.all([cargarMembresiasPendientes(), cargarMiembrosActivosCooperativa()]);
}

async function cargarVistaAuditoria() {
    if (!tieneRol("SYS_ADMIN")) return;
    await Promise.all([cargarCooperativasAdmin(), cargarReportesCuarentena()]);
}

// Carga cooperativas y responsables COOP_ADMIN para dictamen del SYS_ADMIN
async function cargarCooperativasAdmin() {
    const tbody = document.getElementById("tablaCoopsAdminBody");
    const selectAdminCoop = document.getElementById("adminCoopSelect");
    if (!tbody) return;

    try {
        const [pendientes, verificadas] = await Promise.all([
            apiFetch("/api/admin/cooperativas"),
            apiFetch("/api/cooperativas"),
        ]);

        const listaPendientes = Array.isArray(pendientes) ? pendientes : [];
        const listaVerificadas = Array.isArray(verificadas) ? verificadas : [];

        // Combina pendientes y verificadas en el selector de designación manual
        if (selectAdminCoop) {
            const mapa = new Map();
            [...listaPendientes, ...listaVerificadas].forEach((c) => mapa.set(c.idCooperativa, c));
            selectAdminCoop.innerHTML = Array.from(mapa.values())
                .map(
                    (c) =>
                        `<option value="${c.idCooperativa}">${c.nombreCooperativa} (#${c.idCooperativa} · ${c.estadoValidacion})</option>`
                )
                .join("");
        }

        if (listaPendientes.length === 0) {
            tbody.innerHTML = `<tr><td colspan="6">No hay cooperativas pendientes de validación.</td></tr>`;
            return;
        }

        tbody.innerHTML = listaPendientes
            .map((c) => {
                const responsable = c.nombreAdmin
                    ? `${c.nombreAdmin} (#${c.idUsuarioAdmin})<br><small>${c.correoAdmin ?? ""}</small>`
                    : `<em>Sin COOP_ADMIN asignado</em>`;

                return `
                    <tr>
                        <td>#${c.idCooperativa}</td>
                        <td><strong>${c.nombreCooperativa}</strong><br><small>RFC: ${c.rfc ?? "--"}</small></td>
                        <td>${c.codigoRegistroOficial ?? "--"}</td>
                        <td>${responsable}</td>
                        <td>
                            <span class="status-tag tag-high">
                                ${c.estadoValidacion ?? "pendiente"}
                            </span>
                        </td>
                        <td>
                            <button type="button" class="btn btn-primary btn-sm btn-validar-coop"
                                data-id="${c.idCooperativa}"
                                data-admin="${c.idUsuarioAdmin ?? ""}"
                                data-estado="verificada">Validar</button>
                            <button type="button" class="btn btn-danger btn-sm btn-validar-coop"
                                data-id="${c.idCooperativa}"
                                data-admin="${c.idUsuarioAdmin ?? ""}"
                                data-estado="rechazada">Rechazar</button>
                        </td>
                    </tr>
                `;
            })
            .join("");

        tbody.querySelectorAll(".btn-validar-coop").forEach((btn) => {
            btn.addEventListener("click", async () => {
                try {
                    await apiFetch(`/api/admin/cooperativas/${btn.dataset.id}/validar`, {
                        method: "PATCH",
                        body: JSON.stringify({
                            nuevoEstado: btn.dataset.estado,
                            idUsuarioAdmin: btn.dataset.admin ? Number(btn.dataset.admin) : null,
                        }),
                    });
                    mostrarToast(`Cooperativa #${btn.dataset.id} actualizada a ${btn.dataset.estado}.`);
                    await Promise.all([cargarCooperativasAdmin(), cargarCooperativas()]);
                } catch (err) {
                    mostrarToast(err.message, "error");
                }
            });
        });
    } catch (err) {
        tbody.innerHTML = `<tr><td colspan="6">Error al cargar cooperativas: ${err.message}</td></tr>`;
    }
}

// Carga solicitudes de membresía pendientes para la cooperativa del COOP_ADMIN
async function cargarMembresiasPendientes() {
    const tbody = document.getElementById("tablaMembresiasBody");
    if (!tbody) return;

    try {
        const solicitudes = await apiFetch("/api/cooperativas/membresias/pendientes");
        const lista = Array.isArray(solicitudes) ? solicitudes : [];

        if (lista.length === 0) {
            tbody.innerHTML = `<tr><td colspan="5">No hay solicitudes de ingreso pendientes.</td></tr>`;
            return;
        }

        tbody.innerHTML = lista
            .map(
                (s) => `
                <tr>
                    <td>#${s.idMembresia}</td>
                    <td>${s.nombreProductor} (#${s.idUsuario})</td>
                    <td>${s.nombreCooperativa}</td>
                    <td>${s.fechaSolicitud ? new Date(s.fechaSolicitud).toLocaleDateString("es-MX") : "--"}</td>
                    <td>
                        <button type="button" class="btn btn-primary btn-sm btn-dictamen-membresia"
                            data-id="${s.idMembresia}" data-estado="verificada">Verificar</button>
                        <button type="button" class="btn btn-danger btn-sm btn-dictamen-membresia"
                            data-id="${s.idMembresia}" data-estado="rechazada">Rechazar</button>
                    </td>
                </tr>
            `
            )
            .join("");

        tbody.querySelectorAll(".btn-dictamen-membresia").forEach((btn) => {
            btn.addEventListener("click", async () => {
                try {
                    await apiFetch(`/api/cooperativas/membresias/${btn.dataset.id}`, {
                        method: "PATCH",
                        body: JSON.stringify({ nuevoEstado: btn.dataset.estado }),
                    });
                    mostrarToast(`Membresía #${btn.dataset.id} marcada como ${btn.dataset.estado}.`);
                    await Promise.all([
                        cargarMembresiasPendientes(),
                        cargarMiembrosActivosCooperativa(),
                        cargarCooperativas(),
                    ]);
                } catch (err) {
                    mostrarToast(err.message, "error");
                }
            });
        });
    } catch (err) {
        tbody.innerHTML = `<tr><td colspan="5">Error al cargar membresías: ${err.message}</td></tr>`;
    }
}

// Carga los miembros activos (verificados) de la cooperativa y permite desafiliarlos
async function cargarMiembrosActivosCooperativa() {
    const tbody = document.getElementById("tablaMiembrosCoopBody");
    if (!tbody) return;

    try {
        const miembros = await apiFetch("/api/cooperativas/miembros");
        const lista = Array.isArray(miembros) ? miembros : [];

        if (lista.length === 0) {
            tbody.innerHTML = `<tr><td colspan="5">No hay miembros verificados registrados en esta cooperativa.</td></tr>`;
            return;
        }

        const idActual = estadoSesion.usuario?.idUsuario;

        tbody.innerHTML = lista
            .map((m) => {
                const esMismoAdmin = m.idUsuario === idActual;
                const accionHtml = esMismoAdmin
                    ? `<span class="status-tag tag-mid">Directivo actual</span>`
                    : `<button type="button" class="btn btn-danger btn-sm btn-desafiliar-miembro"
                           data-id="${m.idMembresia}" data-nombre="${m.nombreProductor}">
                           Desafiliar
                       </button>`;

                return `
                    <tr>
                        <td>#${m.idMembresia}</td>
                        <td><strong>${m.nombreProductor}</strong> (#${m.idUsuario})</td>
                        <td>${m.nombreCooperativa}</td>
                        <td>${m.fechaResolucion ? new Date(m.fechaResolucion).toLocaleDateString("es-MX") : "--"}</td>
                        <td>${accionHtml}</td>
                    </tr>
                `;
            })
            .join("");

        tbody.querySelectorAll(".btn-desafiliar-miembro").forEach((btn) => {
            btn.addEventListener("click", async () => {
                const confirmado = window.confirm(
                    `¿Confirmas desafiliar a ${btn.dataset.nombre} de la cooperativa? Volverá al estado de productor independiente.`
                );
                if (!confirmado) return;

                try {
                    await apiFetch(`/api/cooperativas/membresias/${btn.dataset.id}`, {
                        method: "DELETE",
                    });
                    mostrarToast(`${btn.dataset.nombre} ha sido desafiliado de la cooperativa.`);
                    await Promise.all([cargarMiembrosActivosCooperativa(), cargarCooperativas()]);
                } catch (err) {
                    mostrarToast(err.message, "error");
                }
            });
        });
    } catch (err) {
        tbody.innerHTML = `<tr><td colspan="5">Error al cargar miembros: ${err.message}</td></tr>`;
    }
}

async function cargarReportesCuarentena() {
    const tbody = document.getElementById("tablaCuarentenaBody");
    if (!tbody) return;

    try {
        const reportes = await apiFetch("/api/admin/reportes/cuarentena");
        const lista = Array.isArray(reportes) ? reportes : [];

        if (lista.length === 0) {
            tbody.innerHTML = `<tr><td colspan="6">La bandeja de cuarentena está limpia.</td></tr>`;
            return;
        }

        tbody.innerHTML = lista
            .map(
                (r) => `
                <tr>
                    <td>#${r.idReporte}</td>
                    <td><strong>${r.nombreProducto}</strong><br><small>${r.nombreRegion} · Lote #${r.idLote}</small></td>
                    <td>${r.productor}<br><small>Trust: ${Number(r.trustScore ?? 0).toFixed(2)}</small></td>
                    <td>
                        <strong>${formatearMoneda(r.precioUnitarioCierre)}</strong><br>
                        <small>ML: [${formatearMoneda(r.precioP25)} – ${formatearMoneda(r.precioP75)}]</small>
                    </td>
                    <td>${r.cantidadVendida}</td>
                    <td>
                        <button type="button" class="btn btn-primary btn-sm btn-dictamen-reporte"
                            data-id="${r.idReporte}" data-estado="aprobado">Aprobar</button>
                        <button type="button" class="btn btn-danger btn-sm btn-dictamen-reporte"
                            data-id="${r.idReporte}" data-estado="sombra">Sombra</button>
                    </td>
                </tr>
            `
            )
            .join("");

        tbody.querySelectorAll(".btn-dictamen-reporte").forEach((btn) => {
            btn.addEventListener("click", async () => {
                try {
                    await apiFetch(`/api/admin/reportes/${btn.dataset.id}`, {
                        method: "PATCH",
                        body: JSON.stringify({ nuevoEstado: btn.dataset.estado }),
                    });
                    mostrarToast(`Reporte #${btn.dataset.id} dictaminado como ${btn.dataset.estado}.`);
                    await cargarReportesCuarentena();
                } catch (err) {
                    mostrarToast(err.message, "error");
                }
            });
        });
    } catch (err) {
        tbody.innerHTML = `<tr><td colspan="6">Error al cargar cuarentena: ${err.message}</td></tr>`;
    }
}