class Ride {
  final double fare;
  final double pickupKm;
  final double tripKm;
  final double rate;
  final bool isGood;
  final DateTime createdAt;
  final double? finalFare;
  final double? ratedDistanceKm;
  final int? pickupMinutes;
  final int? tripMinutes;
  final double? fuelPricePerLiter;
  final double? fuelConsumptionPer100Km;
  final double? maintenanceCostPerKm;
  final bool? isExplicitDecision;
  final String? sourceEventId;
  final bool isReservation;

  Ride({
    required this.fare,

    // New names
    double? pickupKm,
    double? tripKm,
    double? rate,
    bool? isGood,
    DateTime? createdAt,
    this.finalFare,
    this.ratedDistanceKm,
    this.pickupMinutes,
    this.tripMinutes,
    this.fuelPricePerLiter,
    this.fuelConsumptionPer100Km,
    this.maintenanceCostPerKm,
    this.isExplicitDecision,
    this.sourceEventId,
    this.isReservation = false,

    // Old names - compatibility
    double? pickupDistance,
    double? tripDistance,
    double? totalDistance,
    double? egpPerKm,
    String? result,
    DateTime? date,
  })  : pickupKm = pickupKm ?? pickupDistance ?? 0.0,
        tripKm = tripKm ?? tripDistance ?? 0.0,
        rate = rate ??
            egpPerKm ??
            ((pickupDistance != null || tripDistance != null)
                ? (fare /
                    (((pickupDistance ?? 0.0) + (tripDistance ?? 0.0)) == 0.0
                        ? 1.0
                        : ((pickupDistance ?? 0.0) + (tripDistance ?? 0.0))))
                : 0.0),
        isGood = isGood ?? (result == 'Good Ride'),
        createdAt = createdAt ?? date ?? DateTime.now();

  // Old getters - compatibility with old dashboard/local_storage.
  double get pickupDistance => pickupKm;
  double get tripDistance => tripKm;
  double get totalDistance => pickupKm + tripKm;
  double get egpPerKm => rate;
  String get result => isGood ? 'Good Ride' : 'Bad Ride';
  DateTime get date => createdAt;
  double get effectiveFare => finalFare ?? fare;
  double get evaluatedDistanceKm {
    if (ratedDistanceKm != null && ratedDistanceKm! > 0) {
      return ratedDistanceKm!;
    }
    if (rate > 0) return fare / rate;
    return totalDistance;
  }

  double get effectiveRate {
    final distance = evaluatedDistanceKm;
    return distance > 0 ? effectiveFare / distance : 0.0;
  }

  Ride withFinalFare(double? value) => Ride(
        fare: fare,
        pickupKm: pickupKm,
        tripKm: tripKm,
        rate: rate,
        isGood: isGood,
        createdAt: createdAt,
        finalFare: value,
        ratedDistanceKm: evaluatedDistanceKm,
        pickupMinutes: pickupMinutes,
        tripMinutes: tripMinutes,
        fuelPricePerLiter: fuelPricePerLiter,
        fuelConsumptionPer100Km: fuelConsumptionPer100Km,
        maintenanceCostPerKm: maintenanceCostPerKm,
        isExplicitDecision: isExplicitDecision,
        sourceEventId: sourceEventId,
        isReservation: isReservation,
      );

  Ride withHistoryEdits({
    required double? finalFare,
    required double tripKm,
    required double minimumRate,
  }) {
    final editedFare = finalFare ?? fare;
    final editedRate = tripKm > 0 ? editedFare / tripKm : 0.0;
    return Ride(
      fare: fare,
      pickupKm: pickupKm,
      tripKm: tripKm,
      rate: editedRate,
      isGood: editedRate >= minimumRate,
      createdAt: createdAt,
      finalFare: finalFare,
      ratedDistanceKm: tripKm,
      pickupMinutes: pickupMinutes,
      tripMinutes: tripMinutes,
      fuelPricePerLiter: fuelPricePerLiter,
      fuelConsumptionPer100Km: fuelConsumptionPer100Km,
      maintenanceCostPerKm: maintenanceCostPerKm,
      isExplicitDecision: isExplicitDecision,
      sourceEventId: sourceEventId,
      isReservation: isReservation,
    );
  }

  Map<String, dynamic> toJson() => {
        // New keys
        'fare': fare,
        'pickupKm': pickupKm,
        'tripKm': tripKm,
        'rate': rate,
        'isGood': isGood,
        'createdAt': createdAt.toIso8601String(),
        'finalFare': finalFare,
        'ratedDistanceKm': evaluatedDistanceKm,
        'pickupMinutes': pickupMinutes,
        'tripMinutes': tripMinutes,
        'fuelPricePerLiter': fuelPricePerLiter,
        'fuelConsumptionPer100Km': fuelConsumptionPer100Km,
        'maintenanceCostPerKm': maintenanceCostPerKm,
        'isExplicitDecision': isExplicitDecision,
        'sourceEventId': sourceEventId,
        'isReservation': isReservation,

        // Old keys - keep old storage/history working.
        'pickupDistance': pickupKm,
        'tripDistance': tripKm,
        'totalDistance': totalDistance,
        'egpPerKm': rate,
        'result': result,
        'date': createdAt.toIso8601String(),
      };

  factory Ride.fromJson(Map<String, dynamic> json) {
    final fare = _toDouble(json['fare']);

    final pickup = _toDouble(
      json['pickupKm'] ?? json['pickupDistance'],
    );

    final trip = _toDouble(
      json['tripKm'] ?? json['tripDistance'],
    );

    final total = pickup + trip;

    final parsedRate = _toDoubleNullable(
          json['rate'] ?? json['egpPerKm'],
        ) ??
        (total > 0 ? fare / total : 0.0);

    final bool parsedGood = json['isGood'] is bool
        ? json['isGood'] as bool
        : (json['result']?.toString() == 'Good Ride');

    final rawDate = json['createdAt'] ?? json['date'];

    return Ride(
      fare: fare,
      pickupKm: pickup,
      tripKm: trip,
      rate: parsedRate,
      isGood: parsedGood,
      createdAt: rawDate == null
          ? DateTime.now()
          : DateTime.tryParse(rawDate.toString()) ?? DateTime.now(),
      finalFare: _toDoubleNullable(json['finalFare']),
      ratedDistanceKm: _toDoubleNullable(json['ratedDistanceKm']),
      pickupMinutes: _toIntNullable(json['pickupMinutes']),
      tripMinutes: _toIntNullable(json['tripMinutes']),
      fuelPricePerLiter: _toDoubleNullable(json['fuelPricePerLiter']),
      fuelConsumptionPer100Km:
          _toDoubleNullable(json['fuelConsumptionPer100Km']),
      maintenanceCostPerKm: _toDoubleNullable(json['maintenanceCostPerKm']),
      isExplicitDecision: json['isExplicitDecision'] is bool
          ? json['isExplicitDecision'] as bool
          : null,
      sourceEventId: json['sourceEventId']?.toString(),
      isReservation: json['isReservation'] == true,
    );
  }

  static double _toDouble(dynamic value) {
    if (value is num) return value.toDouble();
    return double.tryParse(value?.toString() ?? '') ?? 0.0;
  }

  static double? _toDoubleNullable(dynamic value) {
    if (value == null) return null;
    if (value is num) return value.toDouble();
    return double.tryParse(value.toString());
  }

  static int? _toIntNullable(dynamic value) {
    if (value == null) return null;
    if (value is num) return value.toInt();
    return int.tryParse(value.toString());
  }
}
