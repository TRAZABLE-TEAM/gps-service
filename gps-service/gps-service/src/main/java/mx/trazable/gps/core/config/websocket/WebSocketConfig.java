package mx.trazable.gps.core.config.websocket;

import lombok.RequiredArgsConstructor;
import mx.trazable.gps.core.config.websocket.admin.GpsMonitoringHandshakeInterceptor;
import mx.trazable.gps.core.config.websocket.admin.GpsWebSocketHandler;
import mx.trazable.gps.core.config.websocket.admin.GpsMonitoringWebSocketHandler;
import mx.trazable.gps.core.config.websocket.validationsJwt.GpsHandshakeInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final GpsWebSocketHandler gpsWebSocketHandler;
    private final GpsHandshakeInterceptor gpsHandshakeInterceptor;

    private final GpsMonitoringWebSocketHandler gpsMonitoringWebSocketHandler;
    private final GpsMonitoringHandshakeInterceptor gpsMonitoringHandshakeInterceptor;

    @Value("${gps.monitoring.allowed-origins:http://localhost:4200}")
    private String[] monitoringAllowedOrigins;

    @Override
    public void registerWebSocketHandlers(
            WebSocketHandlerRegistry registry) {

        // Recepción de pulsos de proveedores GPS.
        registry.addHandler(
                        gpsWebSocketHandler,
                        "/ws/gps"
                )
                .addInterceptors(gpsHandshakeInterceptor)
                .setAllowedOrigins("*");

        // Monitoreo de usuarios autenticados en BETI.
        registry.addHandler(
                        gpsMonitoringWebSocketHandler,
                        "/ws/monitoring"
                )
                .addInterceptors(gpsMonitoringHandshakeInterceptor)
                .setAllowedOrigins(monitoringAllowedOrigins);
    }
}