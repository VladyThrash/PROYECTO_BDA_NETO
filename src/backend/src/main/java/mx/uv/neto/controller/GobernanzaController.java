package mx.uv.neto.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import mx.uv.neto.dto.GobernanzaDtos;
import mx.uv.neto.dto.GobernanzaDtos.AvalResponse;
import mx.uv.neto.dto.GobernanzaDtos.CooperativaResponse;
import mx.uv.neto.dto.GobernanzaDtos.EmitirAvalRequest;
import mx.uv.neto.dto.GobernanzaDtos.MembresiaResponse;
import mx.uv.neto.dto.GobernanzaDtos.ProductoPerfilResponse;
import mx.uv.neto.dto.GobernanzaDtos.RecalculoTrustResponse;
import mx.uv.neto.dto.GobernanzaDtos.RegistrarProductoPerfilRequest;
import mx.uv.neto.dto.GobernanzaDtos.ReporteCuarentenaResponse;
import mx.uv.neto.dto.GobernanzaDtos.ResolverMembresiaRequest;
import mx.uv.neto.dto.GobernanzaDtos.ResolverReporteRequest;
import mx.uv.neto.dto.GobernanzaDtos.SolicitudMembresiaRequest;
import mx.uv.neto.dto.MercadoDtos.ReportePrecioResponse;
import mx.uv.neto.security.UsuarioPrincipal;
import mx.uv.neto.service.GobernanzaService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.DeleteMapping;

import java.util.List;

