package mx.trazable.gps.model;

import java.util.List;

public record GpsMonitoringResponse(
        String type,
        int page,
        int size,
        long totalElements,
        int totalPages,
        List<GpsMonitoringDTO> content
) {}