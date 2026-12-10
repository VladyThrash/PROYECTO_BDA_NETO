package mx.uv.neto.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;

// GENERACIÓN Y VALIDACIÓN DE TOKENS JWT (HMAC-SHA256)
@Service
public class JwtService {

    private final SecretKey signingKey;
    private final long expirationMs;

    public JwtService(
            @Value("${neto.jwt.secret}") String secret,
            @Value("${neto.jwt.expiration-ms}") long expirationMs
    ) {
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expirationMs = expirationMs;
    }

    // Emite un token firmado con el identificador numérico y roles del usuario
    public String generarToken(Integer idUsuario, String correoElectronico, List<String> roles) {
        Date ahora = new Date();
        Date expiracion = new Date(ahora.getTime() + expirationMs);

        return Jwts.builder()
                .subject(String.valueOf(idUsuario))
                .claim("correo", correoElectronico)
                .claim("roles", roles)
                .issuedAt(ahora)
                .expiration(expiracion)
                .signWith(signingKey)
                .compact();
    }

    // Verifica firma y vigencia; devuelve null si el token es inválido
    public UsuarioPrincipal extraerPrincipalSiValido(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            Integer idUsuario = Integer.valueOf(claims.getSubject());
            String correo = claims.get("correo", String.class);

            List<?> rawRoles = claims.get("roles", List.class);
            List<String> roles = rawRoles == null
                    ? List.of()
                    : rawRoles.stream().map(String::valueOf).toList();

            return new UsuarioPrincipal(idUsuario, correo, roles);
        } catch (JwtException | IllegalArgumentException ex) {
            return null;
        }
    }

    public long getExpirationMs() {
        return expirationMs;
    }
}