import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../core/language_controller.dart';
import '../widgets/tv_card.dart';

class DiagnosticsScreen extends StatefulWidget {
  const DiagnosticsScreen({super.key});

  @override
  State<DiagnosticsScreen> createState() => _DiagnosticsScreenState();
}

class _DiagnosticsScreenState extends State<DiagnosticsScreen> {
  static const _channel = MethodChannel('com.tripvalue.app/ocr_monitor');

  List<String> entries = const [];
  bool loading = true;

  @override
  void initState() {
    super.initState();
    languageController.addListener(_onLanguageChanged);
    _load();
  }

  void _onLanguageChanged() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    languageController.removeListener(_onLanguageChanged);
    super.dispose();
  }

  String _formatEntry(String entry) {
    const markers = ['| PERF_DIAGNOSTICS |', '| SEC_DIAGNOSTICS |'];
    for (final marker in markers) {
      final markerIndex = entry.indexOf(marker);
      if (markerIndex < 0) continue;
      final prefix = entry.substring(0, markerIndex + marker.length);
      final body =
          entry.substring(markerIndex + marker.length).replaceAll('\u001e', '\n');
      return '$prefix\n$body';
    }
    return entry;
  }

  Future<void> _load() async {
    setState(() => loading = true);
    try {
      final result =
          await _channel.invokeListMethod<String>('getAcceptanceDiagnostics') ??
              const <String>[];
      if (!mounted) return;
      setState(() {
        entries = result.reversed.toList();
        loading = false;
      });
    } catch (_) {
      if (mounted) setState(() => loading = false);
    }
  }

  Future<void> _copy() async {
    final ar = languageController.isArabic;
    await Clipboard.setData(
      ClipboardData(text: entries.reversed.map(_formatEntry).join('\n')),
    );
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(ar ? 'تم نسخ السجل' : 'Diagnostics copied')),
    );
  }

  Future<void> _clear() async {
    final ar = languageController.isArabic;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(ar ? 'مسح سجل التشخيص؟' : 'Clear diagnostics?'),
        content: Text(
          ar
              ? 'سيتم حذف أحداث ضغط أزرار Uber المسجلة.'
              : 'Saved Uber button events will be deleted.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: Text(ar ? 'إلغاء' : 'Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: Text(ar ? 'مسح' : 'Delete'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;

    await _channel.invokeMethod<bool>('clearAcceptanceDiagnostics');
    if (mounted) setState(() => entries = const []);
  }

  @override
  Widget build(BuildContext context) {
    final ar = languageController.isArabic;

    return Scaffold(
      appBar: AppBar(
        title: Text(
          ar ? 'تشخيص قبول الرحلات' : 'Acceptance Diagnostics',
          style: const TextStyle(fontWeight: FontWeight.w900),
        ),
        actions: [
          IconButton(
            tooltip: ar ? 'تحديث' : 'Refresh',
            onPressed: loading ? null : _load,
            icon: const Icon(Icons.refresh_rounded),
          ),
        ],
      ),
      body: RefreshIndicator(
        onRefresh: _load,
        child: ListView(
          physics: const AlwaysScrollableScrollPhysics(),
          padding: const EdgeInsets.all(18),
          children: [
            TvCard(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    ar
                        ? 'يسجل أحداث قبول Uber وتقارير أداء كل رحلة وتقرير أمان عند التحديث (توقيع APK، الجذر، المحاكي، Frida). لا يحفظ صورًا أو عناوين.'
                        : 'Logs Uber acceptance events, per-ride Performance Diagnostics, and a Security Diagnostics snapshot on refresh (APK signature, root, emulator, Frida). No screenshots or addresses are saved.',
                    style: const TextStyle(color: Color(0xFF91A4B7)),
                  ),
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      Expanded(
                        child: FilledButton.icon(
                          onPressed: entries.isEmpty ? null : _copy,
                          icon: const Icon(Icons.copy_rounded),
                          label: Text(ar ? 'نسخ السجل' : 'Copy log'),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: entries.isEmpty ? null : _clear,
                          icon: const Icon(Icons.delete_outline_rounded),
                          label: Text(ar ? 'مسح' : 'Clear'),
                        ),
                      ),
                    ],
                  ),
                ],
              ),
            ),
            const SizedBox(height: 16),
            if (loading)
              const Center(child: CircularProgressIndicator())
            else if (entries.isEmpty)
              TvCard(
                child: Text(
                  ar
                      ? 'لا توجد أحداث بعد. بعد التجربة ارجع واضغط تحديث.'
                      : 'No events yet. After testing, return and tap Refresh.',
                ),
              )
            else
              ...entries.map(
                (entry) => Padding(
                  padding: const EdgeInsets.only(bottom: 10),
                  child: TvCard(
                    padding: const EdgeInsets.all(14),
                    child: SelectableText(
                      _formatEntry(entry),
                      textDirection: TextDirection.ltr,
                      style: const TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 12,
                        height: 1.4,
                      ),
                    ),
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }
}
