package mx.uv.neto.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import mx.uv.neto.dto.AuthDtos.AuthResponse;
import mx.uv.neto.dto.AuthDtos.LoginRequest;
import mx.uv.neto.dto.AuthDtos.PerfilUsuarioResponse;
import mx.uv.neto.dto.AuthDtos.RegistroProductorRequest;
import mx.uv.neto.security.UsuarioPrincipal;
import mx.uv.neto.service.AuthService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// ENDPOINTS REST DE REGISTRO, INICIO DE SESIÓN Y CONSULTA DE PERFIL
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping("/registro")
    public ResponseEntity<AuthResponse> registrar(@Valid @RequestBody RegistroProductorRequest request) {
        AuthResponse respuesta = authService.registrarProductor(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(respuesta);
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.autenticar(request));
    }

    @GetMapping("/me")
    public ResponseEntity<PerfilUsuarioResponse> obtenerPerfilActual(
            @AuthenticationPrincipal UsuarioPrincipal principal
    ) {
        return ResponseEntity.ok(authService.construirPerfil(principal.idUsuario()));
    }
}