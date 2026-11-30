package cl.duoc.tickets.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** Muestra quien esta autenticado segun el JWT de Azure AD (util para evidenciar la integracion). */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal Jwt jwt, JwtAuthenticationToken auth) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("subject", jwt.getSubject());
        m.put("issuer", jwt.getIssuer() != null ? jwt.getIssuer().toString() : null);
        m.put("audience", jwt.getAudience());
        m.put("tenantId", jwt.getClaimAsString("tid"));
        m.put("clienteAzp", jwt.getClaimAsString("azp"));
        m.put("usuario", jwt.getClaimAsString("preferred_username"));
        m.put("nombre", jwt.getClaimAsString("name"));
        m.put("emitidoEn", jwt.getIssuedAt());
        m.put("expiraEn", jwt.getExpiresAt());
        m.put("authorities", auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList());
        return m;
    }
}
