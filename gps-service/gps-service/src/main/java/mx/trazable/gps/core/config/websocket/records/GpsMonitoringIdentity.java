package mx.trazable.gps.core.config.websocket.records;

public record GpsMonitoringIdentity(
        Integer userId,
        Integer orgId
) {}