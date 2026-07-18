import 'package:supabase_flutter/supabase_flutter.dart';

import '../core/supabase/supabase_initializer.dart';

class AuthService {
  AuthService._();

  static SupabaseClient get _client => SupabaseInitializer.client;

  static User? get currentUser => _client.auth.currentUser;

  static Session? get currentSession => _client.auth.currentSession;

  static bool get isLoggedIn => currentSession != null;

  static Stream<AuthState> get authStateChanges =>
      _client.auth.onAuthStateChange;

  static Future<AuthResponse> signIn({
    required String email,
    required String password,
  }) async {
    final normalizedEmail = email.trim().toLowerCase();

    if (normalizedEmail.isEmpty) {
      throw const AuthException('Email address is required.');
    }

    if (password.isEmpty) {
      throw const AuthException('Password is required.');
    }

    return _client.auth.signInWithPassword(
      email: normalizedEmail,
      password: password,
    );
  }

  static Future<AuthResponse> signUp({
    required String email,
    required String password,
    required String fullName,
    String? phone,
  }) async {
    final normalizedEmail = email.trim().toLowerCase();
    final normalizedFullName = fullName.trim();
    final normalizedPhone = phone?.trim();

    if (normalizedEmail.isEmpty) {
      throw const AuthException('Email address is required.');
    }

    if (password.length < 6) {
      throw const AuthException(
        'Password must contain at least 6 characters.',
      );
    }

    if (normalizedFullName.isEmpty) {
      throw const AuthException('Full name is required.');
    }

    return _client.auth.signUp(
      email: normalizedEmail,
      password: password,
      data: {
        'full_name': normalizedFullName,
        'phone': normalizedPhone,
        'preferred_language': 'ar',
      },
      emailRedirectTo: 'com.tripvalue.app://login-callback',
    );
  }

  static Future<void> sendPasswordResetEmail({
    required String email,
  }) async {
    final normalizedEmail = email.trim().toLowerCase();

    if (normalizedEmail.isEmpty) {
      throw const AuthException('Email address is required.');
    }

    await _client.auth.resetPasswordForEmail(
      normalizedEmail,
      redirectTo: 'com.tripvalue.app://reset-password',
    );
  }

  static Future<UserResponse> updatePassword({
    required String newPassword,
  }) async {
    if (newPassword.length < 6) {
      throw const AuthException(
        'Password must contain at least 6 characters.',
      );
    }

    return _client.auth.updateUser(
      UserAttributes(password: newPassword),
    );
  }

  static Future<void> signOut() async {
    await _client.auth.signOut();
  }
}