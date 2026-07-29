import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../config/payment_config.dart';
import '../core/language_controller.dart';
import '../models/subscription_plan_option.dart';
import '../services/payment_request_service.dart';

class PaymentRequestScreen extends StatefulWidget {
  const PaymentRequestScreen({
    super.key,
    required this.plan,
    required this.amountEgp,
  });

  final SubscriptionPlanOption plan;
  final int amountEgp;

  @override
  State<PaymentRequestScreen> createState() => _State();
}

class _State extends State<PaymentRequestScreen> {
  final key = GlobalKey<FormState>();
  final phone = TextEditingController();
  final ref = TextEditingController();
  final note = TextEditingController();
  String method = 'instapay';
  bool busy = false;

  bool get ar => languageController.isArabic;

  String? req(String? v) =>
      (v == null || v.trim().isEmpty)
          ? (ar ? 'هذا الحقل مطلوب.' : 'This field is required.')
          : null;

  @override
  void dispose() {
    phone.dispose();
    ref.dispose();
    note.dispose();
    super.dispose();
  }

  Future<void> _copy(String value) async {
    await Clipboard.setData(ClipboardData(text: value));
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(ar ? 'تم النسخ' : 'Copied'),
        duration: const Duration(seconds: 1),
      ),
    );
  }

  Future<void> submit() async {
  if (!key.currentState!.validate() || busy) return;
  setState(() => busy = true);
  try {
    await PaymentRequestService.createRequest(
      plan: widget.plan,
      amountEgp: widget.amountEgp,
      paymentMethod: method,
      senderPhone: phone.text,
      referenceNumber: ref.text,
      note: note.text,
    );
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      barrierDismissible: false,
      builder: (_) => AlertDialog(
        title: Text(ar ? 'تم إرسال الطلب' : 'Request Submitted'),
        content: Text(
          ar
              ? 'تم إرسال طلبك بنجاح وسيتم تفعيله بعد مراجعة التحويل.'
              : 'Your request was submitted and will be activated after payment review.',
        ),
        actions: [
          FilledButton(
            onPressed: () {
              Navigator.pop(context);
              Navigator.popUntil(context, (r) => r.isFirst);
            },
            child: Text(ar ? 'تم' : 'Done'),
          ),
        ],
      ),
    );
  } catch (error, stackTrace) {
    debugPrint('PAYMENT_REQUEST_ERROR: $error');
    debugPrint('PAYMENT_REQUEST_STACKTRACE: $stackTrace');
    if (mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            ar
                ? 'تعذر إرسال الطلب. حاول مرة أخرى.'
                : 'Unable to submit the request. Try again.',
          ),
        ),
      );
    }
  } finally {
    if (mounted) setState(() => busy = false);
  }
}

  Widget _paymentDetailsCard(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final isInstapay = method == 'instapay';
    final label = isInstapay
        ? (ar ? 'حوّل المبلغ إلى حساب InstaPay:' : 'Transfer the amount to this InstaPay account:')
        : (ar ? 'حوّل المبلغ إلى رقم Vodafone Cash:' : 'Transfer the amount to this Vodafone Cash number:');
    final value = isInstapay
        ? PaymentConfig.instapayAccount
        : PaymentConfig.vodafoneCashNumber;

    return Card(
      color: scheme.primaryContainer.withValues(alpha: 0.25),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(label, style: Theme.of(context).textTheme.titleSmall),
            const SizedBox(height: 8),
            Row(
              children: [
                Expanded(
                  child: SelectableText(
                    value,
                    style: Theme.of(context).textTheme.titleLarge?.copyWith(
                          fontWeight: FontWeight.w800,
                        ),
                  ),
                ),
                IconButton(
                  tooltip: ar ? 'نسخ' : 'Copy',
                  icon: const Icon(Icons.copy_rounded),
                  onPressed: () => _copy(value),
                ),
              ],
            ),
            const Divider(height: 24),
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Icon(Icons.info_outline_rounded, size: 18, color: scheme.primary),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    ar
                        ? 'قم بإتمام التحويل أولًا، ثم أدخل بيانات الطلب أدناه وأرسله للمراجعة.'
                        : 'Please complete the transfer first, then fill in the details below and submit for review.',
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) => Directionality(
        textDirection: ar ? TextDirection.rtl : TextDirection.ltr,
        child: Scaffold(
          appBar: AppBar(
            title: Text(ar ? 'إرسال طلب التفعيل' : 'Submit Activation Request'),
          ),
          body: SafeArea(
            child: Form(
              key: key,
              child: ListView(
              padding: const EdgeInsets.all(20),
              children: [
                Text(
                  ar
                      ? 'المبلغ: ${widget.amountEgp} جنيه'
                      : 'Amount: ${widget.amountEgp} EGP',
                  style: Theme.of(context).textTheme.titleLarge,
                ),
                const SizedBox(height: 16),
                DropdownButtonFormField<String>(
                  initialValue: method,
                  decoration: InputDecoration(
                    labelText: ar ? 'طريقة الدفع' : 'Payment Method',
                    border: const OutlineInputBorder(),
                  ),
                  items: const [
                    DropdownMenuItem(value: 'instapay', child: Text('InstaPay')),
                    DropdownMenuItem(value: 'vodafone_cash', child: Text('Vodafone Cash')),
                  ],
                  onChanged: (v) => setState(() => method = v!),
                ),
                const SizedBox(height: 16),
                _paymentDetailsCard(context),
                const SizedBox(height: 16),
                TextFormField(
                  controller: phone,
                  validator: req,
                  keyboardType: TextInputType.phone,
                  decoration: InputDecoration(
                    labelText: ar ? 'رقم الهاتف المحوّل منه' : 'Sender Phone Number',
                    border: const OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 12),
                TextFormField(
                  controller: ref,
                  validator: req,
                  decoration: InputDecoration(
                    labelText: ar ? 'رقم العملية أو الرقم المرجعي' : 'Transaction Reference',
                    border: const OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 12),
                TextFormField(
                  controller: note,
                  maxLines: 3,
                  decoration: InputDecoration(
                    labelText: ar ? 'ملاحظة اختيارية' : 'Optional Note',
                    border: const OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 8),
                Text(
                  ar
                      ? 'لأي استفسار، تواصل معنا عبر واتساب: ${PaymentConfig.supportWhatsapp}'
                      : 'For any inquiries, contact us on WhatsApp: ${PaymentConfig.supportWhatsapp}',
                  style: Theme.of(context).textTheme.bodySmall,
                ),
                const SizedBox(height: 20),
                FilledButton.icon(
                  onPressed: busy ? null : submit,
                  icon: busy
                      ? const SizedBox.square(
                          dimension: 18,
                          child: CircularProgressIndicator(strokeWidth: 2),
                        )
                      : const Icon(Icons.send_rounded),
                  label: Text(ar ? 'إرسال للمراجعة' : 'Submit for Review'),
                  style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(54)),
                ),
              ],
            ),
          ),
        ),
        ),
      );
}