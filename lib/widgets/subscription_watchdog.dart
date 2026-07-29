import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../app/tripvalue_app.dart';
import '../services/entitlement_service.dart';

/// يراقب حالة الاشتراك دوريًا أثناء استخدام التطبيق،
/// ويرجّع المستخدم لشاشة الاشتراك فورًا لو تم إلغاء اشتراكه.
class SubscriptionWatchdog extends StatefulWidget {
  const SubscriptionWatchdog({required this.child, super.key});

  final Widget child;

  @override
  State<SubscriptionWatchdog> createState() => _SubscriptionWatchdogState();
}

class _SubscriptionWatchdogState extends State<SubscriptionWatchdog>
    with WidgetsBindingObserver {
  Timer? _timer;
  bool _checking = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _timer = Timer.periodic(const Duration(minutes: 5), (_) => _check());
  }

  @override
  void dispose() {
    _timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _check();
    }
  }

  Future<void> _check() async {
    if (_checking) return;
    _checking = true;
    try {
      final entitlement = await EntitlementService.getMyAccessStatus();
      final stillValid = entitlement.hasAccess && entitlement.isEnabled;

      if (!stillValid) {
        final navigator = rootNavigatorKey.currentState;
        navigator?.pushNamedAndRemoveUntil(
          '/subscription-guard',
          (_) => false,
        );
      }
    } catch (error) {
      // مشكلة شبكة مؤقتة - منسيبش المستخدم يتقفل بره الغلط،
      // هنعيد المحاولة تاني في الدورة الجاية.
      if (kDebugMode) debugPrint('Watchdog check failed: $error');
    } finally {
      _checking = false;
    }
  }

  @override
  Widget build(BuildContext context) => widget.child;
}