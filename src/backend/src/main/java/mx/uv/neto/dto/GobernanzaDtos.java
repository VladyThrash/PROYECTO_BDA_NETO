package mx.uv.neto.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

// CONTRATOS DE ENTRADA Y SALIDA PARA PERFIL PRODUCTIVO, COOPERATIVAS Y AUDITORÍA
public final class GobernanzaDtos {

    private GobernanzaDtos() {
    }

    // Alta o actualización de un producto dentro del perfil del productor
    public record RegistrarProductoPerfilRequest(
            @NotNull(message = "El identificador del producto es obligatorio")
            Integer idProducto,

            @DecimalMin(value = "0.01", message = "La capacidad máxima por jornada debe ser mayor a cero")
            BigDecimal capacidadMaximaJornada
    ) {
    }

    public record ProductoPerfilResponse(
            Integer idUsuario,
            Integer idProducto,
            String nombreProducto,
            String unidadMedida,
            BigDecimal capacidadMaximaJornada,
            OffsetDateTime fechaAlta
    ) {
    }

    // Información pública de cooperativas verificadas
    public record CooperativaResponse(
            Integer idCooperativa,
            String codigoRegistroOficial,
            String nombreCooperativa,
            String rfc,
            String estadoValidacion,
            Long miembrosVerificados
    ) {
    }

    // Solicitud y resolución de membresía en cooperativa
    public record SolicitudMembresiaRequest(
            @NotNull(message = "El identificador de la cooperativa es obligatorio")
            Integer idCooperativa
    ) {
    }

    public record ResolverMembresiaRequest(
            @NotBlank(message = "El nuevo estado es obligatorio (verificada o rechazada)")
            String nuevoEstado
    ) {
    }

    public record MembresiaResponse(
            Integer idMembresia,
            Integer idUsuario,
            String nombreProductor,
            Integer idCooperativa,
            String nombreCooperativa,
            String estadoSolicitud,
            OffsetDateTime fechaSolicitud,
            OffsetDateTime fechaResolucion
    ) {
    }

    // Emisión de aval comunitario entre productores (relación :AVALA en Neo4j)
    public record EmitirAvalRequest(
            @NotNull(message = "El identificador del productor a avalar es obligatorio")
            Integer idProductorAvalado
    ) {
    }

    public record AvalResponse(
            Integer idAvalador,
            Integer idAvalado,
            String mensaje,
            OffsetDateTime fechaEmision
    ) {
    }

    // Bandeja de auditoría de reportes retenidos en cuarentena
    public record ReporteCuarentenaResponse(
            Integer idReporte,
            Integer idLote,
            Integer idUsuario,
            String productor,
            BigDecimal trustScore,
            String nombreProducto,
            String nombreRegion,
            BigDecimal precioUnitarioCierre,
            BigDecimal precioP25,
            BigDecimal precioP50,
            BigDecimal precioP75,
            BigDecimal cantidadVendida,
            OffsetDateTime fechaCierre,
            String estadoValidacion
    ) {
    }

    public record ResolverReporteRequest(
            @NotBlank(message = "El veredicto es obligatorio (aprobado o sombra)")
            String nuevoEstado
    ) {
    }

    // Resultado de ejecución de TrustRank sobre el grafo de Neo4j GDS
    public record RecalculoTrustResponse(
            int productoresActualizados,
            BigDecimal trustScoreMinimo,
            BigDecimal trustScoreMaximo,
            OffsetDateTime ejecutadoEn
    ) {
    }

    // Vista administrativa de cooperativas y responsables COOP_ADMIN para validación por SYS_ADMIN
    public record CooperativaAdminResponse(
            Integer idCooperativa,
            String codigoRegistroOficial,
            String nombreCooperativa,
            String rfc,
            String estadoValidacion,
            Integer idUsuarioAdmin,
            String nombreAdmin,
            String correoAdmin
    ) {
    }

    // Solicitud de SYS_ADMIN para validar o rechazar una cooperativa y su COOP_ADMIN
    public record ValidarCoopAdminRequest(
            @NotBlank(message = "El estado es obligatorio (verificada o rechazada)")
            String nuevoEstado,
            Integer idUsuarioAdmin
    ) {
    }

    // Ficha general del perfil productivo y afiliación actual
    public record PerfilProductorResumenResponse(
            Integer idUsuario,
            String nombreCompleto,
            String correoElectronico,
            boolean esIndependiente,
            BigDecimal trustScore,
            Integer idCooperativa,
            String nombreCooperativa,
            String codigoRegistroCooperativa,
            List<ProductoPerfilResponse> productos
    ) {
    }
}