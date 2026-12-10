package mx.uv.neto.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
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
}