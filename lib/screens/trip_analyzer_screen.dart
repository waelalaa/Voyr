import 'package:flutter/material.dart';

import '../core/language_controller.dart';
import '../models/analyzer_settings.dart';
import '../models/ride.dart';
import '../storage/ride_history_store.dart';
import '../widgets/tv_card.dart';

class TripAnalyzerScreen extends StatefulWidget {
  final Ride ride;

  const TripAnalyzerScreen({super.key, required this.ride});

  @override
  State<TripAnalyzerScreen> createState() => _TripAnalyzerScreenState();
}

class _TripAnalyzerScreenState extends State<TripAnalyzerScreen>
    with WidgetsBindingObserver {
  final RideHistoryStore _historyStore = RideHistoryStore();
  late Future<_AnalyzerData> future = _load();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    languageController.addListener(_onLanguageChanged);
    AnalyzerSettings.changeNotifier.addListener(_reload);
    _historyStore.changeNotifier.addListener(_reload);
  }

  void _onLanguageChanged() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    languageController.removeListener(_onLanguageChanged);
    AnalyzerSettings.changeNotifier.removeListener(_reload);
    _historyStore.changeNotifier.removeListener(_reload);
    super.dispose();
  }

  void _reload() {
    if (!mounted) return;
    setState(() => future = _load());
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      Future<void>.microtask(() {
        if (mounted) {
          setState(() {
            future = _load();
          });
        }
      });
    }
  }

  Future<_AnalyzerData> _load() async {
    final settings = await AnalyzerSettings.load();
    final rides = await RideHistoryStore().load();
    final analysis = TripAnalysis.fromRide(widget.ride, settings);
    final rideDay = _dayOnly(widget.ride.createdAt);
    var earnedToday = 0.0;
    for (final ride in rides) {
      if (_dayOnly(ride.createdAt) != rideDay) continue;
      final item = TripAnalysis.fromRide(ride, settings);
      if (item.configured) earnedToday += item.netProfit;
    }
    return _AnalyzerData(
      settings: settings,
      analysis: analysis,
      earnedToday: earnedToday,
    );
  }

  DateTime _dayOnly(DateTime value) {
    final local = value.toLocal();
    return DateTime(local.year, local.month, local.day);
  }

  @override
  Widget build(BuildContext context) {
    final ar = languageController.isArabic;
    return Scaffold(
      appBar: AppBar(
        title: const Text(
          'Trip Analyzer',
          style: TextStyle(fontWeight: FontWeight.w900),
        ),
        actions: [
          IconButton(
            tooltip: ar ? 'تحديث الحساب' : 'Refresh analysis',
            onPressed: () => setState(() {
              future = _load();
            }),
            icon: const Icon(Icons.refresh_rounded),
          ),
        ],
      ),
      body: FutureBuilder<_AnalyzerData>(
        future: future,
        builder: (context, snapshot) {
          if (!snapshot.hasData) {
            return const Center(child: CircularProgressIndicator());
          }
          final data = snapshot.data!;
          final analysis = data.analysis;
          return RefreshIndicator(
            onRefresh: () async {
              if (mounted) {
                setState(() {
                  future = _load();
                });
              }
            },
            child: ListView(
              physics: const AlwaysScrollableScrollPhysics(),
              padding: EdgeInsets.all(
                MediaQuery.sizeOf(context).width < 360 ? 12 : 18,
              ),
              children: [
                if (!analysis.configured) ...[
                  TvCard(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        Text(
                          ar
                              ? 'أكمل إعدادات التحليل أولًا'
                              : 'Complete analyzer settings first',
                          style: const TextStyle(
                            color: Colors.orangeAccent,
                            fontSize: 18,
                            fontWeight: FontWeight.w900,
                          ),
                        ),
                        const SizedBox(height: 8),
                        Text(
                          ar
                              ? 'أدخل سعر البنزين واستهلاك عربيتك من Settings حتى لا نحسب ربحًا غير دقيق.'
                              : 'Enter fuel price and your car consumption in Settings to avoid misleading results.',
                        ),
                        const SizedBox(height: 12),
                        FilledButton.icon(
                          onPressed: () =>
                              Navigator.pushNamed(context, '/settings')
                                  .then((_) {
                            if (mounted) {
                              setState(() {
                                future = _load();
                              });
                            }
                          }),
                          icon: const Icon(Icons.settings_rounded),
                          label: Text(ar ? 'فتح الإعدادات' : 'Open Settings'),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 16),
                ],
                _VerdictCard(ride: widget.ride, analysis: analysis, ar: ar),
                const SizedBox(height: 16),
                _CostBreakdown(ride: widget.ride, analysis: analysis, ar: ar),
                if (analysis.configured && data.settings.dailyTarget > 0) ...[
                  const SizedBox(height: 16),
                  _DailyTargetCard(data: data, ar: ar),
                ],
                const SizedBox(height: 16),
                TvCard(
                  child: Text(
                    ar
                        ? 'كل الأرقام تقديرية وتعتمد على القيم التي أدخلتها، والمسافة تشمل الوصول + المشوار.'
                        : 'All figures are estimates based on your settings. Distance includes pickup + trip.',
                    style: const TextStyle(color: Color(0xFF91A4B7)),
                  ),
                ),
              ],
            ),
          );
        },
      ),
    );
  }
}

