package mx.trazable.gps.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import mx.trazable.gps.model.ActiveGpsTracking;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Repository
public class GpsTrackingRepository {

    @PersistenceContext
    private EntityManager entityManager;

    @Value("${gps.tracking.geofence-radius-meters:500}")
    private double radiusMeters;

    @Transactional(readOnly = true)
    public List<ActiveGpsTracking> findActiveTrackings() {

        String sql = """
                SELECT DISTINCT
                    t.id,
                    t.appointment_id,
                    a.org_id,
                    truck.plate,
                    carrier.id AS carrier_id,
                
                    CASE
                        WHEN a.counterparty ->> 'targetRecord' = 'PLANTA'
                        THEN (plant.location ->> 'lat')::double precision
                        ELSE NULL::double precision
                    END AS lat,
                
                    CASE
                        WHEN a.counterparty ->> 'targetRecord' = 'PLANTA'
                        THEN (plant.location ->> 'lng')::double precision
                        ELSE NULL::double precision
                    END AS lng,
                
                    t.status,
                    EXTRACT(EPOCH FROM (
                        t.ts_created AT TIME ZONE 'UTC'
                    )) AS created_epoch
                
                FROM bem_appointment_tracking t
                
                INNER JOIN bem_appointment_unit_validations vali
                    ON vali.appointment_id = t.appointment_id
                
                INNER JOIN bem_appointment a
                    ON a.id = t.appointment_id
                    AND a.org_id = t.org_id
                    AND a.ts_deleted IS NULL
                
                INNER JOIN bem_cat_truck truck
                    ON (vali.carrier_data ->> 'catTruckId')::int = truck.id
                    AND truck.ts_deleted IS NULL
                
                LEFT JOIN bem_cat_carrier carrier
                    ON truck.cat_carrier_id = carrier.id
                    AND carrier.ts_deleted IS NULL
                
                LEFT JOIN bem_cat_plant plant
                    ON a.counterparty ->> 'targetRecord' = 'PLANTA'
                    AND (a.counterparty ->> 'targetId')::int = plant.id
                    AND plant.ts_deleted IS NULL
                
                WHERE t.ts_deleted IS NULL
                  AND vali.ts_deleted IS NULL
                  AND vali.is_contracted IS TRUE
                  AND t.status = 'ACTIVE'
                """;

        @SuppressWarnings("unchecked")
        List<Object[]> results = entityManager
                .createNativeQuery(sql)
                .getResultList();

        return results.stream()
                .map(row -> new ActiveGpsTracking(
                        ((Number) row[0]).intValue(),
                        ((Number) row[1]).intValue(),
                        ((Number) row[2]).intValue(),
                        (String) row[3],
                        row[4] == null ? null : ((Number) row[4]).intValue(),
                        row[5] == null ? null : ((Number) row[5]).doubleValue(),
                        row[6] == null ? null : ((Number) row[6]).doubleValue(),
                        radiusMeters,
                        (String) row[7],
                        row[8] == null ? null :
                                new Timestamp(
                                        Math.round(((Number) row[8]).doubleValue() * 1000)
                                )
                ))
                .toList();
    }

    @Transactional
    public boolean finishTracking(Integer trackingId, Integer orgId) {

        int updated = entityManager.createNativeQuery("""
                        UPDATE bem_appointment_tracking
                        SET status = 'FINISH',
                            ts_modified = CURRENT_TIMESTAMP
                        WHERE id = :trackingId
                          AND org_id = :orgId
                          AND status = 'ACTIVE'
                          AND ts_deleted IS NULL
                        """)
                .setParameter("trackingId", trackingId)
                .setParameter("orgId", orgId)
                .executeUpdate();

        return updated == 1;
    }
}