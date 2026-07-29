import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../core/language_controller.dart';
import '../core/supabase/supabase_initializer.dart';

class ActivationCodeDialog extends StatefulWidget {
  const ActivationCodeDialog({super.key});

  @override
  State<ActivationCodeDialog> createState() => _ActivationCodeDialogState();
}

class _ActivationCodeDialogState extends State<ActivationCodeDialog> {
  final _controller = TextEditingController();
  bool _busy = false;
  String? _error;

  bool get _ar => languageController.isArabic;

  Future<void> _submit() async {
    final code = _controller.text.trim();
    if (code.isEmpty || _busy) return;

    setState(() {
      _busy = true;
      _error = null;
    });

    try {
      final dynamic response = await SupabaseInitializer.client
          .rpc('redeem_activation_code', params: {'p_code': code});

      if (response is! Map) {
        throw const FormatException('Invalid response');
      }

      final result = response.map<String, dynamic>(
        (key, value) => MapEntry(key.toString(), value),
      );

      final success = result['success'] == true;

      if (!mounted) return;

      if (success) {
        Navigator.of(context).pop(true);
      } else {
        setState(() {
          _error = _errorMessage(result['reason']?.toString());
          _busy = false;
        });
      }
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _error = _ar
            ? 'تعذر التحقق من الكود. حاول مرة أخرى.'
            : 'Unable to verify the code. Please try again.';
        _busy = false;
      });
    }
  }

  String _errorMessage(String? reason) {
    switch (reason) {
      case 'code_not_found':
        return _ar ? 'الكود غير صحيح.' : 'Invalid code.';
      case 'code_already_used':
        return _ar
            ? 'تم استخدام هذا الكود من قبل.'
            : 'This code has already been used.';
      case 'plan_not_available':
        return _ar
            ? 'هذه الخطة غير متاحة حاليًا.'
            : 'This plan is currently unavailable.';
      default:
        return _ar ? 'حدث خطأ غير متوقع.' : 'Something went wrong.';
    }
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      scrollable: true,
      title: Text(_ar ? 'إدخال كود التفعيل' : 'Enter Activation Code'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          TextField(
            controller: _controller,
            autofocus: true,
            textCapitalization: TextCapitalization.characters,
            enabled: !_busy,
            inputFormatters: [
              FilteringTextInputFormatter.allow(RegExp(r'[a-zA-Z0-9-]')),
            ],
            decoration: InputDecoration(
              hintText: _ar ? 'مثال: TV-XXXX-XXXX' : 'e.g. TV-XXXX-XXXX',
              border: const OutlineInputBorder(),
              errorText: _error,
            ),
            onSubmitted: (_) => _submit(),
          ),
        ],
      ),
      actions: [
        TextButton(
          onPressed: _busy ? null : () => Navigator.of(context).pop(false),
          child: Text(_ar ? 'إلغاء' : 'Cancel'),
        ),
        FilledButton(
          onPressed: _busy ? null : _submit,
          child: _busy
              ? const SizedBox.square(
                  dimension: 18,
                  child: CircularProgressIndicator(strokeWidth: 2),
                )
              : Text(_ar ? 'تفعيل' : 'Activate'),
        ),
      ],
    );
  }
}