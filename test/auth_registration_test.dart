import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:supabase_flutter/supabase_flutter.dart';
import 'package:tripvalue/screens/auth/register_screen.dart';
import 'package:tripvalue/services/auth_service.dart';

void main() {
  group('registration username and metadata', () {
    test('accepts supported usernames and rejects unsupported values', () {
      for (final value in ['waelalaa', 'wael_alaa', 'driver2026']) {
        expect(AuthService.isValidUsername(value), isTrue, reason: value);
      }
      for (final value in [
        'wa',
        'wael.alaa',
        'wael-alaa',
        'Wael Alaa',
        'وائل',
      ]) {
        expect(AuthService.isValidUsername(value), isFalse, reason: value);
      }
    });

    test('normalizes username and builds complete auth metadata', () {
      final metadata = AuthService.buildSignUpMetadata(
        username: '  Wael_Alaa  ',
        firstName: '  Wael ',
        lastName: ' Mohamed  ',
        preferredLanguage: 'en',
        extra: const {'existing_key': 'preserved'},
      );

      expect(metadata, containsPair('username', 'wael_alaa'));
      expect(metadata, containsPair('first_name', 'Wael'));
      expect(metadata, containsPair('last_name', 'Mohamed'));
      expect(metadata, containsPair('full_name', 'Wael Mohamed'));
      expect(metadata, containsPair('preferred_language', 'en'));
      expect(metadata, containsPair('existing_key', 'preserved'));
    });

    test('duplicate username gets a friendly bilingual error', () {
      const error = AuthException(
        'duplicate key violates unique constraint profiles_username_key',
      );
      expect(
        AuthService.friendlyError(error),
        'This username is already taken. Choose another one.',
      );
      expect(
        AuthService.friendlyError(error, isArabic: true),
        'اسم المستخدم مستخدم بالفعل، اختر اسمًا آخر.',
      );
    });
  });

  testWidgets('confirmation password must match password', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        theme: ThemeData.dark(useMaterial3: true),
        home: const RegisterScreen(),
      ),
    );

    await tester.enterText(
      find.widgetWithText(TextFormField, 'Password'),
      'secret1',
    );
    await tester.enterText(
      find.widgetWithText(TextFormField, 'Confirm Password'),
      'secret2',
    );
    await tester.tap(find.widgetWithText(FilledButton, 'Create Account'));
    await tester.pump();

    expect(find.text('Passwords do not match.'), findsOneWidget);
  });
}
