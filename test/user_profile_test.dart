import 'package:flutter_test/flutter_test.dart';
import 'package:tripvalue/models/user_profile.dart';

void main() {
  group('UserProfile email display-name fallback', () {
    for (final entry in <String, String>{
      'wael.mohamed@gmail.com': 'Wael Mohamed',
      'wael_mohamed@gmail.com': 'Wael Mohamed',
      'wael-mohamed@gmail.com': 'Wael Mohamed',
      'wael.mohamed.alaa@gmail.com': 'Wael Mohamed Alaa',
    }.entries) {
      test('${entry.key} becomes ${entry.value}', () {
        final profile = UserProfile.fromJson(
          const {'id': 'user-1', 'full_name': ''},
          email: entry.key,
        );

        expect(profile.displayName, entry.value);
      });
    }

    test('stored full_name takes priority over email fallback', () {
      final profile = UserProfile.fromJson(
        const {'id': 'user-1', 'full_name': 'Wael Alaa Mohamed'},
        email: 'wael.mohamed@gmail.com',
      );

      expect(profile.displayName, 'Wael Alaa Mohamed');
    });

    test('first and last names have priority and are joined by one space', () {
      final profile = UserProfile.fromJson(
        const {
          'id': 'user-1',
          'first_name': '  Wael ',
          'last_name': ' Mohamed  ',
          'full_name': 'Legacy Name',
          'username': 'legacy_user',
        },
        email: 'email.name@example.com',
      );

      expect(profile.displayName, 'Wael Mohamed');
      expect(profile.displayName, isNot(contains('.')));
    });

    test('single first or last name is supported', () {
      expect(
        UserProfile.fromJson(
          const {'id': '1', 'first_name': 'Wael'},
        ).displayName,
        'Wael',
      );
      expect(
        UserProfile.fromJson(
          const {'id': '2', 'last_name': 'Mohamed'},
        ).displayName,
        'Mohamed',
      );
    });

    test('username is used before email and formatted safely', () {
      final profile = UserProfile.fromJson(
        const {'id': 'user-1', 'username': 'waelalaa'},
        email: 'email.name@example.com',
      );

      expect(profile.displayName, 'waelalaa');
      expect(profile.formattedUsername, '@waelalaa');
    });

    test('missing username does not produce an empty at-sign', () {
      final profile = UserProfile.fromJson(
        const {'id': 'user-1', 'username': '  '},
        email: 'email.name@example.com',
      );

      expect(profile.formattedUsername, isNull);
    });

    test('Arabic email words are not case-transformed', () {
      final profile = UserProfile.fromJson(
        const {'id': 'user-1', 'full_name': ''},
        email: 'وائل_محمد@example.com',
      );

      expect(profile.displayName, 'وائل محمد');
    });
  });
}
