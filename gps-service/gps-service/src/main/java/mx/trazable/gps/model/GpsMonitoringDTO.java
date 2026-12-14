package mx.trazable.gps.model;

import java.sql.Timestamp;

public record GpsMonitoringDTO(
        Integer appointmentId,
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
        boolean gpsStatus,
        String pulseStatus,
        double progressPercentage,
        Double remainingDistanceMeters,
        Timestamp tsCreated,
        Timestamp tsLastPulse,
        Timestamp tsEstimatedArrival) {
}