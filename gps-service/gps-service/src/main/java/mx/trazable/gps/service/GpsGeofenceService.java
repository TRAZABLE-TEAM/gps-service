package mx.trazable.gps.service;

import lombok.RequiredArgsConstructor;
import mx.trazable.gps.core.config.GpsDistanceUtils;
import mx.trazable.gps.core.config.websocket.records.GpsQueuedPulse;
import mx.trazable.gps.model.ActiveGpsTracking;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class GpsGeofenceService {

    private final GpsActiveTrackingService activeTrackingService;

    public ActiveGpsTracking detectArrival(GpsQueuedPulse item) {

        var pulse = item.pulse();
        var identity = item.identity();

        ActiveGpsTracking tracking = activeTrackingService.getByPlate(
                identity.orgId(),
                pulse.plate()
        );

        if (tracking == null) {
            return null;
        }

        // Evitar finalizar un viaje diferente al asignado al pulso.
        if (!Objects.equals(
                tracking.appointmentId(),
                pulse.appointmentId()
        )) {
            return null;
        }

        // No finalizar con pulsos anteriores al seguimiento.
        // No finalizar con pulsos anteriores al seguimiento.
        if (tracking.tsCreated() == null ||
                pulse.instant().isBefore(tracking.tsCreated().toInstant())) {
            return null;
        }

        // No finalizar con fechas futuras.
        if (pulse.instant().isAfter(Instant.now().plusSeconds(60))) {
            return null;
        }

        double distance = GpsDistanceUtils.calculateDistance(
                pulse.latitude().doubleValue(),
                pulse.longitude().doubleValue(),
                tracking.lat(),
                tracking.lng()
        );

        return distance <= tracking.radius()
                ? tracking
                : null;
    }
}