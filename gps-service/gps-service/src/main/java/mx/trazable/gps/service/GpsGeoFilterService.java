package mx.trazable.gps.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import mx.trazable.gps.core.config.GpsDistanceUtils;
import mx.trazable.gps.core.config.PlateUtils;
import mx.trazable.gps.core.config.websocket.records.GpsQueuedPulse;
import mx.trazable.gps.model.GpsPulseDTO;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Service
public class GpsGeoFilterService {

    private static final double MIN_DISTANCE_METERS = 15.0;
    private static final long MAX_INTERVAL_SECONDS = 60;

    private final Cache<String, LastGpsPosition> lastAccepted =
            Caffeine.newBuilder()
                    .maximumSize(10_000)
                    .expireAfterAccess(30, TimeUnit.MINUTES)
                    .build();

    public List<GpsQueuedPulse> filterBatch(List<GpsQueuedPulse> batch) {
        return filterBatch(batch, Set.of());
    }

    public List<GpsQueuedPulse> filterBatch(
            List<GpsQueuedPulse> batch,
            Set<GpsQueuedPulse> forcedPulses) {

        Map<String, LastGpsPosition> pending = new HashMap<>();
        List<GpsQueuedPulse> accepted = new ArrayList<>();

        for (GpsQueuedPulse item : batch) {

            String key = key(item);

            LastGpsPosition previous = pending.containsKey(key)
                    ? pending.get(key)
                    : lastAccepted.getIfPresent(key);

            GpsPulseDTO current = item.pulse();

            boolean forced = forcedPulses.contains(item);

            if (!forced && !shouldSave(current, previous)) {
                continue;
            }

            accepted.add(item);

            if (previous == null ||
                    current.instant().isAfter(previous.instant())) {

                pending.put(key, toPosition(current));
            }
        }

        return accepted;
    }

    public void confirmBatch(List<GpsQueuedPulse> savedBatch) {

        for (GpsQueuedPulse item : savedBatch) {

            String key = key(item);

            LastGpsPosition current = toPosition(item.pulse());

            lastAccepted.asMap().compute(key, (k, previous) -> {

                if (previous == null ||
                        current.instant().isAfter(previous.instant())) {
                    return current;
                }

                return previous;
            });
        }
    }

    public boolean isLatest(GpsQueuedPulse item) {

        LastGpsPosition previous = lastAccepted.getIfPresent(key(item));

        return previous == null ||
                item.pulse().instant().isAfter(previous.instant());
    }

    private boolean shouldSave(
            GpsPulseDTO current,
            LastGpsPosition previous) {

        if (!"LOCATION".equalsIgnoreCase(current.type())) {
            return true;
        }

        if (previous == null) {
            return true;
        }

        if (!current.instant().isAfter(previous.instant())) {
            return false;
        }

        if (!Objects.equals(
                current.appointmentId(),
                previous.appointmentId()
        ) || !Objects.equals(
                current.isIgnition(),
                previous.isIgnition()
        )) {
            return true;
        }

        long elapsed = Duration.between(
                previous.instant(),
                current.instant()
        ).getSeconds();

        double distance = GpsDistanceUtils.calculateDistance(
                previous.latitude(),
                previous.longitude(),
                current.latitude().doubleValue(),
                current.longitude().doubleValue()
        );

        return distance >= MIN_DISTANCE_METERS
                || elapsed >= MAX_INTERVAL_SECONDS;
    }

    private String key(GpsQueuedPulse item) {

        return item.identity().orgId()
                + ":"
                + PlateUtils.normalize(item.pulse().plate());
    }

    private LastGpsPosition toPosition(GpsPulseDTO pulse) {

        return new LastGpsPosition(
                pulse.latitude().doubleValue(),
                pulse.longitude().doubleValue(),
                pulse.instant(),
                pulse.isIgnition(),
                pulse.appointmentId()
        );
    }

    private record LastGpsPosition(
            double latitude,
            double longitude,
            Instant instant,
            Boolean isIgnition,
            Integer appointmentId
    ) {
    }
}