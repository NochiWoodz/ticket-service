package cl.duoc.tickets.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Spring Security como OAuth2 Resource Server.
 *
 * Cada llamada a /api/** debe traer "Authorization: Bearer <JWT>" emitido por Azure AD.
 * Spring valida: firma (claves publicas JWKS de Azure AD), expiracion (exp/nbf),
 * emisor (iss = https://login.microsoftonline.com/{tenant}/v2.0) y audiencia (aud = Client ID de la API).
 *
 * Esta validacion se hace AUNQUE el API Gateway ya haya validado el token (defensa en profundidad):
 * si alguien llama directo a la EC2 saltandose el Gateway, igual es rechazado.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /** App roles definidos en Azure AD B2C (claim "roles" del JWT). */
    public static final String ROL_DESCARGA = "Tickets.Descarga";
    public static final String ROL_GESTION = "Tickets.ReadWrite";

    private final ObjectMapper objectMapper;

    public SecurityConfig(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            // API REST stateless con tokens: no hay sesion ni cookies, CSRF no aplica
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Solo el health check queda publico (lo usan el pipeline y el balanceo)
                .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                // Rol 1 (Tickets.Descarga): SOLO puede usar los endpoints de descarga de tickets.
                // Rol 2 (Tickets.ReadWrite): gestion completa (tambien puede descargar).
                .requestMatchers(HttpMethod.GET, "/api/tickets/*/descargar", "/api/tickets/descargar")
                    .hasAnyRole(ROL_DESCARGA, ROL_GESTION)
                // Cualquier token valido puede consultar sus propios claims
                .requestMatchers(HttpMethod.GET, "/api/auth/me").authenticated()
                // Todo el resto de endpoints de negocio exige el rol de gestion
                .requestMatchers("/api/**").hasRole(ROL_GESTION)
                .anyRequest().denyAll())
            .oauth2ResourceServer(oauth -> oauth
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                .authenticationEntryPoint((req, res, ex) ->
                        error(res, HttpServletResponse.SC_UNAUTHORIZED, "Token JWT ausente, invalido o expirado", req.getRequestURI()))
                .accessDeniedHandler((req, res, ex) ->
                        error(res, HttpServletResponse.SC_FORBIDDEN, "El token no tiene permisos para este recurso", req.getRequestURI())))
            .exceptionHandling(e -> e
                .authenticationEntryPoint((req, res, ex) ->
                        error(res, HttpServletResponse.SC_UNAUTHORIZED, "Se requiere autenticacion (Bearer token de Azure AD)", req.getRequestURI())));
        return http.build();
    }

    /**
     * Convierte los claims de Azure AD en authorities de Spring:
     *   "scp"   (permisos delegados, flujo de usuario)   -> SCOPE_xxx
     *   "roles" (app roles, flujo client credentials)    -> ROLE_xxx
     */
    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter conv = new JwtAuthenticationConverter();
        conv.setJwtGrantedAuthoritiesConverter(SecurityConfig::authorities);
        // Nombre del principal: usuario (preferred_username) o la aplicacion cliente (azp / appid)
        conv.setPrincipalClaimName("sub");
        return conv;
    }

    public static Collection<GrantedAuthority> authorities(Jwt jwt) {
        List<GrantedAuthority> out = new ArrayList<>();
        String scp = jwt.getClaimAsString("scp");
        if (scp != null) {
            for (String s : scp.split(" ")) if (!s.isBlank()) out.add(new SimpleGrantedAuthority("SCOPE_" + s));
        }
        List<String> roles = jwt.getClaimAsStringList("roles");
        if (roles != null) roles.forEach(r -> out.add(new SimpleGrantedAuthority("ROLE_" + r)));
        return out;
    }

    private void error(HttpServletResponse res, int status, String mensaje, String ruta) throws java.io.IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", LocalDateTime.now().toString());
        body.put("status", status);
        body.put("error", status == 401 ? "Unauthorized" : "Forbidden");
        body.put("mensaje", mensaje);
        body.put("ruta", ruta);
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        if (status == 401) res.setHeader("WWW-Authenticate", "Bearer");
        objectMapper.writeValue(res.getOutputStream(), body);
    }
}
