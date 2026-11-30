package mx.trazable.gps.model;

import java.sql.Timestamp;
import java.util.Map;

public record ActiveGpsTracking(
        Integer trackingId,
        Integer appointmentId,
        Integer orgId,
        String plate,
        Integer carrierId,
        Double lat,
        Double lng,
        Double radius,
        String status,
        Timestamp tsCreated
) {}