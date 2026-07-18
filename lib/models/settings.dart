class AppSettings {
  final double minimumRate;
  final double maximumPickupDistance;
  final double minimumFare;
  final bool useTotalDistance;
  final bool arabicLanguage;

  const AppSettings({
    required this.minimumRate,
    required this.maximumPickupDistance,
    required this.minimumFare,
    required this.useTotalDistance,
    required this.arabicLanguage,
  });

  factory AppSettings.fromJson(Map<String, dynamic> json) {
    return AppSettings(
      minimumRate: (json['minimumRate'] as num).toDouble(),
      maximumPickupDistance: (json['maximumPickupDistance'] as num).toDouble(),
      minimumFare: (json['minimumFare'] as num).toDouble(),
      useTotalDistance: json['useTotalDistance'] as bool,
      arabicLanguage: json['arabicLanguage'] as bool,
    );
  }

  Map<String, dynamic> toJson() {
    return {
      'minimumRate': minimumRate,
      'maximumPickupDistance': maximumPickupDistance,
      'minimumFare': minimumFare,
      'useTotalDistance': useTotalDistance,
      'arabicLanguage': arabicLanguage,
    };
  }

  AppSettings copyWith({
    double? minimumRate,
    double? maximumPickupDistance,
    double? minimumFare,
    bool? useTotalDistance,
    bool? arabicLanguage,
  }) {
    return AppSettings(
      minimumRate: minimumRate ?? this.minimumRate,
      maximumPickupDistance:
          maximumPickupDistance ?? this.maximumPickupDistance,
      minimumFare: minimumFare ?? this.minimumFare,
      useTotalDistance: useTotalDistance ?? this.useTotalDistance,
      arabicLanguage: arabicLanguage ?? this.arabicLanguage,
    );
  }
}
