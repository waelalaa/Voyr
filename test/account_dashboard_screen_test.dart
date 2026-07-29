import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tripvalue/models/user_entitlement.dart';
import 'package:tripvalue/models/user_profile.dart';
import 'package:tripvalue/screens/account_dashboard_screen.dart';

void main() {
  testWidgets('Account Dashboard shows name, username, and email',
      (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        theme: ThemeData.dark(useMaterial3: true),
        home: AccountDashboardScreen(
          profileLoader: () async => const UserProfile(
            id: 'user-1',
            fullName: 'Legacy Name',
            firstName: 'Wael',
            lastName: 'Mohamed',
            username: 'waelalaa',
            email: 'wael@example.com',
            preferredLanguage: 'en',
          ),
          entitlementLoader: () async => const UserEntitlement(
            hasAccess: true,
            status: 'active',
            source: 'activation_code',
            isEnabled: true,
            isLifetime: true,
          ),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();

    expect(find.text('Wael Mohamed'), findsOneWidget);
    expect(find.text('@waelalaa'), findsOneWidget);
    expect(find.text('wael@example.com'), findsOneWidget);
    expect(find.text('Lifetime Access'), findsOneWidget);
  });
}
