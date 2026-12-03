package mx.trazable.gps.core.config.websocket.admin;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mx.trazable.gps.core.config.websocket.records.GpsMonitoringIdentity;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class GpsMonitoringHandshakeInterceptor
        implements HandshakeInterceptor {

    private final GpsMonitoringTokenValidator tokenValidator;

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes) {

        try {

            String token = request.getHeaders()
                    .getFirst("Authorization");

            // Permitir conexiones desde Angular.
            if (token == null || token.isBlank()) {

                token = UriComponentsBuilder
                        .fromUri(request.getURI())
                        .build()
                        .getQueryParams()
                        .getFirst("token");
            }

            GpsMonitoringIdentity identity =
                    tokenValidator.validate(token);

            attributes.put("monitoringIdentity", identity);

            return true;

        } catch (ExpiredJwtException e) {

            log.debug("GPS MONITORING AUTH | Token expirado");

        } catch (JwtException | IllegalArgumentException e) {

            log.debug("GPS MONITORING AUTH | Token inválido");
        }

        response.setStatusCode(HttpStatus.UNAUTHORIZED);

        return false;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Exception exception) {
    }
}