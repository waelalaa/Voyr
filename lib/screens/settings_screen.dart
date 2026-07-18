import 'package:android_intent_plus/android_intent.dart';
import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../core/language_controller.dart';
import '../models/analyzer_settings.dart';
import '../widgets/tv_card.dart';

class SettingsScreen extends StatefulWidget {
  const SettingsScreen({super.key});
  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  static const _minRateKey = 'evaluation_min_rate_tenths';
  static const _includePickupKey = 'evaluation_include_pickup';
  static const _enableTimeFilterKey = 'enable_time_filter';
  static const _maxTripMinutesKey = 'max_trip_minutes';

  double minRate = 8.0;
  bool includePickup = true;
  bool enableTimeFilter = false;
  int maxTripMinutes = 30;
  final fuelPriceController = TextEditingController();
  final consumptionController = TextEditingController();
  final maintenanceController = TextEditingController();
  final dailyTargetController = TextEditingController();
  final maxTripMinutesController = TextEditingController(text: '30');

  @override
  void initState() {
    super.initState();
    languageController.addListener(_onLanguageChanged);
    _loadEvaluationSettings();
  }

  void _onLanguageChanged() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    languageController.removeListener(_onLanguageChanged);
    fuelPriceController.dispose();
    consumptionController.dispose();
    maintenanceController.dispose();
    dailyTargetController.dispose();
    maxTripMinutesController.dispose();
    super.dispose();
  }

  Future<void> _loadEvaluationSettings() async {
    final prefs = await SharedPreferences.getInstance();
    final analyzer = await AnalyzerSettings.load();
    if (!mounted) return;
    setState(() {
      minRate = (prefs.getInt(_minRateKey) ?? 80) / 10.0;
      includePickup = prefs.getBool(_includePickupKey) ?? true;
      enableTimeFilter = prefs.getBool(_enableTimeFilterKey) ?? false;
      maxTripMinutes = prefs.getInt(_maxTripMinutesKey) ?? 30;
    });
    maxTripMinutesController.text = maxTripMinutes.toString();
    fuelPriceController.text = _formatSetting(analyzer.fuelPricePerLiter);
    consumptionController.text =
        _formatSetting(analyzer.fuelConsumptionPer100Km);
    maintenanceController.text = _formatSetting(analyzer.maintenanceCostPerKm);
    dailyTargetController.text = _formatSetting(analyzer.dailyTarget);
  }

  String _formatSetting(double value) {
    if (value == 0) return '';
    return value == value.roundToDouble()
        ? value.toStringAsFixed(0)
        : value.toStringAsFixed(2);
  }

  Future<void> _saveAnalyzerSetting(String key, String rawValue) async {
    final normalized = rawValue.trim().replaceAll(',', '.');
    final value = normalized.isEmpty ? 0.0 : double.tryParse(normalized);
    if (value == null || value < 0) return;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setDouble(key, value);
  }

  Future<void> _changeMinRate(double change) async {
    final value = (minRate + change).clamp(3.0, 20.0);
    setState(() => minRate = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setInt(_minRateKey, (value * 10).round());
  }

  Future<void> _setIncludePickup(bool value) async {
    setState(() => includePickup = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(_includePickupKey, value);
  }

  Future<void> _setTimeFilter(bool value) async {
    setState(() => enableTimeFilter = value);
    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(_enableTimeFilterKey, value);
  }

  Future<void> _changeMaxTripMinutes(int change) async {
    final value = (maxTripMinutes + change).clamp(5, 180);
    setState(() => maxTripMinutes = value);
    maxTripMinutesController.text = value.toString();
    final prefs = await SharedPreferences.getInstance();
    await prefs.setInt(_maxTripMinutesKey, value);
  }

  Future<void> _saveMaxTripMinutes(String raw) async {
    final parsed = int.tryParse(raw.trim());
    if (parsed == null) return;
    final value = parsed.clamp(5, 180);
    setState(() => maxTripMinutes = value);
    if (value.toString() != raw.trim()) {
      maxTripMinutesController.text = value.toString();
    }
    final prefs = await SharedPreferences.getInstance();
    await prefs.setInt(_maxTripMinutesKey, value);
  }

  Future<void> openAccessibility() async {
    const AndroidIntent(action: 'android.settings.ACCESSIBILITY_SETTINGS')
        .launch();
  }

  Future<void> openOverlay() async {
    const AndroidIntent(
            action: 'android.settings.action.MANAGE_OVERLAY_PERMISSION')
        .launch();
  }

  @override
  Widget build(BuildContext context) {
    final ar = languageController.isArabic;

    return Scaffold(
      appBar: AppBar(
          title: Text(ar ? 'الإعدادات' : 'Settings',
              style: const TextStyle(fontWeight: FontWeight.w900))),
      body: RefreshIndicator(
        onRefresh: _loadEvaluationSettings,
        child: ListView(
          physics: const AlwaysScrollableScrollPhysics(),
          padding: const EdgeInsets.all(18),
          children: [
            TvCard(
                child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                  Text(ar ? 'قواعد تقييم الرحلة' : 'Ride Rules',
                      style: const TextStyle(
                          fontSize: 18, fontWeight: FontWeight.w900)),
                  const SizedBox(height: 12),
                  Directionality(
                    textDirection: TextDirection.ltr,
                    child: Row(
                      children: [
                        IconButton.filledTonal(
                          tooltip: ar ? 'تقليل' : 'Decrease',
                          onPressed: minRate <= 3.0
                              ? null
                              : () => _changeMinRate(-0.5),
                          icon: const Icon(Icons.chevron_left_rounded),
                        ),
                        Expanded(
                          child: Column(
                            children: [
                              Text(
                                minRate.toStringAsFixed(1),
                                style: const TextStyle(
                                  fontSize: 30,
                                  fontWeight: FontWeight.w900,
                                ),
                              ),
                              Text(ar ? 'ج.م/كم حد أدنى' : 'Minimum EGP/km'),
                            ],
                          ),
                        ),
                        IconButton.filledTonal(
                          tooltip: ar ? 'زيادة' : 'Increase',
                          onPressed: minRate >= 20.0
                              ? null
                              : () => _changeMinRate(0.5),
                          icon: const Icon(Icons.chevron_right_rounded),
                        ),
                      ],
                    ),
                  ),
                  SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      value: includePickup,
                      onChanged: _setIncludePickup,
                      title: Text(ar
                          ? 'احسب مسافة الاستلام + الرحلة'
                          : 'Calculate Pickup + Trip')),
                  const Divider(height: 24),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    value: enableTimeFilter,
                    onChanged: _setTimeFilter,
                    title: Text(ar ? 'تفعيل فلتر الوقت' : 'Enable Time Filter'),
                    subtitle: Text(
                      ar
                          ? 'اجعل الرحلة ضعيفة إذا تجاوزت المدة الحد المحدد'
                          : 'Mark rides poor when trip time exceeds your limit',
                    ),
                  ),
                  AnimatedOpacity(
                    opacity: enableTimeFilter ? 1 : 0.45,
                    duration: const Duration(milliseconds: 180),
                    child: IgnorePointer(
                      ignoring: !enableTimeFilter,
                      child: Directionality(
                        textDirection: TextDirection.ltr,
                        child: Row(
                          children: [
                            IconButton.filledTonal(
                              onPressed: maxTripMinutes <= 5
                                  ? null
                                  : () => _changeMaxTripMinutes(-5),
                              icon: const Icon(Icons.chevron_left_rounded),
                            ),
                            Expanded(
                              child: Column(
                                children: [
                                  SizedBox(
                                    width: 88,
                                    child: TextField(
                                      key: const ValueKey('max_trip_minutes'),
                                      controller: maxTripMinutesController,
                                      textAlign: TextAlign.center,
                                      keyboardType: TextInputType.number,
                                      onSubmitted: _saveMaxTripMinutes,
                                      style: const TextStyle(
                                        fontSize: 28,
                                        fontWeight: FontWeight.w900,
                                      ),
                                      decoration: const InputDecoration(
                                        isDense: true,
                                        contentPadding:
                                            EdgeInsets.symmetric(vertical: 6),
                                      ),
                                    ),
                                  ),
                                  Text(
                                    ar
                                        ? 'الحد الأقصى بالدقائق'
                                        : 'Maximum Trip Time (minutes)',
                                    textAlign: TextAlign.center,
                                  ),
                                ],
                              ),
                            ),
                            IconButton.filledTonal(
                              onPressed: maxTripMinutes >= 180
                                  ? null
                                  : () => _changeMaxTripMinutes(5),
                              icon: const Icon(Icons.chevron_right_rounded),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ])),
            const SizedBox(height: 16),
            TvCard(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    ar ? 'إعدادات Trip Analyzer' : 'Trip Analyzer Settings',
                    style: const TextStyle(
                        fontSize: 18, fontWeight: FontWeight.w900),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    ar
                        ? 'أدخل أرقام عربيتك ليحسب التطبيق صافي الربح التقديري.'
                        : 'Enter your car costs to estimate real net profit.',
                    style: const TextStyle(color: Color(0xFF91A4B7)),
                  ),
                  const SizedBox(height: 14),
                  _AnalyzerNumberField(
                    controller: fuelPriceController,
                    label: ar ? 'سعر لتر البنزين' : 'Fuel price per liter',
                    suffix: ar ? 'ج.م/لتر' : 'EGP/L',
                    onChanged: (value) => _saveAnalyzerSetting(
                      AnalyzerSettings.fuelPriceKey,
                      value,
                    ),
                  ),
                  const SizedBox(height: 12),
                  _AnalyzerNumberField(
                    controller: consumptionController,
                    label: ar
                        ? 'استهلاك العربية لكل 100 كم'
                        : 'Fuel use per 100 km',
                    suffix: ar ? 'لتر/100كم' : 'L/100km',
                    onChanged: (value) => _saveAnalyzerSetting(
                      AnalyzerSettings.consumptionKey,
                      value,
                    ),
                  ),
                  const SizedBox(height: 12),
                  _AnalyzerNumberField(
                    controller: maintenanceController,
                    label: ar ? 'الصيانة لكل كيلومتر' : 'Maintenance per km',
                    suffix: ar ? 'ج.م/كم' : 'EGP/km',
                    onChanged: (value) => _saveAnalyzerSetting(
                      AnalyzerSettings.maintenanceKey,
                      value,
                    ),
                  ),
                  const SizedBox(height: 12),
                  _AnalyzerNumberField(
                    controller: dailyTargetController,
                    label: ar
                        ? 'هدف صافي الربح اليومي'
                        : 'Daily net-profit target',
                    suffix: ar ? 'ج.م' : 'EGP',
                    onChanged: (value) => _saveAnalyzerSetting(
                      AnalyzerSettings.dailyTargetKey,
                      value,
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 16),
            TvCard(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    ar ? 'لغة التطبيق' : 'App Language',
                    style: const TextStyle(
                        fontSize: 18, fontWeight: FontWeight.w900),
                  ),
                  const SizedBox(height: 12),
                  SegmentedButton<bool>(
                    segments: const [
                      ButtonSegment<bool>(
                        value: false,
                        icon: Icon(Icons.language_rounded),
                        label: Text('English'),
                      ),
                      ButtonSegment<bool>(
                        value: true,
                        icon: Icon(Icons.translate_rounded),
                        label: Text('العربية'),
                      ),
                    ],
                    selected: {ar},
                    onSelectionChanged: (selection) {
                      languageController.setArabic(selection.first);
                    },
                  ),
                ],
              ),
            ),
            const SizedBox(height: 16),
            TvCard(
                child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                  FilledButton.icon(
                      onPressed: openAccessibility,
                      icon: const Icon(Icons.accessibility_new_rounded),
                      label: Text(ar
                          ? 'إعدادات إمكانية الوصول'
                          : 'Accessibility Settings')),
                  OutlinedButton.icon(
                      onPressed: openOverlay,
                      icon: const Icon(Icons.layers_rounded),
                      label: Text(ar
                          ? 'إعدادات الظهور فوق التطبيقات'
                          : 'Overlay Settings')),
                  const SizedBox(height: 8),
                  OutlinedButton.icon(
                    onPressed: () =>
                        Navigator.pushNamed(context, '/diagnostics'),
                    icon: const Icon(Icons.bug_report_outlined),
                    label: Text(
                      ar ? 'تشخيص قبول الرحلات' : 'Acceptance Diagnostics',
                    ),
                  ),
                ])),
          ],
        ),
      ),
    );
  }
}

class _AnalyzerNumberField extends StatelessWidget {
  final TextEditingController controller;
  final String label;
  final String suffix;
  final ValueChanged<String> onChanged;

  const _AnalyzerNumberField({
    required this.controller,
    required this.label,
    required this.suffix,
    required this.onChanged,
  });

  @override
  Widget build(BuildContext context) {
    return TextField(
      controller: controller,
      keyboardType: const TextInputType.numberWithOptions(decimal: true),
      onChanged: onChanged,
      decoration: InputDecoration(
        labelText: label,
        suffixText: suffix,
        border: const OutlineInputBorder(),
      ),
    );
  }
}
