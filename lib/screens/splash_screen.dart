import 'package:flutter/material.dart';

import '../services/auth_service.dart';
import 'auth/login_screen.dart';
import 'startup_screen.dart';
import 'subscription_guard_screen.dart';

class SplashScreen extends StatefulWidget {
  const SplashScreen({
    super.key,
    this.isLoggedInOverride,
    this.loginBuilder,
    this.subscriptionGuardBuilder,
  });

  /// Test seam only. Production keeps using the current Supabase session when
  /// this callback is not supplied.
  final Future<bool> Function()? isLoggedInOverride;
  final WidgetBuilder? loginBuilder;
  final WidgetBuilder? subscriptionGuardBuilder;

  @override
  State<SplashScreen> createState() => _SplashScreenState();
}

class _SplashScreenState extends State<SplashScreen> {
  bool _navigated = false;

  Future<void> _finish() async {
    if (!mounted || _navigated) return;
    _navigated = true;
    final authenticated = widget.isLoggedInOverride != null
        ? await widget.isLoggedInOverride!()
        : AuthService.currentSession != null;
    if (!mounted) return;
    Navigator.of(context).pushAndRemoveUntil(
      MaterialPageRoute<void>(
        builder: (context) => authenticated
            ? widget.subscriptionGuardBuilder?.call(context) ??
                const SubscriptionGuardScreen()
            : widget.loginBuilder?.call(context) ?? const LoginScreen(),
      ),
      (_) => false,
    );
  }

  @override
  Widget build(BuildContext context) => StartupScreen(onComplete: _finish);
}
