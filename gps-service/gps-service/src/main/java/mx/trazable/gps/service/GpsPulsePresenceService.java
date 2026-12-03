package mx.trazable.gps.service;

import mx.trazable.gps.model.ActiveGpsTracking;
import mx.trazable.gps.model.GpsLastPosition;
import mx.trazable.gps.model.GpsPulseDTO;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Service
public class GpsPulsePresenceService {

    private static final long MAX_FUTURE_SECONDS = 60;
    private static final long CLEANUP_GRACE_MS = 60_000;

    private final ConcurrentMap<Integer, GpsLastPosition> positions =
            new ConcurrentHashMap<>();

    /**
     * Registra la última posición válida del seguimiento.
     */
    public void register(
            ActiveGpsTracking tracking,
            GpsPulseDTO pulse) {

        if (tracking == null ||
                tracking.trackingId() == null ||
                tracking.tsCreated() == null ||
                pulse == null ||
                pulse.instant() == null ||
                pulse.latitude() == null ||
                pulse.longitude() == null) {

            return;
        }

        Instant now = Instant.now();

        if (pulse.instant().isBefore(
                tracking.tsCreated().toInstant()) ||

                pulse.instant().isAfter(
                        now.plusSeconds(MAX_FUTURE_SECONDS))) {

            return;
        }

        Timestamp tsPulse = Timestamp.from(pulse.instant());
        Timestamp tsReceived = Timestamp.from(now);

        positions.compute(tracking.trackingId(), (id, previous) -> {

            // No reemplazar una posición con información anterior.
            if (previous != null &&
                    !tsPulse.after(previous.tsPulse())) {

                return previous;
            }

            return new GpsLastPosition(
                    pulse.latitude().doubleValue(),
                    pulse.longitude().doubleValue(),
                    tsPulse,
                    tsReceived
            );
        });
    }

    /**
     * Recupera una posición almacenada en PostgreSQL
     * sin sobrescribir información recibida en tiempo real.
     */
    public void restore(
            Integer trackingId,
            GpsLastPosition position) {

        if (trackingId != null && position != null) {

            positions.putIfAbsent(
                    trackingId,
                    position
            );
        }
    }

    public GpsLastPosition get(Integer trackingId) {

        return trackingId == null
                ? null
                : positions.get(trackingId);
    }

    public void remove(Integer trackingId) {

        if (trackingId != null) {
            positions.remove(trackingId);
        }
    }

    /**
     * Elimina posiciones de seguimientos inactivos.
     *
     * Conserva temporalmente posiciones recientes para reducir
     * conflictos entre los schedulers de sincronización.
     */
    public void retainActive(Set<Integer> activeIds) {

        long cutoff = System.currentTimeMillis()
                - CLEANUP_GRACE_MS;

        positions.forEach((id, position) -> {

            if (activeIds.contains(id)) {
                return;
            }

            Timestamp tsReceived = position.tsReceived();

            if (tsReceived == null ||
                    tsReceived.getTime() < cutoff) {

                positions.remove(id, position);
            }
        });
    }

    public int count() {
        return positions.size();
    }
}