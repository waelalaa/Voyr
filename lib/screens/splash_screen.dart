import 'package:flutter/material.dart';

import '../services/auth_service.dart';
import 'dashboard_screen.dart';

class SplashScreen extends StatefulWidget {
  const SplashScreen({
    super.key,
    this.isLoggedInOverride,
    this.loginBuilder,
    this.subscriptionGuardBuilder,
  });

  final Future<bool> Function()? isLoggedInOverride;
  final WidgetBuilder? loginBuilder;
  final WidgetBuilder? subscriptionGuardBuilder;

  @override
  State<SplashScreen> createState() => _SplashScreenState();
}

class _SplashScreenState extends State<SplashScreen> {
  bool _isLoading = true;
  bool _isLoggedIn = false;

  @override
  void initState() {
    super.initState();
    _checkAuthentication();
  }

  Future<void> _checkAuthentication() async {
    // مدة قصيرة لإظهار شاشة البداية وتجهيز التطبيق.
    await Future<void>.delayed(const Duration(milliseconds: 800));

    if (!mounted) return;

    final isLoggedIn = widget.isLoggedInOverride != null
        ? await widget.isLoggedInOverride!()
        : AuthService.isLoggedIn;

    if (!mounted) return;

    setState(() {
      _isLoggedIn = isLoggedIn;
      _isLoading = false;
    });
  }

  @override
  Widget build(BuildContext context) {
    if (_isLoading) {
      return const Scaffold(
        body: Center(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                Icons.route_rounded,
                size: 72,
                color: Colors.teal,
              ),
              SizedBox(height: 18),
              Text(
                'TripValue',
                style: TextStyle(
                  fontSize: 28,
                  fontWeight: FontWeight.bold,
                ),
              ),
              SizedBox(height: 22),
              CircularProgressIndicator(),
            ],
          ),
        ),
      );
    }

    if (_isLoggedIn) {
      return widget.subscriptionGuardBuilder?.call(context) ??
          const DashboardScreen();
    }

    if (widget.loginBuilder != null) {
      return widget.loginBuilder!(context);
    }

    // شاشة مؤقتة فقط لحين إنشاء Login Screen في الخطوة التالية.
    return const Scaffold(
      body: Center(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                Icons.lock_outline_rounded,
                size: 70,
                color: Colors.teal,
              ),
              SizedBox(height: 16),
              Text(
                'Login Required',
                style: TextStyle(
                  fontSize: 24,
                  fontWeight: FontWeight.bold,
                ),
              ),
              SizedBox(height: 10),
              Text(
                'The login screen will be connected in the next step.',
                textAlign: TextAlign.center,
              ),
            ],
          ),
        ),
      ),
    );
  }
}
