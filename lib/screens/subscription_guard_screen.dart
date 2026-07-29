import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../core/language_controller.dart';
import '../models/user_entitlement.dart';
import '../services/auth_service.dart';
import '../services/entitlement_service.dart';
import '../services/profile_service.dart';
import '../widgets/subscription_required_dialog.dart';
import '../screens/auth/login_screen.dart';
import '../screens/dashboard_screen.dart';
import '../screens/subscription_plans_screen.dart';
import '../widgets/activation_code_dialog.dart';
import '../widgets/subscription_watchdog.dart';

class SubscriptionGuardScreen extends StatefulWidget {
  const SubscriptionGuardScreen({
    super.key,
    this.entitlementLoader,
    this.sessionChecker,
    this.signOut,
    this.dashboardBuilder,
    this.loginBuilder,
  });

  final Future<UserEntitlement> Function()? entitlementLoader;
  final bool Function()? sessionChecker;
  final Future<void> Function()? signOut;
  final WidgetBuilder? dashboardBuilder;
  final WidgetBuilder? loginBuilder;

  @override
  State<SubscriptionGuardScreen> createState() =>
      _SubscriptionGuardScreenState();
}

class _SubscriptionGuardScreenState extends State<SubscriptionGuardScreen> {
  bool _loading = true;
  bool _requestRunning = false;
  bool _navigated = false;
  bool _dialogShown = false;
  bool _logoutRunning = false;
  bool _failed = false;
  UserEntitlement? _blockedEntitlement;

  bool get _ar => languageController.isArabic;
  bool get _hasSession =>
      widget.sessionChecker?.call() ?? AuthService.currentSession != null;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) => _verify());
  }

  Future<void> _verify() async {
    if (!mounted || _requestRunning || _navigated) return;
    if (!_hasSession) {
      _goToLogin();
      return;
    }
    _requestRunning = true;
    if (mounted) {
      setState(() {
        _loading = true;
        _failed = false;
      });
    }
    try {
      final entitlement = await (widget.entitlementLoader ??
              EntitlementService.getMyAccessStatus)
          .call();
      if (!mounted || _navigated) return;
      if (entitlement.hasAccess && entitlement.isEnabled) {
        _goToDashboard();
      } else {
        setState(() {
          _loading = false;
          _blockedEntitlement = entitlement;
        });
        _showBlockedDialog();
      }
    } catch (error) {
      if (kDebugMode) debugPrint('Subscription verification failed: $error');
      if (!mounted || _navigated) return;
      setState(() {
        _loading = false;
        _failed = true;
      });
    } finally {
      _requestRunning = false;
    }
  }

  void _goToDashboard() {
  if (!mounted || _navigated) return;
  _navigated = true;
  Navigator.of(context).pushAndRemoveUntil(
    MaterialPageRoute<void>(
      builder: (context) => SubscriptionWatchdog(
        child: widget.dashboardBuilder?.call(context) ?? const DashboardScreen(),
      ),
    ),
    (_) => false,
  );
}

  void _goToLogin() {
    if (!mounted || _navigated) return;
    _navigated = true;
    Navigator.of(context).pushAndRemoveUntil(
      MaterialPageRoute<void>(
        builder: (context) =>
            widget.loginBuilder?.call(context) ?? const LoginScreen(),
      ),
      (_) => false,
    );
  }

  void _showBlockedDialog() {
    if (_dialogShown || _blockedEntitlement == null || !mounted) return;
    _dialogShown = true;
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      if (!mounted || _navigated) return;
      await showDialog<void>(
        context: context,
        barrierDismissible: false,
        builder: (_) => SubscriptionRequiredDialog(
          entitlement: _blockedEntitlement!,
          onCancel: _logout,
          onSubscribe: _openSubscriptionPlans,
          onEnterActivationCode: () async {
          final activated = await showDialog<bool>(
             context: context,
             builder: (_) => const ActivationCodeDialog(),
          );

          if (activated == true && mounted) {
            Navigator.of(context).pop();
             _dialogShown = false;
            await _verify();
          }
         },
        ),
      );
      if (mounted && !_navigated) _dialogShown = false;
    });
  }

  Future<void> _openSubscriptionPlans() async {
    if (!mounted) return;

    Navigator.of(context).pop();
    _dialogShown = false;

    await Navigator.of(context).push(
      MaterialPageRoute<void>(
        builder: (_) => const SubscriptionPlansScreen(),
      ),
    );

    if (mounted && !_navigated) {
      _showBlockedDialog();
    }
  }

  Future<void> _logout() async {
    if (_logoutRunning || _navigated) return;
    _logoutRunning = true;
    try {
      await (widget.signOut ?? AuthService.signOut).call();
      EntitlementService.clearCache();
      ProfileService.clearCache();
      if (!mounted) return;
      _goToLogin();
    } catch (error) {
      if (kDebugMode) debugPrint('Subscription logout failed: $error');
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(_ar
              ? 'تعذر تسجيل الخروج. يرجى المحاولة مرة أخرى.'
              : 'Unable to log out. Please try again.'),
        ),
      );
    } finally {
      _logoutRunning = false;
    }
  }

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: false,
      child: Scaffold(
        body: SafeArea(
          child: SingleChildScrollView(
            padding: const EdgeInsets.all(24),
            child: Center(
              child: _failed
                  ? Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        const Icon(Icons.cloud_off_rounded, size: 54),
                        const SizedBox(height: 18),
                        Text(
                          _ar
                              ? 'تعذر التحقق من اشتراكك.'
                              : 'Unable to verify your subscription.',
                          textAlign: TextAlign.center,
                          style: Theme.of(context).textTheme.titleLarge,
                        ),
                        const SizedBox(height: 22),
                        FilledButton.icon(
                          onPressed: _requestRunning ? null : _verify,
                          icon: const Icon(Icons.refresh_rounded),
                          label: Text(
                              _ar ? 'إعادة المحاولة' : 'Retry'),
                        ),
                        TextButton.icon(
                          onPressed: _logoutRunning ? null : _logout,
                          icon: const Icon(Icons.logout_rounded),
                          label:
                              Text(_ar ? 'تسجيل الخروج' : 'Logout'),
                        ),
                      ],
                    )
                  : Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          Icons.route_rounded,
                          size: 68,
                          color: Theme.of(context).colorScheme.primary,
                        ),
                        const SizedBox(height: 18),
                        const Text(
                          'TripValue',
                          style: TextStyle(
                              fontSize: 28, fontWeight: FontWeight.w900),
                        ),
                        const SizedBox(height: 22),
                        if (_loading) const CircularProgressIndicator(),
                      ],
                    ),
            ),
          ),
        ),
      ),
    );
  }
}
