package mx.uv.neto.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mx.uv.neto.dto.AuthDtos.AuthResponse;
import mx.uv.neto.dto.AuthDtos.LoginRequest;
import mx.uv.neto.dto.AuthDtos.PerfilUsuarioResponse;
import mx.uv.neto.dto.AuthDtos.RegistroProductorRequest;
import mx.uv.neto.security.JwtService;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Values;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// GESTIÓN DE IDENTIDAD, RESOLUCIÓN DE ROLES Y SINCRONIZACIÓN CON NEO4J
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final JdbcClient jdbcClient;
    private final Driver neo4jDriver;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    // Registra un productor en PostgreSQL (tipo compuesto) y proyecta su nodo
    @Transactional
    public AuthResponse registrarProductor(RegistroProductorRequest req) {
        Long existentes = jdbcClient.sql("""
                SELECT COUNT(*)
                FROM usuario
                WHERE LOWER(correo_electronico) = LOWER(:correo)
                """)
                .param("correo", req.correoElectronico().trim())
                .query(Long.class)
                .single();

        if (existentes > 0) {
            throw new IllegalArgumentException("El correo electrónico ya está registrado en NETO.");
        }

        String hash = passwordEncoder.encode(req.contrasena());
        String apellidoMaterno = (req.apellidoMaterno() == null || req.apellidoMaterno().isBlank())
                ? null
                : req.apellidoMaterno().trim();

        // Inserción usando el tipo compuesto nombre_completo_type y el ENUM estado_cuenta_enum
        Integer idUsuario = jdbcClient.sql("""
                INSERT INTO usuario (
                    nombre_usuario,
                    correo_electronico,
                    telefono,
                    contrasena_hash,
                    estado_cuenta
                )
                VALUES (
                    ROW(:nombre, :apellidoPaterno, :apellidoMaterno)::nombre_completo_type,
                    :correo,
                    :telefono,
                    :hash,
                    CAST('activo' AS estado_cuenta_enum)
                )
                RETURNING id_usuario
                """)
                .param("nombre", req.nombre().trim())
                .param("apellidoPaterno", req.apellidoPaterno().trim())
                .param("apellidoMaterno", apellidoMaterno)
                .param("correo", req.correoElectronico().trim().toLowerCase())
                .param("telefono", req.telefono().trim())
                .param("hash", hash)
                .query(Integer.class)
                .single();

        // Alta en la subclase producer con trust_score inicial base (0.0100)
        jdbcClient.sql("""
                INSERT INTO producer (id_usuario, trust_score, es_independiente)
                VALUES (:idUsuario, 0.0100, TRUE)
                """)
                .param("idUsuario", idUsuario)
                .update();

        String nombreCompleto = formatearNombreCompleto(req.nombre(), req.apellidoPaterno(), apellidoMaterno);

        // Proyección idempotente del nodo (:Productor) en Neo4j para futuros avales
        proyectarNodoProductorNeo4j(idUsuario, nombreCompleto);

        PerfilUsuarioResponse perfil = construirPerfil(idUsuario);
        String token = jwtService.generarToken(idUsuario, perfil.correoElectronico(), perfil.roles());

        return new AuthResponse(token, "Bearer", jwtService.getExpirationMs(), perfil);
    }

    // Valida credenciales y construye el token con los roles efectivos del usuario
    @Transactional(readOnly = true)
    public AuthResponse autenticar(LoginRequest req) {
        UsuarioCredencialRow row = jdbcClient.sql("""
                SELECT
                    id_usuario,
                    correo_electronico,
                    contrasena_hash,
                    estado_cuenta::text AS estado_cuenta
                FROM usuario
                WHERE LOWER(correo_electronico) = LOWER(:correo)
                """)
                .param("correo", req.correoElectronico().trim())
                .query((rs, rowNum) -> new UsuarioCredencialRow(
                        rs.getInt("id_usuario"),
                        rs.getString("correo_electronico"),
                        rs.getString("contrasena_hash"),
                        rs.getString("estado_cuenta")
                ))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("Credenciales inválidas."));

        if (!passwordEncoder.matches(req.contrasena(), row.contrasenaHash())) {
            throw new IllegalArgumentException("Credenciales inválidas.");
        }

        if (!"activo".equalsIgnoreCase(row.estadoCuenta())) {
            throw new IllegalStateException("La cuenta se encuentra en estado: " + row.estadoCuenta());
        }

        PerfilUsuarioResponse perfil = construirPerfil(row.idUsuario());
        String token = jwtService.generarToken(row.idUsuario(), perfil.correoElectronico(), perfil.roles());

        return new AuthResponse(token, "Bearer", jwtService.getExpirationMs(), perfil);
    }

    // Resuelve atributos compuestos y jerarquía de roles (SYS_ADMIN, COOP_ADMIN, PRODUCER)
    @Transactional(readOnly = true)
    public PerfilUsuarioResponse construirPerfil(Integer idUsuario) {
        UsuarioBaseRow base = jdbcClient.sql("""
                SELECT
                    id_usuario,
                    (nombre_usuario).nombre AS nombre,
                    (nombre_usuario).apellido_paterno AS apellido_paterno,
                    (nombre_usuario).apellido_materno AS apellido_materno,
                    correo_electronico,
                    telefono,
                    estado_cuenta::text AS estado_cuenta
                FROM usuario
                WHERE id_usuario = :idUsuario
                """)
                .param("idUsuario", idUsuario)
                .query((rs, rowNum) -> new UsuarioBaseRow(
                        rs.getInt("id_usuario"),
                        rs.getString("nombre"),
                        rs.getString("apellido_paterno"),
                        rs.getString("apellido_materno"),
                        rs.getString("correo_electronico"),
                        rs.getString("telefono"),
                        rs.getString("estado_cuenta")
                ))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("Usuario no encontrado."));

        List<String> roles = new ArrayList<>();

        // Verificar rol de administrador del sistema
        boolean esSysAdmin = jdbcClient.sql("SELECT COUNT(*) FROM sys_admin WHERE id_usuario = :id")
                .param("id", idUsuario)
                .query(Long.class)
                .single() > 0;
        if (esSysAdmin) {
            roles.add("SYS_ADMIN");
        }

        // Verificar rol de directivo activo de cooperativa
        Integer idCoopAdmin = jdbcClient.sql("""
                SELECT id_cooperativa
                FROM coop_admin
                WHERE id_usuario = :id AND estado_facultad_admin = TRUE
                """)
                .param("id", idUsuario)
                .query(Integer.class)
                .optional()
                .orElse(null);
        if (idCoopAdmin != null) {
            roles.add("COOP_ADMIN");
        }

        // Verificar rol de productor y métricas de reputación
        ProducerRow prodRow = jdbcClient.sql("""
                SELECT trust_score, es_independiente
                FROM producer
                WHERE id_usuario = :id
                """)
                .param("id", idUsuario)
                .query((rs, rowNum) -> new ProducerRow(
                        rs.getBigDecimal("trust_score"),
                        rs.getBoolean("es_independiente")
                ))
                .optional()
                .orElse(null);

        BigDecimal trustScore = null;
        Boolean esIndependiente = null;
        if (prodRow != null) {
            roles.add("PRODUCER");
            trustScore = prodRow.trustScore();
            esIndependiente = prodRow.esIndependiente();
        }

        String nombreCompleto = formatearNombreCompleto(
                base.nombre(),
                base.apellidoPaterno(),
                base.apellidoMaterno()
        );

        return new PerfilUsuarioResponse(
                base.idUsuario(),
                nombreCompleto,
                base.correoElectronico(),
                base.telefono(),
                base.estadoCuenta(),
                List.copyOf(roles),
                trustScore,
                esIndependiente,
                idCoopAdmin
        );
    }

    // Proyecta el nodo del productor en Neo4j manteniendo sincronía políglota
    private void proyectarNodoProductorNeo4j(Integer idUsuario, String nombreCompleto) {
        try (var session = neo4jDriver.session()) {
            session.run("""
                    MERGE (p:Productor {id_usuario: $idUsuario})
                    SET p.nombre = $nombre,
                        p.es_independiente = true,
                        p.trust_score = 0.01
                    """, Values.parameters(
                    "idUsuario", idUsuario,
                    "nombre", nombreCompleto
            ));
        } catch (Exception ex) {
            log.warn("No se pudo proyectar el nodo Productor {} en Neo4j: {}", idUsuario, ex.getMessage());
        }
    }

    private String formatearNombreCompleto(String nombre, String paterno, String materno) {
        return Stream.of(nombre, paterno, materno)
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(" "));
    }

    private record UsuarioCredencialRow(
            Integer idUsuario,
            String correoElectronico,
            String contrasenaHash,
            String estadoCuenta
    ) {
    }

    private record UsuarioBaseRow(
            Integer idUsuario,
            String nombre,
            String apellidoPaterno,
            String apellidoMaterno,
            String correoElectronico,
            String telefono,
            String estadoCuenta
    ) {
    }

    private record ProducerRow(
            BigDecimal trustScore,
            Boolean esIndependiente
    ) {
    }
}