package mx.trazable.gps.core.config.websocket.admin;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import mx.trazable.gps.core.config.websocket.records.GpsMonitoringIdentity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class GpsMonitoringTokenValidator {

    private final JwtParser parser;

    public GpsMonitoringTokenValidator(
            @Value("${gps.monitoring.jwt.secret}") String secret) {

        this.parser = Jwts.parser()
                .verifyWith(
                        Keys.hmacShaKeyFor(
                                Decoders.BASE64.decode(secret)
                        )
                )
                .build();
    }

    public GpsMonitoringIdentity validate(String token) {

        if (token == null || token.isBlank()) {
            throw new JwtException("Token requerido");
        }

        token = token.trim();

        if (token.startsWith("Bearer ")) {
            token = token.substring(7).trim();
        }

        var signed = parser.parseSignedClaims(token);

        if (!"HS256".equals(signed.getHeader().getAlgorithm())) {
            throw new JwtException("Algoritmo inválido");
        }

        Claims claims = signed.getPayload();

        Integer userId = claims.get("userId", Integer.class);
        Integer orgId = claims.get("orgId", Integer.class);

        if (userId == null || userId <= 0 ||
                orgId == null || orgId <= 0 ||
                claims.getExpiration() == null) {

            throw new JwtException("Token inválido");
        }

        return new GpsMonitoringIdentity(userId, orgId);
    }
}