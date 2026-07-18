import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tripvalue/models/user_entitlement.dart';
import 'package:tripvalue/models/user_profile.dart';
import 'package:tripvalue/widgets/account_drawer.dart';

Widget _testApp({
  UserEntitlement? entitlement,
  Future<void> Function()? onLogout,
  Future<void> Function()? onPickAvatar,
  UserProfile? profile,
  bool isAvatarUploading = false,
}) {
  return MaterialApp(
    theme: ThemeData.dark(useMaterial3: true),
    home: Scaffold(
      body: AccountDrawer(
        entitlement: entitlement,
        isLoading: false,
        accountEmail: 'driver@example.com',
        profile: profile,
        isAvatarUploading: isAvatarUploading,
        onPickAvatar: onPickAvatar ?? () async {},
        onRefresh: () async {},
        onLogout: onLogout ?? () async {},
      ),
    ),
  );
}

void main() {
  testWidgets('Drawer renders account email and safe null fallback',
      (tester) async {
    await tester.pumpWidget(_testApp());

    expect(find.text('driver@example.com'), findsOneWidget);
    expect(find.text('Unable to load account status.'), findsOneWidget);
  });

  testWidgets('Drawer shows profile name, initials, email, and Home',
      (tester) async {
    await tester.pumpWidget(
      _testApp(
        profile: const UserProfile(
          id: 'user-1',
          fullName: 'Wael Alaa',
          email: 'driver@example.com',
          preferredLanguage: 'en',
        ),
      ),
    );

    expect(find.text('Wael Alaa'), findsOneWidget);
    expect(find.text('WA'), findsOneWidget);
    expect(find.text('driver@example.com'), findsOneWidget);
    expect(find.text('Home'), findsOneWidget);
    expect(find.text('Dashboard'), findsNothing);
    expect(find.text('TripValue'), findsNothing);
  });

  testWidgets('Avatar tap invokes upload callback once', (tester) async {
    var calls = 0;
    await tester.pumpWidget(_testApp(onPickAvatar: () async => calls++));

    await tester.tap(find.byKey(const Key('account-avatar-button')));
    await tester.pump();
    expect(calls, 1);
  });

  testWidgets('Avatar loading state prevents taps', (tester) async {
    var calls = 0;
    await tester.pumpWidget(
      _testApp(
        isAvatarUploading: true,
        onPickAvatar: () async => calls++,
      ),
    );

    await tester.tap(find.byKey(const Key('account-avatar-button')));
    await tester.pump();
    expect(calls, 0);
  });

  testWidgets('Lifetime entitlement displays Lifetime License', (tester) async {
    await tester.pumpWidget(
      _testApp(
        entitlement: const UserEntitlement(
          hasAccess: true,
          status: 'active',
          source: 'activation_code',
          isEnabled: true,
          isLifetime: true,
        ),
      ),
    );

    expect(find.text('Lifetime License'), findsOneWidget);
    expect(find.byIcon(Icons.all_inclusive_rounded), findsOneWidget);
    expect(find.textContaining('remaining'), findsNothing);
  });

  testWidgets('Trial entitlement displays remaining days', (tester) async {
    await tester.pumpWidget(
      _testApp(
        entitlement: UserEntitlement(
          hasAccess: true,
          status: 'trial',
          source: 'trial',
          isEnabled: true,
          isLifetime: false,
          remainingDays: 12,
          expiresAt: DateTime.utc(2026, 7, 28),
          billingPeriod: 'trial',
        ),
      ),
    );

    expect(find.text('14-Day Free Trial'), findsOneWidget);
    expect(find.text('12 days remaining'), findsOneWidget);
  });

  testWidgets('Logout confirmation invokes callback', (tester) async {
    var logoutCalled = false;
    await tester.pumpWidget(
      _testApp(onLogout: () async => logoutCalled = true),
    );

    await tester.tap(find.text('Logout'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(FilledButton, 'Logout'));
    await tester.pumpAndSettle();

    expect(logoutCalled, isTrue);
  });
}
