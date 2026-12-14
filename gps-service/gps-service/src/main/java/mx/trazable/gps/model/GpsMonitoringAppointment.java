package mx.trazable.gps.model;

import java.sql.Timestamp;
import java.time.Instant;

public record GpsMonitoringAppointment(
        Integer trackingId,
        Integer appointmentId,
        Integer orgId,
        String driverName,
        String plate,
        Integer carrierId,
        String carrierName,
        Integer plantId,
        String origin,
        String destination,
        String direction,
        String freightNo,
        String destinationType,
        String appointmentType,
        Double originLat,
        Double originLng,
        Double destinationLat,
        Double destinationLng,
        Timestamp tsCreated,
        String duration
) {
}