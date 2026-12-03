package mx.trazable.gps.core.config.websocket.admin;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mx.trazable.gps.core.config.websocket.records.GpsIdentity;
import mx.trazable.gps.core.config.websocket.records.GpsMonitoringIdentity;
import mx.trazable.gps.model.GpsMonitoringFilter;
import mx.trazable.gps.model.GpsMonitoringResponse;
import mx.trazable.gps.service.GpsMonitoringService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
@RequiredArgsConstructor
public class GpsMonitoringWebSocketHandler
        extends TextWebSocketHandler {

    private static final int MAX_CONCURRENT_SENDS = 32;

    private final ObjectMapper objectMapper;
    private final GpsMonitoringService monitoringService;

    private final Map<String, MonitoringSession> sessions =
            new ConcurrentHashMap<>();

    private final ExecutorService sendExecutor =
            Executors.newVirtualThreadPerTaskExecutor();

    private final Semaphore sendPermits =
            new Semaphore(MAX_CONCURRENT_SENDS);

    @Override
    public void afterConnectionEstablished(
            WebSocketSession session) throws Exception {

        GpsMonitoringIdentity identity =
                (GpsMonitoringIdentity) session.getAttributes()
                        .get("monitoringIdentity");

        // Protección si el interceptor no asignó la identidad.
        if (identity == null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        session.setTextMessageSizeLimit(8192);

        WebSocketSession safeSession =
                new ConcurrentWebSocketSessionDecorator(
                        session,
                        5000,
                        256 * 1024
                );

        sessions.put(
                session.getId(),
                new MonitoringSession(
                        safeSession,
                        identity.orgId()
                )
        );

        log.info(
                "GPS MONITORING CONNECTED | session={} | user={} | org={} | active={}",
                session.getId(),
                identity.userId(),
                identity.orgId(),
                sessions.size()
        );
    }

    @Override
    protected void handleTextMessage(
            WebSocketSession session,
            TextMessage message) throws Exception {

        MonitoringSession context =
                sessions.get(session.getId());

        if (context == null) {

            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }

        GpsMonitoringFilter filter;

        try {

            filter = objectMapper.readValue(
                    message.getPayload(),
                    GpsMonitoringFilter.class
            );

            if (filter == null) {

                throw new IllegalArgumentException(
                        "Filtros inválidos"
                );
            }

        } catch (Exception e) {

            synchronized (context) {

                if (context.session.isOpen()) {

                    context.session.sendMessage(
                            new TextMessage(
                                    objectMapper.writeValueAsString(
                                            Map.of(
                                                    "type", "ERROR",
                                                    "message",
                                                    "Formato de filtros inválido"
                                            )
                                    )
                            )
                    );
                }
            }

            return;
        }

        synchronized (context) {

            if (!context.session.isOpen()) {
                return;
            }

            context.filter = filter;

            // Respuesta inmediata al cambiar los filtros.
            sendSnapshot(context, true);
        }
    }

    /**
     * Programa envíos sin bloquear el scheduler.
     */
    @Scheduled(
            fixedDelayString =
                    "${gps.monitoring.refresh-interval-ms:5000}"
    )
    public void broadcast() {

        sessions.forEach((sessionId, context) -> {

            if (!context.session.isOpen()) {

                sessions.remove(sessionId, context);
                return;
            }

            if (context.filter == null) {
                return;
            }

            /*
             * Evitar múltiples tareas pendientes
             * para una misma conexión.
             */
            if (!context.sending.compareAndSet(false, true)) {
                return;
            }

            /*
             * Si alcanzamos el límite de concurrencia,
             * se reintentará en el siguiente ciclo.
             */
            if (!sendPermits.tryAcquire()) {

                context.sending.set(false);
                return;
            }

            try {

                sendExecutor.execute(() -> {

                    try {

                        synchronized (context) {

                            if (context.session.isOpen() &&
                                    context.filter != null) {

                                sendSnapshot(context, false);
                            }
                        }

                    } catch (Exception e) {

                        log.warn(
                                "GPS MONITORING SEND ERROR | session={}",
                                sessionId,
                                e
                        );

                        cleanup(sessionId);

                    } finally {

                        context.sending.set(false);
                        sendPermits.release();
                    }
                });

            } catch (RuntimeException e) {

                context.sending.set(false);
                sendPermits.release();

                log.warn(
                        "GPS MONITORING EXECUTOR ERROR | session={}",
                        sessionId,
                        e
                );
            }
        });
    }

    /**
     * Envía únicamente cuando cambia la respuesta.
     */
    private void sendSnapshot(
            MonitoringSession context,
            boolean force) throws Exception {

        GpsMonitoringResponse response =
                monitoringService.getPage(
                        context.orgId,
                        context.filter
                );

        if (!force &&
                response.equals(context.lastResponse)) {

            return;
        }

        String json =
                objectMapper.writeValueAsString(response);

        context.session.sendMessage(
                new TextMessage(json)
        );

        context.lastResponse = response;
    }

    @Override
    public void afterConnectionClosed(
            WebSocketSession session,
            CloseStatus status) {

        cleanup(session.getId());
    }

    @Override
    public void handleTransportError(
            WebSocketSession session,
            Throwable exception) {

        cleanup(session.getId());
    }

    private void cleanup(String sessionId) {

        MonitoringSession context =
                sessions.remove(sessionId);

        if (context == null) {
            return;
        }

        try {

            if (context.session.isOpen()) {
                context.session.close();
            }

        } catch (Exception ignored) {
        }

        log.info(
                "GPS MONITORING DISCONNECTED | session={} | active={}",
                sessionId,
                sessions.size()
        );
    }

    @PreDestroy
    public void shutdown() {

        sendExecutor.shutdownNow();

        sessions.keySet()
                .forEach(this::cleanup);
    }

    private static final class MonitoringSession {

        private final WebSocketSession session;
        private final Integer orgId;

        private final AtomicBoolean sending =
                new AtomicBoolean(false);

        private volatile GpsMonitoringFilter filter;

        private GpsMonitoringResponse lastResponse;

        private MonitoringSession(
                WebSocketSession session,
                Integer orgId) {

            this.session = session;
            this.orgId = orgId;
        }
    }
}