// ENDPOINTS DE PERFIL PRODUCTIVO, COOPERATIVAS, AVALES Y AUDITORÍA DEL SISTEMA
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class GobernanzaController {

    private final GobernanzaService gobernanzaService;

    // Gestión de productos autorizados en el perfil del productor (PRODUCER)
    @PostMapping("/productores/productos")
    @PreAuthorize("hasRole('PRODUCER')")
    public ResponseEntity<ProductoPerfilResponse> registrarProductoPerfil(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @Valid @RequestBody RegistrarProductoPerfilRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(gobernanzaService.registrarProductoEnPerfil(principal.idUsuario(), request));
    }

    @GetMapping("/productores/productos")
    @PreAuthorize("hasRole('PRODUCER')")
    public ResponseEntity<List<ProductoPerfilResponse>> listarProductosPerfil(
            @AuthenticationPrincipal UsuarioPrincipal principal
    ) {
        return ResponseEntity.ok(gobernanzaService.listarProductosDePerfil(principal.idUsuario()));
    }

    // Cooperativas, afiliación y avales comunitarios
    @GetMapping("/cooperativas")
    public ResponseEntity<List<CooperativaResponse>> listarCooperativas() {
        return ResponseEntity.ok(gobernanzaService.listarCooperativasVerificadas());
    }

    @PostMapping("/cooperativas/membresias")
    @PreAuthorize("hasRole('PRODUCER')")
    public ResponseEntity<MembresiaResponse> solicitarMembresia(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @Valid @RequestBody SolicitudMembresiaRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(gobernanzaService.solicitarMembresia(principal.idUsuario(), request));
    }

    @GetMapping("/cooperativas/membresias/pendientes")
    @PreAuthorize("hasRole('COOP_ADMIN')")
    public ResponseEntity<List<MembresiaResponse>> listarMembresiasPendientes(
            @AuthenticationPrincipal UsuarioPrincipal principal
    ) {
        return ResponseEntity.ok(gobernanzaService.listarSolicitudesPendientes(principal.idUsuario()));
    }

    @PatchMapping("/cooperativas/membresias/{idMembresia}")
    @PreAuthorize("hasRole('COOP_ADMIN')")
    public ResponseEntity<MembresiaResponse> resolverMembresia(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @PathVariable Integer idMembresia,
            @Valid @RequestBody ResolverMembresiaRequest request
    ) {
        return ResponseEntity.ok(
                gobernanzaService.resolverMembresia(principal.idUsuario(), idMembresia, request)
        );
    }

    @PostMapping("/cooperativas/avales")
    @PreAuthorize("hasRole('PRODUCER')")
    public ResponseEntity<AvalResponse> emitirAval(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @Valid @RequestBody EmitirAvalRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(gobernanzaService.emitirAval(principal.idUsuario(), request));
    }

    // Auditoría de cuarentena y recálculo de TrustRank GDS (SYS_ADMIN)
    @GetMapping("/admin/reportes/cuarentena")
    @PreAuthorize("hasRole('SYS_ADMIN')")
    public ResponseEntity<List<ReporteCuarentenaResponse>> listarCuarentena() {
        return ResponseEntity.ok(gobernanzaService.listarReportesEnCuarentena());
    }

    @PatchMapping("/admin/reportes/{idReporte}")
    @PreAuthorize("hasRole('SYS_ADMIN')")
    public ResponseEntity<ReportePrecioResponse> dictaminarReporte(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @PathVariable Integer idReporte,
            @Valid @RequestBody ResolverReporteRequest request
    ) {
        return ResponseEntity.ok(
                gobernanzaService.resolverReporteCuarentena(principal.idUsuario(), idReporte, request)
        );
    }

    @PostMapping("/admin/trust-scores/recalcular")
    @PreAuthorize("hasRole('SYS_ADMIN')")
    public ResponseEntity<RecalculoTrustResponse> recalcularTrustScores() {
        return ResponseEntity.ok(gobernanzaService.recalcularTrustScoresGds());
    }

    // Lista todas las cooperativas y su responsable COOP_ADMIN asignado
    @GetMapping("/admin/cooperativas")
    @PreAuthorize("hasRole('SYS_ADMIN')")
    public ResponseEntity<List<GobernanzaDtos.CooperativaAdminResponse>> listarCooperativasAdmin() {
        return ResponseEntity.ok(gobernanzaService.listarCooperativasParaAdmin());
    }

    // Valida o rechaza una cooperativa y otorga/revoca el rol COOP_ADMIN al usuario responsable
    @PatchMapping("/admin/cooperativas/{idCooperativa}/validar")
    @PreAuthorize("hasRole('SYS_ADMIN')")
    public ResponseEntity<GobernanzaDtos.CooperativaAdminResponse> validarCoopAdmin(
            @PathVariable Integer idCooperativa,
            @Valid @RequestBody GobernanzaDtos.ValidarCoopAdminRequest request) {
        return ResponseEntity.ok(gobernanzaService.validarCooperativaYAdmin(idCooperativa, request));
    }

    // Consulta la ficha general del productor autenticado
    @GetMapping("/productor/perfil")
    @PreAuthorize("hasRole('PRODUCER')")
    public ResponseEntity<GobernanzaDtos.PerfilProductorResumenResponse> obtenerPerfilProductor(
            @AuthenticationPrincipal UsuarioPrincipal principal
    ) {
        return ResponseEntity.ok(gobernanzaService.obtenerResumenPerfilProductor(principal.idUsuario()));
    }

    // Lista los miembros verificados de la cooperativa administrada por el COOP_ADMIN
    @GetMapping("/cooperativas/miembros")
    @PreAuthorize("hasRole('COOP_ADMIN')")
    public ResponseEntity<List<GobernanzaDtos.MembresiaResponse>> listarMiembrosCooperativa(
            @AuthenticationPrincipal UsuarioPrincipal principal
    ) {
        return ResponseEntity.ok(gobernanzaService.listarMiembrosCooperativa(principal.idUsuario()));
    }

    // Desafilia a un miembro verificado de la cooperativa
    @DeleteMapping("/cooperativas/membresias/{idMembresia}")
    @PreAuthorize("hasRole('COOP_ADMIN')")
    public ResponseEntity<Void> desafiliarMiembro(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @PathVariable Integer idMembresia
    ) {
        gobernanzaService.desafiliarMiembroCooperativa(principal.idUsuario(), idMembresia);
        return ResponseEntity.noContent().build();
    }
}