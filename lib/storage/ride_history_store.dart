import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../services/auth_service.dart';
import '../models/ride.dart';

class RideHistoryStore {
  static const _legacyKey = 'tripvalue_rides_v2';
  static const _legacyDailyBonusKey = 'tripvalue_daily_bonus_v1';
  static const _keyPrefix = 'ride_history_';
  static const _dailyBonusKeyPrefix = 'ride_daily_bonus_';
  static const _migrationPrefix = 'ride_history_legacy_migrated_';
  static final ValueNotifier<int> _changeNotifier = ValueNotifier(0);

  RideHistoryStore({this.userId});

  final String? userId;

  String? get _scope => userId ?? AuthService.currentUser?.id;
  String? get _key => _scope == null ? null : '$_keyPrefix$_scope';
  String? get _dailyBonusKey =>
      _scope == null ? null : '$_dailyBonusKeyPrefix$_scope';
  String? get _migrationKey =>
      _scope == null ? null : '$_migrationPrefix$_scope';

  ValueListenable<int> get changeNotifier => _changeNotifier;

  Future<List<Ride>> load() async {
    final key = _key;
    if (key == null) return [];
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(key) ?? [];
    final rides = raw.map((e) => Ride.fromJson(jsonDecode(e))).toList();
    rides.sort((a, b) => b.createdAt.compareTo(a.createdAt));

    final visible =
        rides.where((ride) => ride.isExplicitDecision ?? false).toList();
    return visible;
  }

  Future<void> add(Ride ride) async {
    final key = _key;
    if (key == null) return;
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(key) ?? [];
    raw.insert(0, jsonEncode(ride.toJson()));
    await prefs.setStringList(key, raw.take(500).toList());
    _changeNotifier.value += 1;
  }

  static bool isSameRide(Ride first, Ride second) {
    return (first.fare - second.fare).abs() <= 0.05 &&
        (first.pickupKm - second.pickupKm).abs() <= 0.25 &&
        (first.tripKm - second.tripKm).abs() <= 0.25;
  }

  /// Stores a native acceptance event exactly once, including after app restart.
  Future<bool> addIfAbsent(Ride ride) async {
    final key = _key;
    if (key == null) return false;

    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(key) ?? [];
    if (containsSameRideInRaw(raw, ride)) return false;

    final eventId = ride.sourceEventId;
    if (eventId == null || eventId.isEmpty) {
      if (containsSameRideInRaw(raw, ride)) return false;
      await add(ride);
      return true;
    }

    final alreadySaved = raw.any((entry) {
      try {
        final json = jsonDecode(entry) as Map<String, dynamic>;
        return json['sourceEventId']?.toString() == eventId;
      } catch (_) {
        return false;
      }
    });
    if (alreadySaved) return false;

    raw.insert(0, jsonEncode(ride.toJson()));
    await prefs.setStringList(key, raw.take(500).toList());
    _changeNotifier.value += 1;
    return true;
  }

  bool containsSameRideInRaw(List<String> raw, Ride ride) {
    final cutoff = DateTime.now().subtract(const Duration(seconds: 60));
    return raw.any((entry) {
      try {
        final existing = Ride.fromJson(jsonDecode(entry) as Map<String, dynamic>);
        if (existing.isExplicitDecision != true) return false;
        if (existing.createdAt.isBefore(cutoff)) return false;
        return isSameRide(existing, ride);
      } catch (_) {
        return false;
      }
    });
  }

  Future<void> update(Ride ride) async {
    final key = _key;
    if (key == null) return;
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(key) ?? [];
    final rideId = ride.createdAt.toIso8601String();

    final updated = raw.map((entry) {
      try {
        final existing = Ride.fromJson(jsonDecode(entry));
        if (existing.createdAt.toIso8601String() == rideId) {
          return jsonEncode(ride.toJson());
        }
      } catch (_) {}
      return entry;
    }).toList();

    await prefs.setStringList(key, updated);
    _changeNotifier.value += 1;
  }

  Future<void> remove(Ride ride) async {
    final key = _key;
    if (key == null) return;
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(key) ?? [];
    final rideId = ride.createdAt.toIso8601String();

    final updated = raw.where((entry) {
      try {
        final existing = Ride.fromJson(jsonDecode(entry));
        return existing.createdAt.toIso8601String() != rideId;
      } catch (_) {
        return true;
      }
    }).toList();

    await prefs.setStringList(key, updated);
    _changeNotifier.value += 1;
  }

  Future<void> clear() async {
    final key = _key;
    final bonusKey = _dailyBonusKey;
    if (key == null || bonusKey == null) return;
    final prefs = await SharedPreferences.getInstance();
    await prefs.remove(key);
    await prefs.remove(bonusKey);
    _changeNotifier.value += 1;
  }

  Future<Map<String, double>> loadDailyBonuses() async {
    final key = _dailyBonusKey;
    if (key == null) return {};
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getString(key);
    if (raw == null || raw.isEmpty) return {};
    try {
      final decoded = jsonDecode(raw) as Map<String, dynamic>;
      return decoded.map(
        (key, value) => MapEntry(
          key,
          value is num ? value.toDouble() : double.tryParse('$value') ?? 0.0,
        ),
      )..removeWhere((_, value) => value <= 0);
    } catch (_) {
      return {};
    }
  }

  Future<void> setDailyBonus(String dayKey, double value) async {
    final key = _dailyBonusKey;
    if (key == null) return;
    final prefs = await SharedPreferences.getInstance();
    final bonuses = await loadDailyBonuses();
    if (value <= 0) {
      bonuses.remove(dayKey);
    } else {
      bonuses[dayKey] = value;
    }
    await prefs.setString(key, jsonEncode(bonuses));
    _changeNotifier.value += 1;
  }

  /// Explicitly assigns legacy global data to this already-authenticated user.
  /// The legacy keys remain untouched, and the assignment is recorded per user.
  Future<bool> migrateLegacyToCurrentUser() async {
    final key = _key;
    final bonusKey = _dailyBonusKey;
    final migrationKey = _migrationKey;
    if (key == null || bonusKey == null || migrationKey == null) return false;

    final prefs = await SharedPreferences.getInstance();
    if (prefs.getBool(migrationKey) == true) return false;

    if (!prefs.containsKey(key)) {
      final legacyRides = prefs.getStringList(_legacyKey);
      if (legacyRides != null) await prefs.setStringList(key, legacyRides);
    }
    if (!prefs.containsKey(bonusKey)) {
      final legacyBonus = prefs.getString(_legacyDailyBonusKey);
      if (legacyBonus != null) await prefs.setString(bonusKey, legacyBonus);
    }
    await prefs.setBool(migrationKey, true);
    _changeNotifier.value += 1;
    return true;
  }
}
