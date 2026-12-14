package mx.trazable.gps.service;


import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mx.trazable.gps.core.config.GpsDistanceUtils;
import mx.trazable.gps.core.config.PlateUtils;
import mx.trazable.gps.model.*;
import mx.trazable.gps.repository.GpsMonitoringRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
@RequiredArgsConstructor
public class GpsMonitoringService {

    private final GpsMonitoringRepository repository;
    private final GpsPulsePresenceService presenceService;

    @Value("${gps.tracking.geofence-radius-meters:500}")
    private double radiusMeters;

    @Value("${gps.monitoring.good-pulse-seconds:60}")
    private long goodPulseSeconds;

    @Value("${gps.monitoring.bad-pulse-seconds:180}")
    private long badPulseSeconds;

    private final AtomicReference<Map<Integer, PreparedAppointment>>
            appointments = new AtomicReference<>(Map.of());

    private final AtomicReference<Map<Integer, OrganizationSnapshot>>
            snapshots = new AtomicReference<>(Map.of());

    private Timestamp calculateEstimatedArrival(Timestamp tsCreated, String duration) {

        if (tsCreated == null || duration == null || duration.isBlank())
            return null;

        try {

            var travelDuration = java.time.Duration.parse("PT" + duration.toUpperCase(java.util.Locale.ROOT));

            if (travelDuration.isNegative())
                return null;

            return Timestamp.from(tsCreated.toInstant().plus(travelDuration));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Caché de cálculos geográficos.
     * Protegida mediante synchronized.
     */
    private final Map<Integer, ProgressState> progressCache =
            new HashMap<>();

    private static final Comparator<GpsMonitoringDTO> PRIORITY =
            Comparator.comparingInt(
                    item -> item.gpsStatus() ? 1 : 0
            );

    private static final Comparator<GpsMonitoringDTO> ASC_ORDER =
            PRIORITY
                    .thenComparingDouble(
                            GpsMonitoringDTO::progressPercentage
                    )
                    .thenComparing(
                            GpsMonitoringDTO::appointmentId
                    );

    private static final Comparator<GpsMonitoringDTO> DESC_ORDER =
            PRIORITY
                    .thenComparing(
                            Comparator.comparingDouble(
                                    GpsMonitoringDTO::progressPercentage
                            ).reversed()
                    )
                    .thenComparing(
                            GpsMonitoringDTO::appointmentId
                    );

    @PostConstruct
    public void initialize() {
        synchronize();
    }

    /**
     * Sincronización administrativa.
     */
    @Scheduled(
            fixedDelayString =
                    "${gps.tracking.sync-interval-ms:10000}"
    )
    public synchronized void synchronize() {

        try {

            List<GpsMonitoringAppointment> loaded =
                    repository.findActiveAppointments();

            Map<Integer, PreparedAppointment> previous =
                    appointments.get();

            Map<Integer, GpsMonitoringAppointment> unique =
                    HashMap.newHashMap(loaded.size());

            Set<Integer> duplicated = new HashSet<>();

            for (GpsMonitoringAppointment item : loaded) {

                var existing = unique.putIfAbsent(
                        item.trackingId(),
                        item
                );

                if (existing != null &&
                        !existing.equals(item)) {

                    duplicated.add(item.trackingId());
                }
            }

            duplicated.forEach(unique::remove);

            if (!duplicated.isEmpty()) {

                log.warn(
                        "GPS MONITORING DUPLICATES | total={}",
                        duplicated.size()
                );
            }

            Map<Integer, PreparedAppointment> current =
                    HashMap.newHashMap(unique.size());

            Set<Integer> missingPositions =
                    new HashSet<>();

            for (GpsMonitoringAppointment item : unique.values()) {

                Integer trackingId = item.trackingId();

                PreparedAppointment existing =
                        previous.get(trackingId);

                if (existing != null &&
                        existing.appointment().equals(item)) {

                    current.put(trackingId, existing);

                } else {

                    current.put(
                            trackingId,
                            prepare(item)
                    );

                    progressCache.remove(trackingId);
                }

                if (existing == null &&
                        presenceService.get(trackingId) == null) {

                    missingPositions.add(trackingId);
                }
            }

            // Recuperación masiva de posiciones.
            if (!missingPositions.isEmpty()) {

                repository.findLastPositions(missingPositions)
                        .forEach(presenceService::restore);
            }

            appointments.set(Map.copyOf(current));

            progressCache.keySet()
                    .retainAll(current.keySet());

            presenceService.retainActive(current.keySet());

            refreshSnapshots();

            log.debug(
                    "GPS MONITORING SYNC | appointments={} | positions={}",
                    current.size(),
                    presenceService.count()
            );

        } catch (Exception e) {

            log.error(
                    "GPS MONITORING SYNC ERROR | keeping={}",
                    appointments.get().size(),
                    e
            );
        }
    }

    /**
     * Genera snapshots compartidos por organización.
     */
    @Scheduled(
            fixedDelayString =
                    "${gps.monitoring.snapshot-interval-ms:5000}"
    )
    public synchronized void refreshSnapshots() {

        try {

            long now = System.currentTimeMillis();

            Map<Integer, List<GpsMonitoringDTO>> grouped =
                    new HashMap<>();

            for (PreparedAppointment prepared :
                    appointments.get().values()) {

                GpsMonitoringDTO dto = toDTO(prepared, now);

                Integer orgId =
                        prepared.appointment().orgId();

                grouped.computeIfAbsent(
                        orgId,
                        key -> new ArrayList<>()
                ).add(dto);
            }

            Map<Integer, OrganizationSnapshot> previous =
                    snapshots.get();

            Map<Integer, OrganizationSnapshot> current =
                    HashMap.newHashMap(grouped.size());

            grouped.forEach((orgId, items) -> {

                items.sort(DESC_ORDER);

                List<GpsMonitoringDTO> desc =
                        List.copyOf(items);

                OrganizationSnapshot existing =
                        previous.get(orgId);

                // Reutilizar snapshot si no cambió.
                if (existing != null &&
                        existing.desc().equals(desc)) {

                    current.put(orgId, existing);
                    return;
                }

                items.sort(ASC_ORDER);

                current.put(
                        orgId,
                        new OrganizationSnapshot(
                                List.copyOf(items),
                                desc
                        )
                );
            });

            snapshots.set(Map.copyOf(current));

        } catch (Exception e) {

            log.error(
                    "GPS MONITORING SNAPSHOT ERROR",
                    e
            );
        }
    }

    /**
     * Filtrado y paginación sin SQL ni cálculos geográficos.
     */
    public GpsMonitoringResponse getPage(
            Integer orgId,
            GpsMonitoringFilter filter) {

        OrganizationSnapshot snapshot =
                snapshots.get().get(orgId);

        if (snapshot == null) {

            return new GpsMonitoringResponse(
                    "SNAPSHOT",
                    filter.page(),
                    filter.size(),
                    0,
                    0,
                    List.of()
            );
        }

        List<GpsMonitoringDTO> source =
                "ASC".equals(filter.order())
                        ? snapshot.asc()
                        : snapshot.desc();

        String plate = filter.plate() == null ||
                filter.plate().isBlank()
                ? null
                : PlateUtils.normalize(filter.plate());

        String freightNo = filter.freightNo() == null ||
                filter.freightNo().isBlank()
                ? null
                : filter.freightNo().trim();

        /*
         * Si no existen filtros, podemos paginar directamente
         * sin recorrer todas las citas de la organización.
         */
        if (filter.plantId() == null &&
                filter.appointmentId() == null &&
                filter.carrierId() == null &&
                filter.hasPulse() == null &&
                plate == null &&
                freightNo == null) {

            return paginate(source, filter);
        }

        long offset =
                (long) filter.page() * filter.size();

        int total = 0;

        List<GpsMonitoringDTO> content =
                new ArrayList<>(filter.size());

        for (GpsMonitoringDTO item : source) {

            if (!matches(item, filter, plate, freightNo)) {
                continue;
            }

            if (total >= offset &&
                    content.size() < filter.size()) {

                content.add(item);
            }

            total++;
        }

        return response(
                filter,
                total,
                content
        );
    }

    private GpsMonitoringResponse paginate(
            List<GpsMonitoringDTO> source,
            GpsMonitoringFilter filter) {

        int total = source.size();

        int from = (int) Math.min(
                (long) filter.page() * filter.size(),
                total
        );

        int to = (int) Math.min(
                (long) from + filter.size(),
                total
        );

        return response(
                filter,
                total,
                source.subList(from, to)
        );
    }

    private GpsMonitoringResponse response(
            GpsMonitoringFilter filter,
            int total,
            List<GpsMonitoringDTO> content) {

        int totalPages = (int) (
                (total + (long) filter.size() - 1)
                        / filter.size()
        );

        return new GpsMonitoringResponse(
                "SNAPSHOT",
                filter.page(),
                filter.size(),
                total,
                totalPages,
                List.copyOf(content)
        );
    }

    private boolean matches(
            GpsMonitoringDTO item,
            GpsMonitoringFilter filter,
            String plate,
            String freightNo) {

        return (filter.plantId() == null ||
                Objects.equals(
                        filter.plantId(),
                        item.plantId()
                ))

                && (filter.appointmentId() == null ||
                Objects.equals(
                        filter.appointmentId(),
                        item.appointmentId()
                ))

                && (filter.carrierId() == null ||
                Objects.equals(
                        filter.carrierId(),
                        item.carrierId()
                ))

                && (filter.hasPulse() == null ||
                item.gpsStatus() == filter.hasPulse())

                && (plate == null ||
                (item.plate() != null &&
                        item.plate().contains(plate)))

                && (freightNo == null ||
                (item.freightNo() != null &&
                        item.freightNo().contains(freightNo)));
    }

    /**
     * Precalcula información que no cambia durante el viaje.
     */
    private PreparedAppointment prepare(
            GpsMonitoringAppointment item) {

        double initialDistance = 0.0;

        boolean validDestination = validCoordinates(
                item.destinationLat(),
                item.destinationLng()
        );

        if (validDestination &&
                validCoordinates(
                        item.originLat(),
                        item.originLng()
                )) {

            initialDistance =
                    GpsDistanceUtils.calculateDistance(
                            item.originLat(),
                            item.originLng(),
                            item.destinationLat(),
                            item.destinationLng()
                    );
        }

        String plate = item.plate() == null
                ? null
                : PlateUtils.normalize(item.plate());

        return new PreparedAppointment(
                item,
                plate,
                initialDistance,
                validDestination
        );
    }

    private GpsMonitoringDTO toDTO(
            PreparedAppointment prepared,
            long now) {

        GpsMonitoringAppointment item =
                prepared.appointment();

        GpsLastPosition position =
                presenceService.get(item.trackingId());

        String pulseStatus = "NO_SIGNAL";

        boolean gpsStatus = false;

        Timestamp tsLastPulse = null;

        if (position != null) {

            tsLastPulse = position.tsPulse();

            if (position.tsReceived() == null) {

                // Posición recuperada de PostgreSQL.
                pulseStatus = "BAD";

            } else {

                long seconds = Math.max(
                        age(position.tsReceived(), now),
                        age(position.tsPulse(), now)
                );

                if (seconds <= goodPulseSeconds) {

                    pulseStatus = "GOOD";
                    gpsStatus = true;

                } else if (seconds <= badPulseSeconds) {

                    pulseStatus = "MEDIUM";
                    gpsStatus = true;

                } else {

                    pulseStatus = "BAD";
                }
            }
        }

        ProgressState progress =
                resolveProgress(prepared, position);

        return new GpsMonitoringDTO(
                item.appointmentId(),
                item.driverName(),
                prepared.normalizedPlate(),
                item.carrierId(),
                item.carrierName(),
                item.plantId(),
                item.origin(),
                item.destination(),
                item.direction(),
                item.freightNo(), // NUEVO
                item.destinationType(),
                item.appointmentType(),
                gpsStatus,
                pulseStatus,
                progress.percentage(),
                progress.remainingDistance(),
                item.tsCreated(),
                tsLastPulse,
                calculateEstimatedArrival(
                        item.tsCreated(),
                        item.duration()
                )
        );
    }

    /**
     * Recalcula la distancia únicamente cuando
     * cambian las coordenadas.
     */
    private ProgressState resolveProgress(
            PreparedAppointment prepared,
            GpsLastPosition position) {

        Integer trackingId =
                prepared.appointment().trackingId();

        ProgressState previous =
                progressCache.get(trackingId);

        if (!prepared.validDestination()) {
            return ProgressState.EMPTY;
        }

        // Conservar el último progreso conocido.
        if (position == null) {

            return previous != null
                    ? previous
                    : ProgressState.EMPTY;
        }

        if (previous != null &&
                Double.compare(
                        previous.latitude(),
                        position.latitude()
                ) == 0 &&
                Double.compare(
                        previous.longitude(),
                        position.longitude()
                ) == 0) {

            return previous;
        }

        GpsMonitoringAppointment item =
                prepared.appointment();

        double remaining =
                GpsDistanceUtils.calculateDistance(
                        position.latitude(),
                        position.longitude(),
                        item.destinationLat(),
                        item.destinationLng()
                );

        double percentage = calculateProgress(
                prepared.initialDistance(),
                remaining
        );

        ProgressState current = new ProgressState(
                position.latitude(),
                position.longitude(),
                round(percentage),
                round(remaining)
        );

        progressCache.put(trackingId, current);

        return current;
    }

    private double calculateProgress(
            double initialDistance,
            double remainingDistance) {

        if (remainingDistance <= radiusMeters) {
            return 100.0;
        }

        if (initialDistance <= radiusMeters) {
            return 0.0;
        }

        double progress = (
                1.0 - (
                        (remainingDistance - radiusMeters)
                                / (initialDistance - radiusMeters)
                )
        ) * 100.0;

        return Math.max(
                0.0,
                Math.min(100.0, progress)
        );
    }

    private long age(
            Timestamp timestamp,
            long now) {

        return timestamp == null
                ? Long.MAX_VALUE
                : Math.max(
                0,
                (now - timestamp.getTime()) / 1000
        );
    }

    private boolean validCoordinates(
            Double lat,
            Double lng) {

        return lat != null
                && lng != null
                && Double.isFinite(lat)
                && Double.isFinite(lng)
                && lat >= -90
                && lat <= 90
                && lng >= -180
                && lng <= 180;
    }

    private double round(double value) {

        return Math.round(value * 100.0) / 100.0;
    }

    private record PreparedAppointment(
            GpsMonitoringAppointment appointment,
            String normalizedPlate,
            double initialDistance,
            boolean validDestination
    ) {
    }

    private record OrganizationSnapshot(
            List<GpsMonitoringDTO> asc,
            List<GpsMonitoringDTO> desc
    ) {
    }

    private record ProgressState(
            double latitude,
            double longitude,
            double percentage,
            Double remainingDistance
    ) {

        private static final ProgressState EMPTY =
                new ProgressState(
                        Double.NaN,
                        Double.NaN,
                        0.0,
                        null
                );
    }
}