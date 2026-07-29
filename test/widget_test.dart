import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:tripvalue/core/language_controller.dart';
import 'package:tripvalue/models/analyzer_settings.dart';
import 'package:tripvalue/models/ride.dart';
import 'package:tripvalue/models/settings.dart';
import 'package:tripvalue/screens/dashboard_screen.dart';
import 'package:tripvalue/screens/history_screen.dart';
import 'package:tripvalue/screens/settings_screen.dart';
import 'package:tripvalue/screens/splash_screen.dart';
import 'package:tripvalue/screens/trip_analyzer_screen.dart';
import 'package:tripvalue/services/analyzer_service.dart';
import 'package:tripvalue/services/history_csv_exporter.dart';
import 'package:tripvalue/storage/ride_history_store.dart';

void main() {
  Future<void> finishSplash(WidgetTester tester) async {
    await tester.pump(const Duration(milliseconds: 2350));
    await tester.pump(const Duration(milliseconds: 300));
  }

  test('Dashboard ignores confirm-like reasons without explicit flag', () {
    expect(
      DashboardScreen.shouldPersistRideEvent({
        'fare': 100,
        'pickup': 2,
        'trip': 8,
        'decisionReason': 'screen_confirmed',
      }),
      isFalse,
    );
  });

  test('Dashboard rejects legacy auto-save reasons even with explicit flag', () {
    expect(
      DashboardScreen.shouldPersistRideEvent({
        'fare': 100,
        'pickup': 2,
        'trip': 8,
        'isExplicitDecision': true,
        'decisionReason': 'accessibility_trip_screen_confirmed',
      }),
      isFalse,
    );
  });

  test('Dashboard only persists explicitly confirmed ride events', () {
    expect(
      DashboardScreen.shouldPersistRideEvent({
        'fare': 100,
        'pickup': 2,
        'trip': 8,
        'isExplicitDecision': true,
        'decisionReason': 'explicit_accept_control',
      }),
      isTrue,
    );

    expect(
      DashboardScreen.shouldPersistRideEvent({
        'fare': 100,
        'pickup': 2,
        'trip': 8,
        'isExplicitDecision': true,
        'decisionReason': 'screen_confirmed',
      }),
      isTrue,
    );

    expect(
      DashboardScreen.shouldPersistRideEvent({
        'fare': 100,
        'pickup': 2,
        'trip': 8,
        'isExplicitDecision': true,
      }),
      isFalse,
    );

    expect(
      DashboardScreen.shouldPersistRideEvent({
        'fare': 100,
        'pickup': 2,
        'trip': 8,
        'isExplicitDecision': false,
      }),
      isFalse,
    );

    expect(
      DashboardScreen.shouldPersistRideEvent({
        'fare': 100,
        'pickup': 2,
        'trip': 8,
      }),
      isFalse,
    );
  });

  test('Daily target saves once and notifies live listeners', () async {
    SharedPreferences.setMockInitialValues({});
    final before = AnalyzerSettings.changeNotifier.value;

    await AnalyzerSettings.saveValue(
      AnalyzerSettings.dailyTargetKey,
      1500,
    );

    final loaded = await AnalyzerSettings.load();
    expect(loaded.dailyTarget, 1500);
    expect(AnalyzerSettings.changeNotifier.value, before + 1);
  });

  test('History only loads explicitly confirmed rides', () async {
    SharedPreferences.setMockInitialValues({});
    final store = RideHistoryStore(userId: 'test-user');

    await store.add(Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      createdAt: DateTime(2026, 6, 29, 12),
      isExplicitDecision: false,
    ));
    await store.add(Ride(
      fare: 200,
      pickupKm: 3,
      tripKm: 7,
      rate: 8,
      isGood: false,
      createdAt: DateTime(2026, 6, 29, 13),
      isExplicitDecision: true,
    ));

    final rides = await store.load();
    expect(rides, hasLength(1));
    expect(rides.single.fare, 200);
  });

  test('Native ride event is persisted only once across recovery', () async {
    SharedPreferences.setMockInitialValues({});
    final store = RideHistoryStore(userId: 'test-user');
    final acceptedAt = DateTime(2026, 7, 12, 9, 15);
    final ride = Ride(
      fare: 120,
      pickupKm: 2,
      tripKm: 10,
      rate: 10,
      isGood: true,
      createdAt: acceptedAt,
      isExplicitDecision: true,
      sourceEventId: 'accepted-event-1',
    );

    expect(await store.addIfAbsent(ride), isTrue);
    expect(await store.addIfAbsent(ride), isFalse);

    final rides = await store.load();
    expect(rides, hasLength(1));
    expect(rides.single.sourceEventId, 'accepted-event-1');
    expect(rides.single.createdAt, acceptedAt);
  });

  test('Ride history is isolated between account scopes', () async {
    SharedPreferences.setMockInitialValues({});
    final accountA = RideHistoryStore(userId: 'account-a');
    final accountB = RideHistoryStore(userId: 'account-b');

    await accountA.add(Ride(
      fare: 120,
      pickupKm: 2,
      tripKm: 10,
      rate: 10,
      isGood: true,
      createdAt: DateTime(2026, 7, 12, 9),
      isExplicitDecision: true,
    ));
    expect((await accountB.load()), isEmpty);

    await accountB.add(Ride(
      fare: 80,
      pickupKm: 1,
      tripKm: 7,
      rate: 10,
      isGood: true,
      createdAt: DateTime(2026, 7, 12, 10),
      isExplicitDecision: true,
    ));
    expect((await accountA.load()).map((ride) => ride.fare), [120]);
    expect((await accountB.load()).map((ride) => ride.fare), [80]);
  });

  test('Legacy history migrates explicitly without deleting legacy data', () async {
    final legacyRide = Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      createdAt: DateTime(2026, 7, 11, 9),
      isExplicitDecision: true,
    );
    SharedPreferences.setMockInitialValues({
      'tripvalue_rides_v2': [jsonEncode(legacyRide.toJson())],
    });
    final accountA = RideHistoryStore(userId: 'account-a');
    final accountB = RideHistoryStore(userId: 'account-b');

    expect(await accountA.migrateLegacyToCurrentUser(), isTrue);
    expect((await accountA.load()).single.fare, 100);
    expect(await accountB.load(), isEmpty);

    final prefs = await SharedPreferences.getInstance();
    expect(prefs.getStringList('tripvalue_rides_v2'), hasLength(1));
    expect(await accountA.migrateLegacyToCurrentUser(), isFalse);
  });

  test('History CSV exports the selected day with its bonus', () {
    final csv = HistoryCsvExporter.build(
      rides: [
        Ride(
          fare: 100,
          pickupKm: 2,
          tripKm: 8,
          rate: 10,
          isGood: true,
          createdAt: DateTime(2026, 7, 12, 9, 30),
          isExplicitDecision: true,
        ),
        Ride(
          fare: 200,
          pickupKm: 3,
          tripKm: 17,
          rate: 10,
          isGood: true,
          createdAt: DateTime(2026, 7, 13, 10, 45),
          isExplicitDecision: true,
        ),
      ],
      dailyBonuses: const {
        '2026-07-12': 50,
        '2026-07-13': 75,
      },
      selectedDay: DateTime(2026, 7, 12),
    );

    expect(csv, contains('2026-07-12,09:30:00,100.00'));
    expect(csv, contains('Bonus,2026-07-12'));
    expect(csv, contains('50.00'));
    expect(csv, isNot(contains('2026-07-13,10:45:00')));
    expect(csv, isNot(contains('75.00')));
  });

  test('Clearing history removes rides and daily bonuses', () async {
    SharedPreferences.setMockInitialValues({});
    final store = RideHistoryStore(userId: 'test-user');
    await store.add(Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      isExplicitDecision: true,
    ));
    await store.setDailyBonus('2026-07-13', 75);

    await store.clear();

    expect(await store.load(), isEmpty);
    expect(await store.loadDailyBonuses(), isEmpty);
  });

  testWidgets('TripValue opens login when there is no session', (tester) async {
    SharedPreferences.setMockInitialValues({});
    await tester.pumpWidget(
      MaterialApp(
        home: SplashScreen(
          isLoggedInOverride: () async => false,
        ),
      ),
    );
    await finishSplash(tester);

    expect(find.text('Welcome Back'), findsOneWidget);
    expect(find.text('Login'), findsOneWidget);
  });

  testWidgets('Unauthenticated Splash routes to Login without Supabase',
      (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: SplashScreen(
          isLoggedInOverride: () async => false,
          loginBuilder: (_) => const Scaffold(body: Text('FAKE LOGIN')),
        ),
      ),
    );

    await finishSplash(tester);
    expect(find.text('FAKE LOGIN'), findsOneWidget);
  });

  testWidgets('Authenticated Splash routes to Subscription Guard',
      (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: SplashScreen(
          isLoggedInOverride: () async => true,
          subscriptionGuardBuilder: (_) =>
              const Scaffold(body: Text('FAKE SUBSCRIPTION GUARD')),
        ),
      ),
    );

    await finishSplash(tester);
    expect(find.text('FAKE SUBSCRIPTION GUARD'), findsOneWidget);
    expect(find.byType(DashboardScreen), findsNothing);
  });

  testWidgets('History screen reloads when a new ride is added',
      (tester) async {
    SharedPreferences.setMockInitialValues({});
    final store = RideHistoryStore(userId: 'test-user');
    final today = DateTime.now();
    await store.add(Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      createdAt: DateTime(today.year, today.month, today.day, 12),
      isExplicitDecision: true,
    ));

    await tester.pumpWidget(
      MaterialApp(home: HistoryScreen(historyStore: store)),
    );
    await tester.pumpAndSettle();

    final historyState = tester.state(find.byType(HistoryScreen)) as dynamic;
    final initialFuture = historyState.future;

    await store.add(Ride(
      fare: 200,
      pickupKm: 3,
      tripKm: 7,
      rate: 8,
      isGood: false,
      createdAt: DateTime(today.year, today.month, today.day, 13),
      isExplicitDecision: true,
    ));
    await tester.pumpAndSettle();

    expect(historyState.future, isNot(same(initialFuture)));
  });

  testWidgets('History screen reloads when the app resumes', (tester) async {
    SharedPreferences.setMockInitialValues({});
    final store = RideHistoryStore(userId: 'test-user');
    await store.add(Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      createdAt: DateTime(2026, 6, 29, 12),
      isExplicitDecision: true,
    ));

    await tester.pumpWidget(
      MaterialApp(home: HistoryScreen(historyStore: store)),
    );
    await tester.pumpAndSettle();

    final historyState = tester.state(find.byType(HistoryScreen)) as dynamic;
    final initialFuture = historyState.future;

    await store.add(Ride(
      fare: 200,
      pickupKm: 3,
      tripKm: 7,
      rate: 8,
      isGood: false,
      createdAt: DateTime(2026, 6, 29, 13),
      isExplicitDecision: true,
    ));

    WidgetsBinding.instance.handleAppLifecycleStateChanged(
      AppLifecycleState.resumed,
    );
    await tester.pumpAndSettle();

    expect(historyState.future, isNot(same(initialFuture)));
  });

  testWidgets('History performance chart fits a phone screen', (tester) async {
    tester.view.physicalSize = const Size(320, 640);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);

    SharedPreferences.setMockInitialValues({});
    final store = RideHistoryStore(userId: 'test-user');
    final today = DateTime.now();
    await store.add(Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      createdAt: DateTime(today.year, today.month, today.day, 12),
    ));
    await store.add(Ride(
      fare: 50,
      pickupKm: 3,
      tripKm: 7,
      rate: 5,
      isGood: false,
      createdAt: DateTime(today.year, today.month, today.day, 13),
      isExplicitDecision: true,
    ));

    await tester.pumpWidget(
      MaterialApp(home: HistoryScreen(historyStore: store)),
    );
    await tester.pumpAndSettle();

    expect(find.text('Performance'), findsOneWidget);
    expect(find.text('0%'), findsOneWidget);

    await tester.drag(find.byType(ListView).first, const Offset(0, -600));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.text('Trend'),
      300,
      scrollable: find.byType(Scrollable).last,
    );
    await tester.tap(find.text('Trend'));
    await tester.pumpAndSettle();
    expect(find.text('Last 1 rides'), findsOneWidget);
    final chartSize =
        tester.getSize(find.byKey(const ValueKey('stock_trend_chart')));
    expect(chartSize.width, greaterThan(0));
    expect(chartSize.height, 132);

    await tester.drag(find.byType(ListView).first, const Offset(0, -900));
    await tester.pumpAndSettle();
    await tester.tap(find.byIcon(Icons.edit_rounded).first);
    await tester.pumpAndSettle();
    expect(find.text('Edit ride details'), findsOneWidget);
    expect(find.text('Trip distance'), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
  });

  testWidgets('Settings language changes on the same screen', (tester) async {
    SharedPreferences.setMockInitialValues({});
    await languageController.setArabic(false);
    await tester.pumpWidget(const MaterialApp(home: SettingsScreen()));
    await tester.pumpAndSettle();

    expect(find.text('Settings'), findsOneWidget);
    await tester.drag(find.byType(ListView), const Offset(0, -700));
    await tester.pumpAndSettle();
    await tester.tap(find.text('العربية'));
    await tester.pumpAndSettle();
    expect(find.text('الإعدادات'), findsOneWidget);

    await languageController.setArabic(false);
  });

  test('Final fare persists and keeps the acceptance decision', () async {
    SharedPreferences.setMockInitialValues({});
    final store = RideHistoryStore(userId: 'test-user');
    final ride = Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      createdAt: DateTime(2026, 6, 30, 12),
      isExplicitDecision: true,
    );
    await store.add(ride);
    await store.update(ride.withFinalFare(120));

    final saved = (await store.load()).single;
    expect(saved.fare, 100);
    expect(saved.finalFare, 120);
    expect(saved.effectiveRate, 12);
    expect(saved.isGood, isTrue);
  });

  test('History edits recalculate rate from trip distance only', () {
    final ride = Ride(
      fare: 100,
      pickupKm: 5,
      tripKm: 10,
      rate: 100 / 15,
      isGood: false,
      createdAt: DateTime(2026, 7, 2),
    );

    final edited = ride.withHistoryEdits(
      finalFare: 120,
      tripKm: 12,
      minimumRate: 8,
    );

    expect(edited.pickupKm, 5); // Preserved for analysis, hidden in History.
    expect(edited.tripKm, 12);
    expect(edited.effectiveRate, 10);
    expect(edited.isGood, isTrue);
  });

  test('Trip Analyzer calculates real costs and hourly net', () {
    const settings = AnalyzerSettings(
      fuelPricePerLiter: 20,
      fuelConsumptionPer100Km: 10,
      maintenanceCostPerKm: 1,
      dailyTarget: 1000,
    );
    final ride = Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      pickupMinutes: 10,
      tripMinutes: 20,
    );

    final analysis = TripAnalysis.fromRide(ride, settings);
    expect(analysis.fuelLiters, 1);
    expect(analysis.fuelCost, 20);
    expect(analysis.maintenanceCost, 10);
    expect(analysis.netProfit, 70);
    expect(analysis.netPerKm, 7);
    expect(analysis.netPerHour, 140);
  });

  test('Long pickup does not reject a ride with a good rate', () {
    const settings = AppSettings(
      minimumRate: 8,
      maximumPickupDistance: 1,
      minimumFare: 0,
      useTotalDistance: true,
      arabicLanguage: false,
    );

    final isGood = AnalyzerService(settings: settings).isGoodRide(
      fare: 162.8,
      pickupDistance: 12,
      tripDistance: 8,
    );

    expect(isGood, isTrue); // 162.8 / 20 = 8.14 EGP/km
  });

  testWidgets('Trip Analyzer fits a small phone', (tester) async {
    tester.view.physicalSize = const Size(320, 640);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    SharedPreferences.setMockInitialValues({
      AnalyzerSettings.fuelPriceKey: 20.0,
      AnalyzerSettings.consumptionKey: 10.0,
      AnalyzerSettings.maintenanceKey: 1.0,
      AnalyzerSettings.dailyTargetKey: 1000.0,
    });
    final ride = Ride(
      fare: 100,
      pickupKm: 2,
      tripKm: 8,
      rate: 10,
      isGood: true,
      pickupMinutes: 10,
      tripMinutes: 20,
      createdAt: DateTime(2026, 7, 1, 12),
    );

    await tester.pumpWidget(MaterialApp(
      home: TripAnalyzerScreen(ride: ride),
      routes: {'/settings': (_) => const SettingsScreen()},
    ));
    await tester.pumpAndSettle();

    expect(find.text('Expected net profit 70.00 EGP'), findsOneWidget);
    expect(find.text('140.00 EGP'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
