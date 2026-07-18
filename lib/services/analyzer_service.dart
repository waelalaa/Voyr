import '../models/ride.dart';
import '../models/settings.dart';

class AnalyzerService {
  final AppSettings settings;

  AnalyzerService({required this.settings});

  double calculateTripOnly(
      {required double fare, required double tripDistance}) {
    if (tripDistance <= 0) return 0.0;
    return double.parse((fare / tripDistance).toStringAsFixed(2));
  }

  double calculateTotalDistance(
      {required double pickupDistance, required double tripDistance}) {
    return pickupDistance + tripDistance;
  }

  bool isGoodRide({
    required double fare,
    required double pickupDistance,
    required double tripDistance,
  }) {
    // Rule 1: Minimum fare check
    if (fare < settings.minimumFare) return false;

    // Pickup distance may be included in the rate, but no longer rejects an
    // otherwise profitable ride by itself.
    double relevantDistance = settings.useTotalDistance
        ? calculateTotalDistance(
            pickupDistance: pickupDistance, tripDistance: tripDistance)
        : tripDistance;

    if (relevantDistance <= 0) return false;

    // Check rate against threshold
    double actualRate = fare / relevantDistance;
    return actualRate >= settings.minimumRate;
  }

  Ride analyzeRide({
    required double fare,
    required double pickupDistance,
    required double tripDistance,
  }) {
    double totalDist = calculateTotalDistance(
      pickupDistance: pickupDistance,
      tripDistance: tripDistance,
    );

    double targetDistance =
        settings.useTotalDistance ? totalDist : tripDistance;
    double performanceRate = 0.0;
    if (targetDistance > 0) {
      performanceRate =
          double.parse((fare / targetDistance).toStringAsFixed(2));
    }

    bool passMatch = isGoodRide(
      fare: fare,
      pickupDistance: pickupDistance,
      tripDistance: tripDistance,
    );
    return Ride(
      fare: fare,
      pickupKm: pickupDistance,
      tripKm: tripDistance,
      rate: performanceRate,
      isGood: passMatch,
      createdAt: DateTime.now(),
    );
  }
}
