import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../models/ride.dart';

class RideHistoryStore {
  static const _key = 'tripvalue_rides_v2';
  static final ValueNotifier<int> _changeNotifier = ValueNotifier(0);

  ValueListenable<int> get changeNotifier => _changeNotifier;

  Future<List<Ride>> load() async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(_key) ?? [];
    final rides = raw.map((e) => Ride.fromJson(jsonDecode(e))).toList();
    rides.sort((a, b) => b.createdAt.compareTo(a.createdAt));

    final visible = rides.where((ride) => ride.isExplicitDecision ?? false).toList();
    if (visible.length != rides.length) {
      await prefs.setStringList(
        _key,
        visible.map((ride) => jsonEncode(ride.toJson())).toList(),
      );
    }
    return visible;
  }

  Future<void> add(Ride ride) async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(_key) ?? [];
    raw.insert(0, jsonEncode(ride.toJson()));
    await prefs.setStringList(_key, raw.take(500).toList());
    _changeNotifier.value += 1;
  }

  Future<void> update(Ride ride) async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(_key) ?? [];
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

    await prefs.setStringList(_key, updated);
    _changeNotifier.value += 1;
  }

  Future<void> remove(Ride ride) async {
    final prefs = await SharedPreferences.getInstance();
    final raw = prefs.getStringList(_key) ?? [];
    final rideId = ride.createdAt.toIso8601String();

    final updated = raw.where((entry) {
      try {
        final existing = Ride.fromJson(jsonDecode(entry));
        return existing.createdAt.toIso8601String() != rideId;
      } catch (_) {
        return true;
      }
    }).toList();

    await prefs.setStringList(_key, updated);
    _changeNotifier.value += 1;
  }

  Future<void> clear() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.remove(_key);
    _changeNotifier.value += 1;
  }
}