class _VerdictCard extends StatelessWidget {
  final Ride ride;
  final TripAnalysis analysis;
  final bool ar;

  const _VerdictCard({
    required this.ride,
    required this.analysis,
    required this.ar,
  });

  @override
  Widget build(BuildContext context) {
    final profitable = analysis.configured && analysis.netProfit > 0;
    final color = !analysis.configured
        ? Colors.orangeAccent
        : profitable
            ? Colors.greenAccent
            : Colors.redAccent;
    final message = !analysis.configured
        ? (ar ? 'الحساب في انتظار الإعدادات' : 'Waiting for cost settings')
        : profitable
            ? (ar
                ? 'صافي ربحك المتوقع ${analysis.netProfit.toStringAsFixed(2)} ج.م'
                : 'Expected net profit ${analysis.netProfit.toStringAsFixed(2)} EGP')
            : (ar
                ? 'بعد البنزين والمصاريف الرحلة غير مجزية'
                : 'After fuel and costs, this ride is not profitable');

    return TvCard(
      child: Column(
        children: [
          Icon(
            profitable ? Icons.trending_up_rounded : Icons.analytics_outlined,
            color: color,
            size: 46,
          ),
          const SizedBox(height: 10),
          Text(
            message,
            textAlign: TextAlign.center,
            style: TextStyle(
              color: color,
              fontSize: 22,
              fontWeight: FontWeight.w900,
            ),
          ),
          const SizedBox(height: 8),
          Text(
            ar
                ? 'قيمة الرحلة ${ride.effectiveFare.toStringAsFixed(2)} ج.م'
                : 'Ride fare ${ride.effectiveFare.toStringAsFixed(2)} EGP',
            style: const TextStyle(color: Color(0xFFB8C7D6)),
          ),
        ],
      ),
    );
  }
}

class _CostBreakdown extends StatelessWidget {
  final Ride ride;
  final TripAnalysis analysis;
  final bool ar;

  const _CostBreakdown({
    required this.ride,
    required this.analysis,
    required this.ar,
  });

