import 'dart:convert';
import 'dart:developer' as developer;
import 'package:shared_preferences/shared_preferences.dart';

import '../models/ride.dart';
import '../models/settings.dart';

class LocalStorage {
  Future<void> init() async {
    await SharedPreferences.getInstance();
  }

  static const String _keyMinRate = 'min_rate';
  static const String _keyMaxPickup = 'max_pickup';
  static const String _keyMinFare = 'min_fare';
  static const String _keyUseTotal = 'use_total_distance';
  static const String _keyArabic = 'arabic_language';
  static const String _keyRidesList = 'rides_list';

  Future<void> saveSettings(AppSettings settings) async {
    final SharedPreferences prefs = await SharedPreferences.getInstance();
    await prefs.setDouble(_keyMinRate, settings.minimumRate);
    await prefs.setDouble(_keyMaxPickup, settings.maximumPickupDistance);
    await prefs.setDouble(_keyMinFare, settings.minimumFare);
    await prefs.setBool(_keyUseTotal, settings.useTotalDistance);
    await prefs.setBool(_keyArabic, settings.arabicLanguage);
  }

  Future<AppSettings> loadSettingsAsync() async {
    final SharedPreferences prefs = await SharedPreferences.getInstance();
    return AppSettings(
      minimumRate: prefs.getDouble(_keyMinRate) ?? 7.5,
      maximumPickupDistance: prefs.getDouble(_keyMaxPickup) ?? 5.0,
      minimumFare: prefs.getDouble(_keyMinFare) ?? 60.0,
      useTotalDistance: prefs.getBool(_keyUseTotal) ?? false,
      arabicLanguage: prefs.getBool(_keyArabic) ?? false,
    );
  }

  AppSettings loadSettings() {
    return const AppSettings(
      minimumRate: 7.5,
      maximumPickupDistance: 5.0,
      minimumFare: 60.0,
      useTotalDistance: false,
      arabicLanguage: false,
    );
  }

  Future<void> saveRide(Ride ride) async {
    try {
      final SharedPreferences prefs = await SharedPreferences.getInstance();
      final List<String> ridesJsonList =
          prefs.getStringList(_keyRidesList) ?? [];

      ridesJsonList.add(jsonEncode(ride.toJson()));
      await prefs.setStringList(_keyRidesList, ridesJsonList);
    } catch (error, stackTrace) {
      developer.log(
        'Error saving ride',
        name: 'tripvalue.storage',
        error: error,
        stackTrace: stackTrace,
      );
    }
  }

  Future<List<Ride>> getAllRidesAsync() async {
    final List<Ride> rides = [];

    try {
      final SharedPreferences prefs = await SharedPreferences.getInstance();
      final List<String> ridesJsonList =
          prefs.getStringList(_keyRidesList) ?? [];

      for (final String rideStr in ridesJsonList) {
        final Map<String, dynamic> rideMap = jsonDecode(rideStr);

        // Accept both the current schema and records written by older builds.
        final bool usesCurrentSchema = rideMap.containsKey('pickupKm');
        rides.add(
          Ride(
            fare: _toDouble(rideMap['fare']),
            pickupKm: _toDouble(
              usesCurrentSchema
                  ? rideMap['pickupKm']
                  : rideMap['pickupDistance'],
            ),
            tripKm: _toDouble(
              usesCurrentSchema ? rideMap['tripKm'] : rideMap['tripDistance'],
            ),
            rate: _toDouble(rideMap['rate']),
            isGood: usesCurrentSchema
                ? rideMap['isGood'] == true
                : rideMap['result']?.toString() == 'Good Ride',
            createdAt: DateTime.tryParse(
                  (usesCurrentSchema ? rideMap['createdAt'] : rideMap['date'])
                          ?.toString() ??
                      '',
                ) ??
                DateTime.now(),
          ),
        );
      }
    } catch (error, stackTrace) {
      developer.log(
        'Error loading rides',
        name: 'tripvalue.storage',
        error: error,
        stackTrace: stackTrace,
      );
    }

    rides.sort((a, b) => b.createdAt.compareTo(a.createdAt));
    return rides;
  }

  Future<List<Ride>> getTodayRidesAsync() async {
    final String todayDate = DateTime.now().toIso8601String().substring(0, 10);
    final List<Ride> allRides = await getAllRidesAsync();

    return allRides.where((ride) {
      return ride.createdAt.toIso8601String().startsWith(todayDate);
    }).toList();
  }

  Future<Map<String, int>> getTodayStatsAsync() async {
    final List<Ride> todayRides = await getTodayRidesAsync();

    int good = 0;
    int bad = 0;

    for (final Ride ride in todayRides) {
      if (ride.isGood) {
        good++;
      } else {
        bad++;
      }
    }

    return {'good': good, 'bad': bad};
  }

  Future<Map<String, dynamic>> getTodayAnalyticsAsync() async {
    final List<Ride> todayRides = await getTodayRidesAsync();

    final int totalTrips = todayRides.length;
    final int goodTrips = todayRides.where((r) => r.isGood).length;
    final int badTrips = todayRides.where((r) => !r.isGood).length;

    final double totalFare =
        todayRides.fold(0.0, (sum, ride) => sum + ride.effectiveFare);
    final double totalTripKm =
        todayRides.fold(0.0, (sum, ride) => sum + ride.tripKm);
    final double totalPickupKm =
        todayRides.fold(0.0, (sum, ride) => sum + ride.pickupKm);
    final double avgRate = totalTrips == 0
        ? 0.0
        : todayRides.fold(0.0, (sum, ride) => sum + ride.effectiveRate) /
            totalTrips;

    final double successRate =
        totalTrips == 0 ? 0.0 : (goodTrips / totalTrips) * 100;

    return {
      'totalTrips': totalTrips,
      'goodTrips': goodTrips,
      'badTrips': badTrips,
      'totalFare': totalFare,
      'totalTripKm': totalTripKm,
      'totalPickupKm': totalPickupKm,
      'avgRate': avgRate,
      'successRate': successRate,
    };
  }

  Future<void> clearAllRides() async {
    try {
      final SharedPreferences prefs = await SharedPreferences.getInstance();
      await prefs.remove(_keyRidesList);
    } catch (error, stackTrace) {
      developer.log(
        'Error clearing rides',
        name: 'tripvalue.storage',
        error: error,
        stackTrace: stackTrace,
      );
    }
  }

  double _toDouble(dynamic value) {
    if (value == null) return 0.0;
    if (value is int) return value.toDouble();
    if (value is double) return value;
    return double.tryParse(value.toString()) ?? 0.0;
  }
}
