package mx.uv.neto.security;

import java.util.List;

// IDENTIDAD AUTENTICADA INYECTADA EN EL CONTEXTO DE SPRING SECURITY
public record UsuarioPrincipal(
        Integer idUsuario,
        String correoElectronico,
        List<String> roles
) {
}