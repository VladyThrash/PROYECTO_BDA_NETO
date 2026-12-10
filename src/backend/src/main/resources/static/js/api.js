// Cliente HTTP y gestión de sesión JWT para la interfaz Web de NETO
// Centraliza las llamadas REST hacia Spring Boot (/api/**), inyecta el encabezado
// Authorization Bearer y extrae mensajes detallados de Bean Validation o triggers SQL.

const TOKEN_STORAGE_KEY = "neto_jwt_token";

export const estadoSesion = {
    token: localStorage.getItem(TOKEN_STORAGE_KEY) || null,
    usuario: null,
};

export function guardarToken(token) {
    estadoSesion.token = token;
    if (token) {
        localStorage.setItem(TOKEN_STORAGE_KEY, token);
    } else {
        localStorage.removeItem(TOKEN_STORAGE_KEY);
        estadoSesion.usuario = null;
    }
}

// Ejecuta peticiones fetch con manejo uniforme de JSON y errores de validación
export async function apiFetch(ruta, opciones = {}) {
    const headers = {
        "Content-Type": "application/json",
        ...(opciones.headers || {}),
    };

    if (estadoSesion.token) {
        headers["Authorization"] = `Bearer ${estadoSesion.token}`;
    }

    const respuesta = await fetch(ruta, {
        ...opciones,
        headers,
    });

    const texto = await respuesta.text();
    let datos = null;
    try {
        datos = texto ? JSON.parse(texto) : null;
    } catch {
        datos = texto;
    }

    if (!respuesta.ok) {
        if (respuesta.status === 401) {
            guardarToken(null);
        }

        // Extrae el primer error de validación por campo si GlobalExceptionHandler devuelve mapa
        let detalleValidacion = "";
        if (datos?.errores && typeof datos.errores === "object") {
            detalleValidacion = Object.values(datos.errores).join(" · ");
        } else if (datos?.errors && typeof datos.errors === "object") {
            detalleValidacion = Object.values(datos.errors).join(" · ");
        }

        const mensaje =
            detalleValidacion ||
            (datos && (datos.mensaje || datos.message || datos.error || datos.detail)) ||
            `Error HTTP ${respuesta.status}`;
        throw new Error(mensaje);
    }

    return datos;
}

export function formatearMoneda(valor) {
    const num = Number(valor);
    if (Number.isNaN(num)) return "--";
    return new Intl.NumberFormat("es-MX", {
        style: "currency",
        currency: "MXN",
        minimumFractionDigits: 2,
    }).format(num);
}

export function mostrarToast(mensaje, tipo = "success") {
    const contenedor = document.getElementById("toastContainer");
    if (!contenedor) return;

    const el = document.createElement("div");
    el.className = `toast toast-${tipo}`;
    el.textContent = mensaje;
    contenedor.appendChild(el);

    setTimeout(() => {
        el.remove();
    }, 4500);
}

export function tieneRol(...rolesBuscados) {
    const rolesUsuario = estadoSesion.usuario?.roles || [];
    return rolesBuscados.some((rol) => rolesUsuario.includes(rol));
}