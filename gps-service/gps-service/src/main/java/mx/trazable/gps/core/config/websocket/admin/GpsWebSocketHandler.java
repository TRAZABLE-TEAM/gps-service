package mx.trazable.gps.core.config.websocket.admin;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import mx.trazable.gps.core.config.PlateUtils;
import mx.trazable.gps.core.config.websocket.GpsIngestionService;
import mx.trazable.gps.core.config.websocket.records.GpsIdentity;
import mx.trazable.gps.model.ActiveGpsTracking;
import mx.trazable.gps.model.GpsPulseDTO;
import mx.trazable.gps.service.GpsActiveTrackingService;
import mx.trazable.gps.service.GpsPulsePresenceService;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;

@Component
@Log4j2
@RequiredArgsConstructor
public class GpsWebSocketHandler extends TextWebSocketHandler {

    private static final long MIN_INTERVAL_NANOS =
            TimeUnit.SECONDS.toNanos(3);

    private static final BigDecimal MIN_LATITUDE =
            BigDecimal.valueOf(-90);

    private static final BigDecimal MAX_LATITUDE =
            BigDecimal.valueOf(90);

    private static final BigDecimal MIN_LONGITUDE =
            BigDecimal.valueOf(-180);

    private static final BigDecimal MAX_LONGITUDE =
            BigDecimal.valueOf(180);

    private static final CloseStatus SERVER_OVERLOADED =
            new CloseStatus(1013, "Server overloaded");

    private final GpsPulsePresenceService gpsPulsePresenceService;
    private final SessionManager sessionManager;
    private final GpsIngestionService ingestionService;
    private final ObjectMapper objectMapper;
    private final GpsActiveTrackingService gpsActiveTrackingService;

    /**
     * Control de frecuencia por seguimiento activo.
     */
    private final Cache<Integer, Long> lastReceived =
            Caffeine.newBuilder()
                    .maximumSize(10_000)
                    .expireAfterAccess(30, TimeUnit.MINUTES)
                    .build();

    @Override
    public void afterConnectionEstablished(
            WebSocketSession session) throws Exception {

        GpsIdentity identity = identity(session);

        if (identity == null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        session.setTextMessageSizeLimit(65536);

        sessionManager.register(session.getId(), session);

        log.info(
                "GPS CONNECTED | session={} | supplier={} | carrier={} | active={}",
                session.getId(),
                identity.supplierGpsId(),
                identity.carrierId(),
                sessionManager.getActiveConnections()
        );
    }

    @Override
    protected void handleTextMessage(
            WebSocketSession session,
            TextMessage message) throws Exception {

        GpsIdentity identity = identity(session);

        if (identity == null ||
                !sessionManager.isCurrent(session.getId(), session)) {

            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        GpsPulseDTO pulse;

        try {

            pulse = objectMapper.readValue(
                    message.getPayload(),
                    GpsPulseDTO.class
            );

        } catch (Exception e) {

            log.warn(
                    "GPS INVALID JSON | session={}",
                    session.getId()
            );

            session.close(CloseStatus.BAD_DATA);
            return;
        }

        if (!isValid(pulse)) {

            log.warn(
                    "GPS INVALID PULSE | session={}",
                    session.getId()
            );

            session.close(CloseStatus.BAD_DATA);
            return;
        }

        String plate = PlateUtils.normalize(pulse.plate());

        if (plate == null || plate.isBlank()) {
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        ActiveGpsTracking tracking =
                gpsActiveTrackingService.getByPlate(
                        identity.orgId(),
                        plate
                );

        if (tracking == null) {
            return;
        }

        /*
         * Actualizar la presencia GPS independientemente
         * del filtro de frecuencia y persistencia.
         */
        gpsPulsePresenceService.register(tracking, pulse);

        /*
         * Limitar el procesamiento a un pulso cada
         * tres segundos por seguimiento activo.
         */
        Integer trackingId = tracking.trackingId();

        long now = System.nanoTime();

        if (!allowPulse(trackingId, now)) {
            return;
        }

        /*
         * El appointmentId se obtiene del seguimiento activo,
         * nunca del mensaje enviado por el proveedor.
         */
        GpsPulseDTO enrichedPulse = new GpsPulseDTO(
                pulse.messageId(),
                pulse.imei(),
                plate,
                pulse.latitude(),
                pulse.longitude(),
                pulse.instant(),
                pulse.isIgnition(),
                pulse.type(),
                tracking.appointmentId(),
                pulse.additionalData()
        );

        if (!ingestionService.enqueue(identity, enrichedPulse)) {

            lastReceived.asMap().remove(trackingId, now);

            log.warn(
                    "GPS QUEUE FULL | plate={} | org={}",
                    plate,
                    identity.orgId()
            );

            session.close(SERVER_OVERLOADED);
        }
    }

    /**
     * Control de frecuencia atómico por seguimiento.
     */
    private boolean allowPulse(
            Integer trackingId,
            long now) {

        var map = lastReceived.asMap();

        Long previous = map.putIfAbsent(trackingId, now);

        if (previous == null) {
            return true;
        }

        if (now - previous < MIN_INTERVAL_NANOS) {
            return false;
        }

        return map.replace(trackingId, previous, now);
    }

    /**
     * Validación de los campos mínimos del pulso.
     */
    private boolean isValid(GpsPulseDTO pulse) {

        if (pulse == null ||
                pulse.plate() == null ||
                pulse.plate().isBlank() ||
                pulse.instant() == null ||
                pulse.latitude() == null ||
                pulse.longitude() == null) {

            return false;
        }

        return pulse.latitude().compareTo(MIN_LATITUDE) >= 0
                && pulse.latitude().compareTo(MAX_LATITUDE) <= 0
                && pulse.longitude().compareTo(MIN_LONGITUDE) >= 0
                && pulse.longitude().compareTo(MAX_LONGITUDE) <= 0;
    }

    private GpsIdentity identity(WebSocketSession session) {

        return (GpsIdentity) session.getAttributes()
                .get("gpsIdentity");
    }

    private void cleanup(WebSocketSession session) {

        sessionManager.remove(session.getId(), session);
    }

    @Override
    public void afterConnectionClosed(
            WebSocketSession session,
            CloseStatus status) {

        cleanup(session);

        log.info(
                "GPS DISCONNECTED | session={} | status={} | active={}",
                session.getId(),
                status,
                sessionManager.getActiveConnections()
        );
    }

    @Override
    public void handleTransportError(
            WebSocketSession session,
            Throwable exception) throws Exception {

        log.warn(
                "GPS TRANSPORT ERROR | session={} | error={}",
                session.getId(),
                exception.getMessage()
        );

        cleanup(session);

        if (session.isOpen()) {
            session.close(CloseStatus.SERVER_ERROR);
        }
    }
}