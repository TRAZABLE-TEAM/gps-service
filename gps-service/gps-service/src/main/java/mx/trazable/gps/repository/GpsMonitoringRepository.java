package mx.trazable.gps.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import mx.trazable.gps.model.GpsLastPosition;
import mx.trazable.gps.model.GpsMonitoringAppointment;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
public class GpsMonitoringRepository {

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional(readOnly = true)
    public List<GpsMonitoringAppointment> findActiveAppointments() {

        String sql = """
                SELECT DISTINCT
                    bat.id,
                    t.id,
                    t.org_id,
                    cd.name,
                    truck.plate,
                    carrier.id,
                    carrier.name,
                    cp.id,
                    cp.name,
                    t.counterparty ->> 'targetName',
                    t.counterparty ->> 'direction',
                    uv.order_data ->> 'freightNo',
                    t.counterparty ->> 'targetRecord',
                    type.name,
                
                    (cp.location ->> 'lat')::double precision,
                    (cp.location ->> 'lng')::double precision,
                
                    (dp.location ->> 'lat')::double precision,
                    (dp.location ->> 'lng')::double precision,
                
                    EXTRACT(EPOCH FROM (
                        bat.ts_created AT TIME ZONE 'America/Mexico_City'
                    )),
                    bat.planned_polyline ->> 'duration' AS duration
                
                FROM bem_appointment_tracking bat
                
                INNER JOIN bem_appointment t
                    ON t.id = bat.appointment_id
                    AND t.org_id = bat.org_id
                    AND t.ts_deleted IS NULL
                
                INNER JOIN bem_type_appointment type
                    ON type.id = t.type_appointment_id
                
                INNER JOIN bem_appointment_unit_validations uv
                    ON uv.appointment_id = t.id
                    AND uv.ts_deleted IS NULL
                    AND uv.is_contracted IS TRUE
                
                LEFT JOIN bem_cat_driver cd
                    ON cd.id =
                        (uv.carrier_data ->> 'catDriverId')::integer
                
                INNER JOIN bem_cat_truck truck
                    ON truck.id =
                        (uv.carrier_data ->> 'catTruckId')::integer
                    AND truck.ts_deleted IS NULL
                
                INNER JOIN bem_cat_carrier carrier
                    ON carrier.id = truck.cat_carrier_id
                    AND carrier.ts_deleted IS NULL
                
                INNER JOIN bem_cat_plant cp
                    ON cp.id = t.cat_plant_id
                    AND cp.ts_deleted IS NULL
                
                LEFT JOIN bem_cat_plant dp
                    ON t.counterparty ->> 'targetRecord' = 'PLANTA'
                    AND dp.id =
                        (t.counterparty ->> 'targetId')::integer
                    AND dp.ts_deleted IS NULL
                
                WHERE bat.status = 'ACTIVE'
                  AND bat.ts_deleted IS NULL
                """;

        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery(sql)
                .getResultList();

        return rows.stream()
                .map(row -> new GpsMonitoringAppointment(
                        integer(row[0]),
                        integer(row[1]),
                        integer(row[2]),
                        (String) row[3],
                        (String) row[4],
                        integer(row[5]),
                        (String) row[6],
                        integer(row[7]),
                        (String) row[8],
                        (String) row[9],
                        (String) row[10],
                        (String) row[11],
                        (String) row[12],
                        (String) row[13],
                        decimal(row[14]),
                        decimal(row[15]),
                        decimal(row[16]),
                        decimal(row[17]),
                        timestamp(row[18]),
                        (String) row[19]
                ))
                .toList();
    }

    /**
     * Recupera la última posición de múltiples seguimientos
     * mediante una sola consulta.
     */
    @Transactional(readOnly = true)
    public Map<Integer, GpsLastPosition> findLastPositions(
            Collection<Integer> trackingIds) {

        if (trackingIds == null || trackingIds.isEmpty()) {
            return Map.of();
        }

        String sql = """
                SELECT
                    bat.id,
                    gps.latitude,
                    gps.longitude,
                    EXTRACT(EPOCH FROM (
                        gps.instant AT TIME ZONE 'UTC'
                    ))
                
                FROM bem_appointment_tracking bat
                
                INNER JOIN bem_appointment a
                    ON a.id = bat.appointment_id
                    AND a.org_id = bat.org_id
                    AND a.ts_deleted IS NULL
                
                INNER JOIN LATERAL (
                
                    SELECT
                        g.latitude,
                        g.longitude,
                        g.instant
                
                    FROM bem_gps_tracking g
                
                    WHERE g.appointment_id = bat.appointment_id
                      AND g.ts_deleted IS NULL
                      AND g.latitude IS NOT NULL
                      AND g.longitude IS NOT NULL
                      AND g.instant >= bat.ts_created
                
                    ORDER BY g.instant DESC, g.id DESC
                
                    LIMIT 1
                
                ) gps ON TRUE
                
                WHERE bat.id IN (:trackingIds)
                  AND bat.status = 'ACTIVE'
                  AND bat.ts_deleted IS NULL
                """;

        @SuppressWarnings("unchecked")
        List<Object[]> rows = entityManager
                .createNativeQuery(sql)
                .setParameter("trackingIds", trackingIds)
                .getResultList();

        Map<Integer, GpsLastPosition> positions =
                HashMap.newHashMap(rows.size());

        for (Object[] row : rows) {

            positions.put(
                    integer(row[0]),
                    new GpsLastPosition(
                            decimal(row[1]),
                            decimal(row[2]),
                            timestamp(row[3]),
                            null
                    )
            );
        }

        return positions;
    }

    private Integer integer(Object value) {

        return value == null
                ? null
                : ((Number) value).intValue();
    }

    private Double decimal(Object value) {

        return value == null
                ? null
                : ((Number) value).doubleValue();
    }

    private Timestamp timestamp(Object value) {

        return value == null
                ? null
                : new Timestamp(
                Math.round(
                        ((Number) value).doubleValue() * 1000
                )
        );
    }
}