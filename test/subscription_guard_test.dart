import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tripvalue/models/user_entitlement.dart';
import 'package:tripvalue/screens/subscription_guard_screen.dart';

UserEntitlement _entitlement({
  required bool hasAccess,
  String status = 'active',
  bool isEnabled = true,
}) {
  return UserEntitlement(
    hasAccess: hasAccess,
    status: status,
    source: 'test',
    isEnabled: isEnabled,
    isLifetime: false,
    planNameEn: 'Test Plan',
  );
}

Widget _app({
  required Future<UserEntitlement> Function() loader,
  Future<void> Function()? signOut,
}) {
  return MaterialApp(
    theme: ThemeData.dark(useMaterial3: true),
    home: SubscriptionGuardScreen(
      entitlementLoader: loader,
      sessionChecker: () => true,
      signOut: signOut ?? () async {},
      dashboardBuilder: (_) => const Scaffold(body: Text('GUARDED DASHBOARD')),
      loginBuilder: (_) => const Scaffold(body: Text('GUARDED LOGIN')),
    ),
  );
}

void main() {
  testWidgets('valid entitlement permits dashboard navigation', (tester) async {
    await tester.pumpWidget(
      _app(loader: () async => _entitlement(hasAccess: true)),
    );
    await tester.pumpAndSettle();

    expect(find.text('GUARDED DASHBOARD'), findsOneWidget);
  });

  testWidgets('inactive entitlement shows a non-dismissible dialog',
      (tester) async {
    await tester.pumpWidget(
      _app(
          loader: () async =>
              _entitlement(hasAccess: false, status: 'inactive')),
    );
    await tester.pumpAndSettle();

    expect(find.text('Subscription Required'), findsOneWidget);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.text('Subscription Required'), findsOneWidget);
    expect(find.text('GUARDED DASHBOARD'), findsNothing);
  });

  testWidgets('Cancel signs out and clears the navigation stack',
      (tester) async {
    var signedOut = false;
    await tester.pumpWidget(
      _app(
        loader: () async => _entitlement(hasAccess: false),
        signOut: () async => signedOut = true,
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();

    expect(signedOut, isTrue);
    expect(find.text('GUARDED LOGIN'), findsOneWidget);
  });

  testWidgets('Subscribe keeps the user blocked and shows coming soon',
      (tester) async {
    await tester.pumpWidget(
      _app(loader: () async => _entitlement(hasAccess: false)),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.text('Subscribe'));
    await tester.pump();

    expect(find.text('The subscription page is coming soon.'), findsOneWidget);
    expect(find.text('Subscription Required'), findsOneWidget);
    expect(find.text('GUARDED DASHBOARD'), findsNothing);
  });

  testWidgets('RPC error displays Retry and Logout', (tester) async {
    await tester.pumpWidget(
      _app(loader: () async => throw Exception('network unavailable')),
    );
    await tester.pumpAndSettle();

    expect(find.text('Unable to verify your subscription.'), findsOneWidget);
    expect(find.text('Retry'), findsOneWidget);
    expect(find.text('Logout'), findsOneWidget);
  });

  testWidgets('disabled entitlement is blocked even if hasAccess is true',
      (tester) async {
    await tester.pumpWidget(
      _app(
        loader: () async => _entitlement(hasAccess: true, isEnabled: false),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Subscription Required'), findsOneWidget);
    expect(find.text('GUARDED DASHBOARD'), findsNothing);
  });
}
