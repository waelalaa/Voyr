import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../config/payment_config.dart';
import '../core/language_controller.dart';
import '../models/subscription_plan_option.dart';
import 'payment_request_screen.dart';

class ManualPaymentScreen extends StatelessWidget {
  const ManualPaymentScreen({
    super.key,
    required this.plan,
    required this.amountEgp,
  });

  final SubscriptionPlanOption plan;
  final int amountEgp;

  bool get _ar => languageController.isArabic;

  Future<void> _copy(BuildContext context, String value) async {
    await Clipboard.setData(ClipboardData(text: value));
    if (!context.mounted) return;

    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(_ar ? 'تم النسخ.' : 'Copied.')),
    );
  }

  @override
  Widget build(BuildContext context) {
    final planName = plan == SubscriptionPlanOption.monthly
        ? (_ar ? 'الخطة الشهرية' : 'Monthly plan')
        : (_ar ? 'الخطة السنوية' : 'Yearly plan');

    return Directionality(
      textDirection: _ar ? TextDirection.rtl : TextDirection.ltr,
      child: Scaffold(
        appBar: AppBar(
          title: Text(_ar ? 'إتمام الدفع' : 'Complete Payment'),
        ),
        body: SafeArea(
          child: ListView(
            padding: const EdgeInsets.all(20),
            children: [
              Text(
                planName,
                style: Theme.of(context).textTheme.headlineSmall?.copyWith(
                      fontWeight: FontWeight.w900,
                    ),
              ),
              const SizedBox(height: 6),
              Text(
                _ar
                    ? 'المبلغ المطلوب: $amountEgp جنيه'
                    : 'Amount due: $amountEgp EGP',
              ),
              const SizedBox(height: 20),
              _PaymentMethodCard(
                title: 'InstaPay',
                value: PaymentConfig.instapayAccount,
                onCopy: () => _copy(context, PaymentConfig.instapayAccount),
              ),
              const SizedBox(height: 12),
              _PaymentMethodCard(
                title: 'Vodafone Cash',
                value: PaymentConfig.vodafoneCashNumber,
                onCopy: () => _copy(context, PaymentConfig.vodafoneCashNumber),
              ),
              const SizedBox(height: 16),
              Text(
                _ar
                    ? 'حوّل المبلغ واحتفظ برقم العملية، ثم اضغط «لقد قمت بالدفع».'
                    : 'Transfer the amount, keep the transaction reference, then tap “I Have Completed the Payment”.',
              ),
              const SizedBox(height: 20),
              FilledButton.icon(
                onPressed: () {
                  Navigator.of(context).push(
                    MaterialPageRoute<void>(
                      builder: (_) => PaymentRequestScreen(
                        plan: plan,
                        amountEgp: amountEgp,
                      ),
                    ),
                  );
                },
                icon: const Icon(Icons.receipt_long_rounded),
                label: Text(
                  _ar ? 'لقد قمت بالدفع' : 'I Have Completed the Payment',
                ),
                style: FilledButton.styleFrom(
                  minimumSize: const Size.fromHeight(54),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _PaymentMethodCard extends StatelessWidget {
  const _PaymentMethodCard({
    required this.title,
    required this.value,
    required this.onCopy,
  });

  final String title;
  final String value;
  final VoidCallback onCopy;

  @override
  Widget build(BuildContext context) {
    return Card(
      child: ListTile(
        title: Text(
          title,
          style: const TextStyle(fontWeight: FontWeight.w800),
        ),
        subtitle: Text(
          value,
          maxLines: 2,
          overflow: TextOverflow.ellipsis,
        ),
        isThreeLine: value.length > 28,
        trailing: IconButton(
          onPressed: onCopy,
          icon: const Icon(Icons.copy_rounded),
        ),
      ),
    );
  }
}