  @override
  Widget build(BuildContext context) {
    final metrics = <_Metric>[
      _Metric(ar ? 'إجمالي المسافة' : 'Total distance',
          '${analysis.distanceKm.toStringAsFixed(1)} km', Icons.route_rounded),
      _Metric(
          ar ? 'البنزين المتوقع' : 'Fuel used',
          '${analysis.fuelLiters.toStringAsFixed(2)} L',
          Icons.local_gas_station_rounded),
      _Metric(
          ar ? 'تكلفة البنزين' : 'Fuel cost',
          '${analysis.fuelCost.toStringAsFixed(2)} EGP',
          Icons.payments_outlined),
      _Metric(
          ar ? 'تكلفة الصيانة' : 'Maintenance',
          '${analysis.maintenanceCost.toStringAsFixed(2)} EGP',
          Icons.build_outlined),
      _Metric(ar ? 'صافي لكل كم' : 'Net per km',
          '${analysis.netPerKm.toStringAsFixed(2)} EGP', Icons.speed_rounded),
      if (analysis.netPerHour != null)
        _Metric(
            ar ? 'صافي الساعة' : 'Net per hour',
            '${analysis.netPerHour!.toStringAsFixed(2)} EGP',
            Icons.schedule_rounded),
    ];

    return TvCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            ar ? 'تفاصيل الحساب' : 'Cost breakdown',
            style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w900),
          ),
          const SizedBox(height: 14),
          LayoutBuilder(
            builder: (context, constraints) {
              final width = (constraints.maxWidth - 10) / 2;
              return Wrap(
                spacing: 10,
                runSpacing: 10,
                children: metrics
                    .map((metric) => SizedBox(
                          width: width,
                          child: _MetricTile(metric: metric),
                        ))
                    .toList(),
              );
            },
          ),
          if (analysis.totalMinutes != null) ...[
            const SizedBox(height: 12),
            Text(
              ar
                  ? 'الوقت المتوقع: ${analysis.totalMinutes} دقيقة (${ride.pickupMinutes} وصول + ${ride.tripMinutes} مشوار)'
                  : 'Estimated time: ${analysis.totalMinutes} min (${ride.pickupMinutes} pickup + ${ride.tripMinutes} trip)',
              style: const TextStyle(color: Color(0xFF91A4B7)),
            ),
          ],
        ],
      ),
    );
  }
}

class _DailyTargetCard extends StatelessWidget {
  final _AnalyzerData data;
  final bool ar;

  const _DailyTargetCard({required this.data, required this.ar});

  @override
  Widget build(BuildContext context) {
    final target = data.settings.dailyTarget;
    final remaining = (target - data.earnedToday).clamp(0.0, target);
    final ridesNeeded = TripAnalysis.ridesToTarget(
      target: target,
      earnedToday: data.earnedToday,
      estimatedNetPerRide: data.analysis.netProfit,
    );
    final progress =
        target > 0 ? (data.earnedToday / target).clamp(0.0, 1.0) : 0.0;

    return TvCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            ar ? 'هدف اليوم' : 'Daily target',
            style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w900),
          ),
          const SizedBox(height: 10),
          LinearProgressIndicator(value: progress),
          const SizedBox(height: 10),
          Text(
            ar
                ? '${data.earnedToday.toStringAsFixed(2)} من ${target.toStringAsFixed(2)} ج.م'
                : '${data.earnedToday.toStringAsFixed(2)} of ${target.toStringAsFixed(2)} EGP',
          ),
          const SizedBox(height: 5),
          Text(
            ridesNeeded == 0
                ? (remaining == 0
                    ? (ar ? 'وصلت لهدفك اليومي 🎯' : 'Daily target achieved 🎯')
                    : (ar
                        ? 'الرحلة الحالية لا تحقق صافيًا موجبًا'
                        : 'This ride has no positive net profit'))
                : (ar
                    ? 'متبقي تقريبًا $ridesNeeded رحلة مشابهة'
                    : 'About $ridesNeeded similar rides remaining'),
            style: const TextStyle(color: Color(0xFF91A4B7)),
          ),
        ],
      ),
    );
  }
}

class _Metric {
  final String label;
  final String value;
  final IconData icon;

  const _Metric(this.label, this.value, this.icon);
}

class _MetricTile extends StatelessWidget {
  final _Metric metric;

  const _MetricTile({required this.metric});

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(
        color: const Color(0xFF0F1620),
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: const Color(0xFF223041)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(metric.icon, color: Theme.of(context).colorScheme.primary),
          const SizedBox(height: 8),
          Text(
            metric.label,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(color: Color(0xFF91A4B7), fontSize: 12),
          ),
          const SizedBox(height: 4),
          FittedBox(
            fit: BoxFit.scaleDown,
            alignment: AlignmentDirectional.centerStart,
            child: Text(
              metric.value,
              style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w900),
            ),
          ),
        ],
      ),
    );
  }
}

class _AnalyzerData {
  final AnalyzerSettings settings;
  final TripAnalysis analysis;
  final double earnedToday;

  const _AnalyzerData({
    required this.settings,
    required this.analysis,
    required this.earnedToday,
  });
}
