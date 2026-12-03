package mx.trazable.gps.model;

import java.sql.Timestamp;

public record GpsLastPosition(
        double latitude,
        double longitude,
        Timestamp tsPulse,
        Timestamp tsReceived
) {}