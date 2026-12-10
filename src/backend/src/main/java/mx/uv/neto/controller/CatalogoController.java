package mx.uv.neto.controller;

import lombok.RequiredArgsConstructor;
import mx.uv.neto.dto.MercadoDtos.CatalogoProductoResponse;
import mx.uv.neto.dto.MercadoDtos.CatalogoRegionResponse;
import mx.uv.neto.service.MercadoService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// ENDPOINTS PÚBLICOS DE CONSULTA DE CATÁLOGOS SEMILLA
@RestController
@RequestMapping("/api/catalogos")
@RequiredArgsConstructor
public class CatalogoController {

    private final MercadoService mercadoService;

    @GetMapping("/productos")
    public ResponseEntity<List<CatalogoProductoResponse>> listarProductos() {
        return ResponseEntity.ok(mercadoService.listarProductosActivos());
    }

    @GetMapping("/regiones")
    public ResponseEntity<List<CatalogoRegionResponse>> listarRegiones() {
        return ResponseEntity.ok(mercadoService.listarRegiones());
    }
}