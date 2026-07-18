import 'dart:async';

import 'package:app_links/app_links.dart';
import 'package:flutter/material.dart';

import '../screens/auth/login_screen.dart';
import '../screens/auth/reset_password_screen.dart';
import '../screens/dashboard_screen.dart';
import 'auth_service.dart';

class DeepLinkService {
  DeepLinkService(this.navigatorKey);

  final GlobalKey<NavigatorState> navigatorKey;
  final AppLinks _appLinks = AppLinks();
  StreamSubscription<Uri>? _subscription;
  String? _lastHandledLink;
  bool _initialized = false;

  Future<void> initialize() async {
    if (_initialized) return;
    _initialized = true;
    final initialLink = await _appLinks.getInitialLink();
    if (initialLink != null) _scheduleHandle(initialLink);
    _subscription = _appLinks.uriLinkStream.listen(_scheduleHandle);
  }

  void _scheduleHandle(Uri uri) {
    WidgetsBinding.instance.addPostFrameCallback((_) => _handle(uri));
  }

  void _handle(Uri uri) {
    if (uri.scheme != 'com.tripvalue.app' ||
        _lastHandledLink == uri.toString()) {
      return;
    }
    final navigator = navigatorKey.currentState;
    if (navigator == null) {
      _scheduleHandle(uri);
      return;
    }
    _lastHandledLink = uri.toString();
    if (uri.host == 'reset-password') {
      navigator.push(
        MaterialPageRoute<void>(builder: (_) => const ResetPasswordScreen()),
      );
    } else if (uri.host == 'login-callback') {
      final destination = AuthService.isLoggedIn
          ? const DashboardScreen()
          : const LoginScreen();
      navigator.pushAndRemoveUntil(
        MaterialPageRoute<void>(builder: (_) => destination),
        (_) => false,
      );
    }
  }

  Future<void> dispose() async {
    await _subscription?.cancel();
  }
}
