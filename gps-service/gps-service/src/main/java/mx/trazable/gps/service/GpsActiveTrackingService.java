package mx.trazable.gps.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mx.trazable.gps.core.config.PlateUtils;
import mx.trazable.gps.model.ActiveGpsTracking;
import mx.trazable.gps.repository.GpsTrackingRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
@RequiredArgsConstructor
public class GpsActiveTrackingService {

    private final GpsTrackingRepository repository;

    private final AtomicReference<Map<String, ActiveGpsTracking>> activeTrackings =
            new AtomicReference<>(Map.of());

    @PostConstruct
    public void initialize() {
        synchronize();
    }

    /**
     * Reconstruye el mapa de seguimientos activos cada 10 segundos.
     * Si ocurre un error, conserva el último mapa válido.
     */
    @Scheduled(fixedDelayString = "${gps.tracking.sync-interval-ms:10000}")
    public synchronized void synchronize() {
        try {

            Map<String, ActiveGpsTracking> newMap = new HashMap<>();
            Set<String> duplicatedKeys = new HashSet<>();

            for (ActiveGpsTracking tracking : repository.findActiveTrackings()) {

                if (!isValid(tracking)) {
                    continue;
                }

                String key = key(tracking.orgId(), tracking.plate());

                if (duplicatedKeys.contains(key)) {
                    continue;
                }

                ActiveGpsTracking previous = newMap.putIfAbsent(key, tracking);

                if (previous != null && !previous.equals(tracking)) {

                    newMap.remove(key);
                    duplicatedKeys.add(key);

                    log.warn(
                            "GPS DUPLICATED TRACKING | key={} | appointments={},{}",
                            key,
                            previous.appointmentId(),
                            tracking.appointmentId()
                    );
                }
            }

            int previousSize = activeTrackings.get().size();

            activeTrackings.set(Map.copyOf(newMap));

            log.debug(
                    "GPS TRACKING SYNCHRONIZED | previous={} | current={}",
                    previousSize,
                    newMap.size()
            );

        } catch (Exception e) {

            log.error(
                    "GPS TRACKING SYNC ERROR | keeping={}",
                    activeTrackings.get().size(),
                    e
            );
        }
    }

    public ActiveGpsTracking getByPlate(Integer orgId, String plate) {

        if (orgId == null || plate == null || plate.isBlank()) {
            return null;
        }

        return activeTrackings.get().get(key(orgId, plate));
    }

    /**
     * Retira únicamente el seguimiento que acaba de finalizar.
     * No elimina un viaje diferente asociado a la misma placa.
     */
    public synchronized void remove(ActiveGpsTracking tracking) {

        if (tracking == null) {
            return;
        }

        String key = key(tracking.orgId(), tracking.plate());

        Map<String, ActiveGpsTracking> currentMap = activeTrackings.get();

        ActiveGpsTracking current = currentMap.get(key);

        if (current == null ||
                !current.trackingId().equals(tracking.trackingId())) {
            return;
        }

        Map<String, ActiveGpsTracking> newMap = new HashMap<>(currentMap);

        newMap.remove(key);

        activeTrackings.set(Map.copyOf(newMap));

        log.info(
                "GPS TRACKING REMOVED | appointment={} | plate={} | active={}",
                tracking.appointmentId(),
                tracking.plate(),
                newMap.size()
        );
    }

    public int count() {
        return activeTrackings.get().size();
    }

    private boolean isValid(ActiveGpsTracking tracking) {

        return tracking != null
                && tracking.trackingId() != null
                && tracking.appointmentId() != null
                && tracking.orgId() != null
                && tracking.plate() != null
                && !PlateUtils.normalize(tracking.plate()).isBlank()
                && tracking.lat() != null
                && tracking.lng() != null
                && Double.isFinite(tracking.lat())
                && Double.isFinite(tracking.lng())
                && tracking.lat() >= -90
                && tracking.lat() <= 90
                && tracking.lng() >= -180
                && tracking.lng() <= 180
                && tracking.radius() != null
                && Double.isFinite(tracking.radius())
                && tracking.radius() > 0
                && "ACTIVE".equals(tracking.status());
    }

    private String key(Integer orgId, String plate) {
        return orgId + ":" + PlateUtils.normalize(plate);
    }
}