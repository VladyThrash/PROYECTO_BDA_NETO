package mx.uv.neto.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

// CONTRATOS DE ENTRADA Y SALIDA PARA AUTENTICACIÓN Y PERFIL DE USUARIO
public final class AuthDtos {

    private AuthDtos() {
    }

    // Solicitud de alta para un nuevo productor independiente
    public record RegistroProductorRequest(
            @NotBlank(message = "El nombre es obligatorio")
            @Size(max = 60, message = "El nombre no debe exceder 60 caracteres")
            String nombre,

            @NotBlank(message = "El apellido paterno es obligatorio")
            @Size(max = 60, message = "El apellido paterno no debe exceder 60 caracteres")
            String apellidoPaterno,

            @Size(max = 60, message = "El apellido materno no debe exceder 60 caracteres")
            String apellidoMaterno,

            @NotBlank(message = "El correo electrónico es obligatorio")
            @Email(message = "El formato del correo electrónico no es válido")
            @Size(max = 150)
            String correoElectronico,

            @NotBlank(message = "El teléfono es obligatorio")
            @Size(max = 20, message = "El teléfono no debe exceder 20 caracteres")
            String telefono,

            @NotBlank(message = "La contraseña es obligatoria")
            @Size(min = 8, max = 72, message = "La contraseña debe tener entre 8 y 72 caracteres")
            String contrasena
    ) {
    }

    // Credenciales de inicio de sesión
    public record LoginRequest(
            @NotBlank(message = "El correo electrónico es obligatorio")
            @Email(message = "El formato del correo electrónico no es válido")
            String correoElectronico,

            @NotBlank(message = "La contraseña es obligatoria")
            String contrasena
    ) {
    }

    // Vista unificada del perfil y reputación del usuario autenticado
    public record PerfilUsuarioResponse(
            Integer idUsuario,
            String nombreCompleto,
            String correoElectronico,
            String telefono,
            String estadoCuenta,
            List<String> roles,
            BigDecimal trustScore,
            Boolean esIndependiente,
            Integer idCooperativaAdmin
    ) {
    }

    // Respuesta con token JWT y datos de sesión
    public record AuthResponse(
            String token,
            String tipoToken,
            long expiraEnMs,
            PerfilUsuarioResponse usuario
    ) {
    }
}