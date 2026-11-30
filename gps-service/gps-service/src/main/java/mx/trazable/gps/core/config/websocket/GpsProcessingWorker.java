package mx.trazable.gps.core.config.websocket;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import mx.trazable.gps.core.config.PlateUtils;
import mx.trazable.gps.core.config.sse.GpsSseBroadcaster;
import mx.trazable.gps.core.config.websocket.records.GpsQueuedPulse;
import mx.trazable.gps.model.ActiveGpsTracking;
import mx.trazable.gps.service.GpsActiveTrackingService;
import mx.trazable.gps.service.GpsGeofenceService;
import mx.trazable.gps.service.GpsGeoFilterService;
import mx.trazable.gps.service.GpsPersistenceService;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Component
@Log4j2
@RequiredArgsConstructor
public class GpsProcessingWorker {

    private static final int BATCH_SIZE = 100;
    private static final long POLL_TIMEOUT_MS = 250;
    private static final long MAX_RETRY_DELAY_MS = 30_000;
    private static final long SHUTDOWN_TIMEOUT_MS = 30_000;

    private final GpsIngestionService ingestionService;
    private final GpsPersistenceService persistenceService;
    private final GpsGeoFilterService geoFilterService;
    private final GpsGeofenceService geofenceService;
    private final GpsActiveTrackingService activeTrackingService;
    private final GpsSseBroadcaster sseBroadcaster;

    private volatile boolean running = true;

    private Thread worker;

    @PostConstruct
    public void start() {

        worker = new Thread(this::process, "GPS-WORKER");
        worker.start();

        log.info("GPS WORKER STARTED");
    }

    private void process() {

        List<GpsQueuedPulse> pendingBatch = null;

        int retries = 0;

        while (running
                || pendingBatch != null
                || ingestionService.getQueueSize() > 0) {

            try {

                if (pendingBatch == null) {

                    GpsQueuedPulse first = ingestionService
                            .getQueue()
                            .poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);

                    if (first == null) {
                        continue;
                    }

                    pendingBatch = new ArrayList<>(BATCH_SIZE);
                    pendingBatch.add(first);

                    ingestionService.getQueue()
                            .drainTo(pendingBatch, BATCH_SIZE - 1);
                }

                // Detectar llegadas antes del filtro de desplazamiento.
                Map<Integer, ActiveGpsTracking> arrivals = new HashMap<>();

                Set<GpsQueuedPulse> forcedPulses = new HashSet<>();

                Map<String, Instant> latestInBatch = new HashMap<>();

                List<GpsQueuedPulse> eligibleBatch = new ArrayList<>();

                for (GpsQueuedPulse item : pendingBatch) {

                    var pulse = item.pulse();

                    ActiveGpsTracking current =
                            activeTrackingService.getByPlate(
                                    item.identity().orgId(),
                                    pulse.plate()
                            );

                    // Descartar pulsos de seguimientos que ya no están activos.
                    if (current == null ||
                            !current.appointmentId().equals(
                                    pulse.appointmentId()
                            )) {
                        continue;
                    }

                    // No procesar pulsos posteriores a una llegada
                    // detectada dentro del mismo lote.
                    if (arrivals.containsKey(current.trackingId())) {
                        continue;
                    }

                    eligibleBatch.add(item);

                    String key = item.identity().orgId()
                            + ":"
                            + PlateUtils.normalize(pulse.plate());

                    Instant previous = latestInBatch.get(key);

                    boolean latest = previous == null ||
                            pulse.instant().isAfter(previous);

                    if (latest) {
                        latestInBatch.put(key, pulse.instant());
                    }

                    if (!latest || !geoFilterService.isLatest(item)) {
                        continue;
                    }

                    ActiveGpsTracking arrival =
                            geofenceService.detectArrival(item);

                    if (arrival == null) {
                        continue;
                    }

                    arrivals.put(arrival.trackingId(), arrival);
                    forcedPulses.add(item);
                }

                // Aplicar filtro conservando los pulsos de llegada.
                List<GpsQueuedPulse> filteredBatch =
                        geoFilterService.filterBatch(
                                eligibleBatch,
                                forcedPulses
                        );

                List<ActiveGpsTracking> finished = List.of();

                if (!filteredBatch.isEmpty()) {

                    // Persistir pulsos y finalizar seguimientos
                    // dentro de una misma transacción.
                    finished = persistenceService.saveBatch(
                            filteredBatch,
                            arrivals.values()
                    );
                }

                int received = pendingBatch.size();

                // La transacción ya terminó correctamente.
                // No volver a persistir este lote.
                pendingBatch = null;
                retries = 0;

                try {

                    geoFilterService.confirmBatch(filteredBatch);

                } catch (Exception e) {

                    log.error("GPS CACHE CONFIRM ERROR", e);
                }

                // Retirar seguimientos después del commit.
                for (ActiveGpsTracking tracking : finished) {

                    activeTrackingService.remove(tracking);

                    log.info(
                            "GPS TRACKING FINISHED | tracking={} | appointment={} | plate={} | org={}",
                            tracking.trackingId(),
                            tracking.appointmentId(),
                            tracking.plate(),
                            tracking.orgId()
                    );
                }

                // Si SSE falla, no volver a guardar los pulsos.
                if (!filteredBatch.isEmpty()) {

                    try {

                        sseBroadcaster.broadcast(filteredBatch);

                    } catch (Exception e) {

                        log.error("GPS SSE BROADCAST ERROR", e);
                    }
                }

                log.info(
                        "GPS FILTER | received={} | saved={} | discarded={} | finished={} | queue={}",
                        received,
                        filteredBatch.size(),
                        received - filteredBatch.size(),
                        finished.size(),
                        ingestionService.getQueueSize()
                );

            } catch (InterruptedException e) {

                if (!running) {
                    break;
                }

            } catch (Exception e) {

                retries++;

                long delay = Math.min(
                        1000L * (1L << Math.min(retries - 1, 5)),
                        MAX_RETRY_DELAY_MS
                );

                log.error(
                        "GPS SAVE ERROR | attempt={} | pending={} | retryIn={}ms",
                        retries,
                        pendingBatch != null ? pendingBatch.size() : 0,
                        delay,
                        e
                );

                try {

                    Thread.sleep(delay);

                } catch (InterruptedException interrupted) {

                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        if (pendingBatch != null) {

            log.error(
                    "GPS UNSAVED RECORDS | count={}",
                    pendingBatch.size()
            );
        }

        log.info("GPS WORKER STOPPED");
    }

    @PreDestroy
    public void stop() {

        running = false;

        if (worker == null) {
            return;
        }

        try {

            worker.join(SHUTDOWN_TIMEOUT_MS);

            if (worker.isAlive()) {

                log.warn("GPS WORKER SHUTDOWN TIMEOUT");
                worker.interrupt();
            }

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();
            worker.interrupt();
        }
    }
}