package mx.trazable.gps.model;

public record GpsMonitoringFilter(
        Integer page,
        Integer size,
        Integer plantId,
        Boolean hasPulse,
        String order,
        String plate,
        Integer appointmentId,
        Integer carrierId,
        String freightNo

) {

    public GpsMonitoringFilter {

        page = page == null ? 0 : Math.max(0, page);

        size = size == null ? 20 :
                Math.max(1, Math.min(size, 100));

        order = "ASC".equalsIgnoreCase(order)
                ? "ASC"
                : "DESC";
    }
}