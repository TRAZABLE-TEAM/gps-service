package mx.trazable.gps.core.config;

public final class GpsDistanceUtils {

    private static final double EARTH_RADIUS_METERS = 6_371_000;

    private GpsDistanceUtils() {
    }

    public static double calculateDistance(
            double lat1,
            double lng1,
            double lat2,
            double lng2) {

        double latDiff = Math.toRadians(lat2 - lat1);
        double lngDiff = Math.toRadians(lng2 - lng1);

        double a = Math.pow(Math.sin(latDiff / 2), 2)
                + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.pow(Math.sin(lngDiff / 2), 2);

        a = Math.max(0.0, Math.min(1.0, a));

        return EARTH_RADIUS_METERS * 2
                * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}