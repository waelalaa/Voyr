import 'dart:async';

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
  static const _perfMarkers = [
    '| LATEST_PERF_DIAGNOSTICS |',
    '| PERF_DIAGNOSTICS |',
  ];
  static const _secMarker = '| SEC_DIAGNOSTICS |';

  List<String> entries = const [];
  Map<String, dynamic> performanceSnapshot = const {};
  bool loading = true;
  Timer? _autoRefreshTimer;

  @override
  void initState() {
    super.initState();
    languageController.addListener(_onLanguageChanged);
    _load();
    _autoRefreshTimer = Timer.periodic(const Duration(seconds: 2), (_) {
      if (!mounted) return;
      _load(silent: true);
    });
  }

  void _onLanguageChanged() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    _autoRefreshTimer?.cancel();
    languageController.removeListener(_onLanguageChanged);
    super.dispose();
  }

  bool _isPerfEntry(String entry) =>
      _perfMarkers.any((marker) => entry.contains(marker));

  bool _isSecEntry(String entry) => entry.contains(_secMarker);

  bool _isLatestPerfEntry(String entry) =>
      entry.contains(_perfMarkers.first);

  String _extractBody(String entry, String marker) {
    final markerIndex = entry.indexOf(marker);
    if (markerIndex < 0) return entry;
    return entry
        .substring(markerIndex + marker.length)
        .replaceAll('\u001e', '\n')
        .trim();
  }

  String _formatEntry(String entry) {
    if (_isPerfEntry(entry)) {
      for (final marker in _perfMarkers) {
        if (entry.contains(marker)) {
          return _extractBody(entry, marker);
        }
      }
    }
    if (_isSecEntry(entry)) {
      return _extractBody(entry, _secMarker);
    }
    return entry;
  }

  ({List<String> perf, List<String> sec, List<String> other}) _partitionEntries(
    List<String> source,
  ) {
    final perf = <String>[];
    final sec = <String>[];
    final other = <String>[];

    for (final entry in source) {
      if (_isPerfEntry(entry)) {
        perf.add(entry);
      } else if (_isSecEntry(entry)) {
        sec.add(entry);
      } else {
        other.add(entry);
      }
    }

    return (perf: perf, sec: sec, other: other);
  }

  Future<void> _load({bool silent = false}) async {
    if (!silent) {
      setState(() => loading = true);
    }
    try {
      final results = await Future.wait<Object?>([
        _channel.invokeListMethod<String>('getAcceptanceDiagnostics'),
        _channel.invokeMethod<Map>('getPerformanceSnapshot'),
      ]);
      if (!mounted) return;
      setState(() {
        entries = (results[0] as List<Object?>?)
                ?.whereType<String>()
                .toList(growable: false) ??
            const <String>[];
        performanceSnapshot =
            Map<String, dynamic>.from(results[1] as Map? ?? const {});
        loading = false;
      });
    } catch (_) {
      if (mounted && !silent) setState(() => loading = false);
    }
  }

  String? _snapshotString(String key) {
    final value = performanceSnapshot[key];
    if (value == null) return null;
    final text = value.toString().trim();
    return text.isEmpty ? null : text;
  }

  String _formatPerformanceSnapshot(bool ar) {
    if (performanceSnapshot.isEmpty) {
      return ar
          ? 'لا توجد مقاييس أداء مباشرة بعد. انتظر عرض رحلة.'
          : 'No live performance metrics yet. Wait for an offer overlay.';
    }

    String line(String labelEn, String labelAr, String? value) {
      final label = ar ? labelAr : labelEn;
      return '$label: ${value ?? (ar ? '—' : 'n/a')}';
    }

    String? snapshotMs(String key) {
      final raw = performanceSnapshot[key];
      if (raw == null) return null;
      if (raw is num) return '${raw.round()} ms';
      return raw.toString();
    }

    final buffer = StringBuffer()
      ..writeln(line('Accessibility latency', 'زمن إمكانية الوصول', snapshotMs('accessibilityLatencyMs')))
      ..writeln(line('OCR latency', 'زمن OCR', snapshotMs('ocrLatencyMs')))
      ..writeln(line('Overlay latency', 'زمن الـ overlay', snapshotMs('overlayLatencyMs')))
      ..writeln(line('Total pipeline', 'إجمالي المسار', snapshotMs('totalPipelineMs')))
      ..writeln(line('Device tier', 'فئة الجهاز', _snapshotString('deviceTier')))
      ..writeln(line('Performance profile', 'ملف الأداء', _snapshotString('performanceProfile')))
      ..writeln(line('Adaptive params', 'المعاملات التكيفية', _snapshotString('adaptiveParams')))
      ..writeln(
        line(
          'Skip OCR when a11y fresh',
          'تخطي OCR عند اكتمال a11y',
          _snapshotString('skipOcrWhenA11yFresh'),
        ),
      )
      ..writeln(line('Skip-OCR decision', 'قرار تخطي OCR', _snapshotString('skipOcrDecision')))
      ..writeln(line('Background OCR', 'OCR في الخلفية', _snapshotString('backgroundOcrStatus')))
      ..writeln(line('OCR in flight', 'OCR قيد التشغيل', _snapshotString('ocrInFlight')));

    final markers = performanceSnapshot['pipelineMarkers'];
    if (markers is Map && markers.isNotEmpty) {
      buffer.writeln(ar ? '--- علامات المسار ---' : '--- Pipeline markers ---');
      for (final entry in markers.entries) {
        final details = entry.value?.toString().trim();
        buffer.writeln(
          details == null || details.isEmpty
              ? entry.key
              : '${entry.key}: $details',
        );
      }
    }

    return buffer.toString().trim();
  }

  Future<void> _copy() async {
    final ar = languageController.isArabic;
    final partitioned = _partitionEntries(entries);
    final buffer = StringBuffer();

    if (partitioned.perf.isNotEmpty) {
      buffer.writeln('===== Performance Diagnostics =====');
      for (final entry in partitioned.perf) {
        buffer.writeln(_formatEntry(entry));
        buffer.writeln();
      }
    }
    if (performanceSnapshot.isNotEmpty) {
      buffer.writeln('===== Live Performance =====');
      buffer.writeln(_formatPerformanceSnapshot(ar));
      buffer.writeln();
    }
    if (partitioned.sec.isNotEmpty) {
      buffer.writeln('===== Security Diagnostics =====');
      for (final entry in partitioned.sec) {
        buffer.writeln(_formatEntry(entry));
        buffer.writeln();
      }
    }
    for (final entry in partitioned.other) {
      buffer.writeln(entry);
    }

    await Clipboard.setData(ClipboardData(text: buffer.toString().trim()));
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
    if (mounted) {
      setState(() {
        entries = const [];
        performanceSnapshot = const {};
      });
    }
  }

  Widget _sectionHeader(String title) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: Text(
        title,
        textDirection: TextDirection.ltr,
        style: const TextStyle(
          fontFamily: 'monospace',
          fontSize: 13,
          fontWeight: FontWeight.w800,
          color: Color(0xFF43FF83),
        ),
      ),
    );
  }

  Widget _diagnosticsCard({
    required String body,
    String? subtitle,
  }) {
    return TvCard(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (subtitle != null) ...[
            Text(
              subtitle,
              textDirection: TextDirection.ltr,
              style: const TextStyle(
                fontFamily: 'monospace',
                fontSize: 11,
                fontWeight: FontWeight.w700,
                color: Color(0xFF91A4B7),
              ),
            ),
            const SizedBox(height: 6),
          ],
          SelectableText(
            body,
            textDirection: TextDirection.ltr,
            style: const TextStyle(
              fontFamily: 'monospace',
              fontSize: 12,
              height: 1.4,
            ),
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final ar = languageController.isArabic;
    final partitioned = _partitionEntries(entries);
    final hasStructuredSections =
        partitioned.perf.isNotEmpty || partitioned.sec.isNotEmpty;

    return Scaffold(
      appBar: AppBar(
        title: Text(
          ar ? 'تشخيص قبول الرحلات' : 'Acceptance Diagnostics',
          style: const TextStyle(fontWeight: FontWeight.w900),
        ),
        actions: [
          IconButton(
            tooltip: ar ? 'تحديث' : 'Refresh',
            onPressed: loading ? null : () => _load(),
            icon: const Icon(Icons.refresh_rounded),
          ),
        ],
      ),
      body: RefreshIndicator(
        onRefresh: () => _load(),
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
                        ? 'يعرض أحدث تقرير أداء لكل رحلة مكتملة تلقائياً (كل ثانيتين) مع تقرير أمان عند التحديث. لا يحفظ صورًا أو عناوين.'
                        : 'Shows the latest completed-ride Performance Diagnostics automatically (every 2s) plus Security Diagnostics on refresh. No screenshots or addresses are saved.',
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
            _sectionHeader(
              ar ? '===== أداء مباشر =====' : '===== Live Performance =====',
            ),
            _diagnosticsCard(
              body: _formatPerformanceSnapshot(ar),
              subtitle: ar ? 'يتحدث كل ثانيتين' : 'Refreshes every 2s',
            ),
            const SizedBox(height: 16),
            if (loading && entries.isEmpty && performanceSnapshot.isEmpty)
              const Center(child: CircularProgressIndicator())
            else if (entries.isEmpty && performanceSnapshot.isEmpty)
              TvCard(
                child: Text(
                  ar
                      ? 'لا توجد أحداث بعد. أكمل رحلة تجريبية وسيظهر تقرير الأداء تلقائياً.'
                      : 'No events yet. Complete a test ride and Performance Diagnostics will appear automatically.',
                ),
              )
            else ...[
              if (partitioned.perf.isNotEmpty) ...[
                _sectionHeader('===== Performance Diagnostics ====='),
                for (var i = 0; i < partitioned.perf.length; i++)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: _diagnosticsCard(
                      body: _formatEntry(partitioned.perf[i]),
                      subtitle: _isLatestPerfEntry(partitioned.perf[i])
                          ? (ar ? 'آخر رحلة' : 'Latest Ride')
                          : null,
                    ),
                  ),
                const SizedBox(height: 6),
              ],
              if (partitioned.sec.isNotEmpty) ...[
                _sectionHeader('===== Security Diagnostics ====='),
                for (final entry in partitioned.sec)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: _diagnosticsCard(body: _formatEntry(entry)),
                  ),
                const SizedBox(height: 6),
              ],
              if (partitioned.other.isNotEmpty) ...[
                if (hasStructuredSections)
                  _sectionHeader(
                    ar ? '===== أحداث القبول =====' : '===== Acceptance Events =====',
                  ),
                for (final entry in partitioned.other.reversed)
                  Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: TvCard(
                      padding: const EdgeInsets.all(14),
                      child: SelectableText(
                        entry,
                        textDirection: TextDirection.ltr,
                        style: const TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          height: 1.4,
                        ),
                      ),
                    ),
                  ),
              ],
            ],
          ],
        ),
      ),
    );
  }
}
