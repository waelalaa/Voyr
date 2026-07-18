import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'ride.dart';

class AnalyzerSettings {
  static const fuelPriceKey = 'analyzer_fuel_price_per_liter';
  static const consumptionKey = 'analyzer_fuel_consumption_per_100km';
  static const maintenanceKey = 'analyzer_maintenance_cost_per_km';
  static const dailyTargetKey = 'analyzer_daily_target';
  static final ValueNotifier<int> changeNotifier = ValueNotifier<int>(0);

  final double fuelPricePerLiter;
  final double fuelConsumptionPer100Km;
  final double maintenanceCostPerKm;
  final double dailyTarget;

  const AnalyzerSettings({
    required this.fuelPricePerLiter,
    required this.fuelConsumptionPer100Km,
    required this.maintenanceCostPerKm,
    required this.dailyTarget,
  });

  bool get isConfigured => fuelPricePerLiter > 0 && fuelConsumptionPer100Km > 0;

  static Future<AnalyzerSettings> load() async {
    final prefs = await SharedPreferences.getInstance();
    return AnalyzerSettings(
      fuelPricePerLiter: prefs.getDouble(fuelPriceKey) ?? 0,
      fuelConsumptionPer100Km: prefs.getDouble(consumptionKey) ?? 8,
      maintenanceCostPerKm: prefs.getDouble(maintenanceKey) ?? 0,
      dailyTarget: prefs.getDouble(dailyTargetKey) ?? 0,
    );
  }

  static Future<void> saveValue(String key, double value) async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.setDouble(key, value);
    changeNotifier.value += 1;
  }
}

class TripAnalysis {
  final double distanceKm;
  final double fuelLiters;
  final double fuelCost;
  final double maintenanceCost;
  final double totalCost;
  final double netProfit;
  final double netPerKm;
  final double? netPerHour;
  final int? totalMinutes;
  final bool configured;

  const TripAnalysis({
    required this.distanceKm,
    required this.fuelLiters,
    required this.fuelCost,
    required this.maintenanceCost,
    required this.totalCost,
    required this.netProfit,
    required this.netPerKm,
    required this.netPerHour,
    required this.totalMinutes,
    required this.configured,
  });

  factory TripAnalysis.fromRide(Ride ride, AnalyzerSettings current) {
    final fuelPrice = ride.fuelPricePerLiter ?? current.fuelPricePerLiter;
    final consumption =
        ride.fuelConsumptionPer100Km ?? current.fuelConsumptionPer100Km;
    final maintenance =
        ride.maintenanceCostPerKm ?? current.maintenanceCostPerKm;
    final configured = fuelPrice > 0 && consumption > 0;
    final distance = ride.totalDistance;
    final liters = distance * consumption / 100;
    final fuelCost = liters * fuelPrice;
    final maintenanceCost = distance * maintenance;
    final totalCost = fuelCost + maintenanceCost;
    final net = ride.effectiveFare - totalCost;
    final minutes = ride.pickupMinutes != null && ride.tripMinutes != null
        ? ride.pickupMinutes! + ride.tripMinutes!
        : null;

    return TripAnalysis(
      distanceKm: distance,
      fuelLiters: liters,
      fuelCost: fuelCost,
      maintenanceCost: maintenanceCost,
      totalCost: totalCost,
      netProfit: net,
      netPerKm: distance > 0 ? net / distance : 0,
      netPerHour: minutes != null && minutes > 0 ? net / (minutes / 60) : null,
      totalMinutes: minutes,
      configured: configured,
    );
  }

  static int ridesToTarget({
    required double target,
    required double earnedToday,
    required double estimatedNetPerRide,
  }) {
    final remaining = math.max(0.0, target - earnedToday);
    if (remaining == 0) return 0;
    if (estimatedNetPerRide <= 0) return 0;
    return (remaining / estimatedNetPerRide).ceil();
  }
}
