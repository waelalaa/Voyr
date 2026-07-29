import 'package:flutter/material.dart';

import '../core/language_controller.dart';
import '../models/user_entitlement.dart';

class SubscriptionRequiredDialog extends StatefulWidget {
  const SubscriptionRequiredDialog({
    required this.entitlement,
    required this.onCancel,
    required this.onSubscribe,
    this.onEnterActivationCode,
    super.key,
  });

  final UserEntitlement entitlement;
  final Future<void> Function() onCancel;
  final Future<void> Function() onSubscribe;
  final Future<void> Function()? onEnterActivationCode;

  @override
  State<SubscriptionRequiredDialog> createState() =>
      _SubscriptionRequiredDialogState();
}

class _SubscriptionRequiredDialogState
    extends State<SubscriptionRequiredDialog> {
  bool _cancelBusy = false;
  bool _subscribeBusy = false;

  bool get _ar => languageController.isArabic;

  String get _message {
    switch (widget.entitlement.status.toLowerCase()) {
      case 'expired':
        return _ar
            ? 'انتهى اشتراكك. يجب وجود اشتراك فعال لمتابعة استخدام TripValue.'
            : 'Your subscription has expired. An active subscription is required to continue using TripValue.';
      case 'suspended':
        return _ar
            ? 'حسابك موقوف حاليًا. يرجى التواصل مع الدعم.'
            : 'Your account is currently suspended. Please contact support.';
      case 'revoked':
        return _ar
            ? 'تم إلغاء صلاحية هذا الحساب. يرجى التواصل مع الدعم.'
            : 'Access to this account has been revoked. Please contact support.';
      default:
        return _ar
            ? 'يجب وجود اشتراك فعال لمتابعة استخدام TripValue.'
            : 'An active subscription is required to continue using TripValue.';
    }
  }

  Future<void> _cancel() async {
    if (_cancelBusy || _subscribeBusy) return;
    setState(() => _cancelBusy = true);
    try {
      await widget.onCancel();
    } finally {
      if (mounted) setState(() => _cancelBusy = false);
    }
  }

  Future<void> _subscribe() async {
    if (_cancelBusy || _subscribeBusy) return;
    setState(() => _subscribeBusy = true);
    try {
      await widget.onSubscribe();
    } finally {
      if (mounted) setState(() => _subscribeBusy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final entitlement = widget.entitlement;
    final scheme = Theme.of(context).colorScheme;
    final plan =
        _ar ? entitlement.displayPlanNameAr : entitlement.displayPlanNameEn;
    final expiry = entitlement.expiresAt?.toLocal();
    return PopScope(
      canPop: false,
      child: SafeArea(
        child: AlertDialog(
          icon: Icon(Icons.lock_rounded, color: scheme.primary, size: 36),
          title: Text(
              _ar ? 'الاشتراك مطلوب' : 'Subscription Required'),
          content: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 420),
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(_message),
                  const SizedBox(height: 18),
                  _Detail(label: _ar ? 'الخطة' : 'Plan', value: plan),
                  _Detail(
                    label: _ar ? 'الحالة' : 'Status',
                    value: entitlement.status,
                  ),
                  if (!entitlement.isLifetime && expiry != null)
                    _Detail(
                      label: _ar ? 'تاريخ الانتهاء' : 'Expires',
                      value:
                          '${expiry.day.toString().padLeft(2, '0')}/${expiry.month.toString().padLeft(2, '0')}/${expiry.year}',
                    ),
                ],
              ),
            ),
          ),
          actions: [
            SizedBox(
              width: double.maxFinite,
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  FilledButton(
                    onPressed:
                        _cancelBusy || _subscribeBusy ? null : _subscribe,
                    child: _subscribeBusy
                        ? const SizedBox.square(
                            dimension: 18,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          )
                        : Text(_ar ? 'الاشتراك' : 'Subscribe'),
                  ),
                  if (widget.onEnterActivationCode != null) ...[
                    const SizedBox(height: 8),
                    OutlinedButton(
                      onPressed: _cancelBusy || _subscribeBusy
                          ? null
                          : widget.onEnterActivationCode,
                      child: Text(
                        _ar
                            ? 'إدخال كود التفعيل'
                            : 'Enter Activation Code',
                      ),
                    ),
                  ],
                  const SizedBox(height: 4),
                  TextButton(
                    onPressed: _cancelBusy || _subscribeBusy ? null : _cancel,
                    child: _cancelBusy
                        ? const SizedBox.square(
                            dimension: 18,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          )
                        : Text(_ar ? 'إلغاء' : 'Cancel'),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _Detail extends StatelessWidget {
  const _Detail({required this.label, required this.value});

  final String label;
  final String value;

  @override
  Widget build(BuildContext context) => Padding(
        padding: const EdgeInsets.only(top: 8),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('$label: ',
                style: const TextStyle(fontWeight: FontWeight.w800)),
            Expanded(child: Text(value)),
          ],
        ),
      );
}
