package mx.uv.neto.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import mx.uv.neto.dto.MercadoDtos;
import mx.uv.neto.dto.MercadoDtos.CrearLoteRequest;
import mx.uv.neto.dto.MercadoDtos.LoteResponse;
import mx.uv.neto.dto.MercadoDtos.OfertaActivaResponse;
import mx.uv.neto.dto.MercadoDtos.RegistrarReporteRequest;
import mx.uv.neto.dto.MercadoDtos.ReportePrecioResponse;
import mx.uv.neto.security.UsuarioPrincipal;
import mx.uv.neto.service.MercadoService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.access.prepost.PreAuthorize;

import java.math.BigDecimal;
import java.util.List;

// ENDPOINTS DE PUBLICACIÓN DE LOTES, MARKETPLACE GEOESPACIAL Y REPORTES
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class MercadoController {

    private final MercadoService mercadoService;

    // Consulta abierta de ofertas activas con filtros espaciales PostGIS
/*    @GetMapping("/ofertas")
    public ResponseEntity<List<OfertaActivaResponse>> buscarOfertas(
            @RequestParam(required = false) Integer idProducto,
            @RequestParam(required = false) Integer idRegion,
            @RequestParam(required = false) Double lat,
            @RequestParam(required = false) Double lon,
            @RequestParam(required = false) Double radioKm,
            @RequestParam(required = false) BigDecimal minTrustScore,
            @RequestParam(defaultValue = "25") int limite
    ) {
        return ResponseEntity.ok(
                mercadoService.buscarOfertasActivas(
                        idProducto, idRegion, lat, lon, radioKm, minTrustScore, limite
                )
        );
    }*/

    // Publicación de lote por productor autenticado (dispara inferencia ML)
    @PostMapping("/lotes")
    public ResponseEntity<LoteResponse> publicarLote(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @Valid @RequestBody CrearLoteRequest request
    ) {
        LoteResponse creado = mercadoService.publicarLote(principal.idUsuario(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(creado);
    }

    @GetMapping("/lotes/mios")
    public ResponseEntity<List<LoteResponse>> listarMisLotes(
            @AuthenticationPrincipal UsuarioPrincipal principal
    ) {
        return ResponseEntity.ok(mercadoService.listarLotesPorProductor(principal.idUsuario()));
    }

    // Registro de cierre de venta (clasificado automáticamente por trigger SQL)
    @PostMapping("/reportes")
    public ResponseEntity<ReportePrecioResponse> registrarReporte(
            @AuthenticationPrincipal UsuarioPrincipal principal,
            @Valid @RequestBody RegistrarReporteRequest request
    ) {
        ReportePrecioResponse reporte = mercadoService.registrarReporteCierre(principal.idUsuario(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(reporte);
    }

    // Resumen agregado por producto y región (accesible para PRODUCER y consulta pública)
    @GetMapping("/ofertas/resumen")
    public ResponseEntity<List<MercadoDtos.ResumenMercadoRegionResponse>> obtenerResumenRegional(
            @RequestParam(required = false) Integer idProducto,
            @RequestParam(required = false) Integer idRegion,
            @RequestParam(required = false) BigDecimal trustMinimo) {
        return ResponseEntity.ok(mercadoService.obtenerResumenPorProductoYRegion(idProducto, idRegion, trustMinimo));
    }

    // Desglose granular lote por lote reservado exclusivamente para SYS_ADMIN
    @GetMapping("/ofertas")
    @PreAuthorize("hasRole('SYS_ADMIN')")
    public ResponseEntity<List<MercadoDtos.OfertaActivaResponse>> listarOfertasDetalladas(
            @RequestParam(required = false) Integer idProducto,
            @RequestParam(required = false) Integer idRegion,
            @RequestParam(required = false) Double lat,
            @RequestParam(required = false) Double lon,
            @RequestParam(required = false) Double radioKm,
            @RequestParam(required = false) BigDecimal trustMinimo,
            @RequestParam(defaultValue = "60") int limite) {
        return ResponseEntity.ok(
                mercadoService.buscarOfertasActivas(idProducto, idRegion, lat, lon, radioKm, trustMinimo, limite)
        );
    }
}