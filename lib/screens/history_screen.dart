import 'dart:convert';
import 'dart:io';
import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:path_provider/path_provider.dart';
import 'package:share_plus/share_plus.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../core/language_controller.dart';
import '../models/ride.dart';
import '../services/history_csv_exporter.dart';
import '../storage/ride_history_store.dart';
import '../widgets/stat_tile.dart';
import '../widgets/tv_card.dart';
import 'trip_analyzer_screen.dart';

class HistoryScreen extends StatefulWidget {
  const HistoryScreen({this.historyStore, super.key});

  final RideHistoryStore? historyStore;
  @override
  State<HistoryScreen> createState() => _HistoryScreenState();
}

class _HistoryScreenState extends State<HistoryScreen>
    with WidgetsBindingObserver {
  late final RideHistoryStore store;
  late Future<List<Ride>> future = store.load();
  bool clearing = false;
  bool refreshing = false;
  bool exporting = false;
  DateTime? selectedDay;
  Map<String, double> dailyBonuses = {};

  @override
  void initState() {
    super.initState();
    store = widget.historyStore ?? RideHistoryStore();
    selectedDay = dayOnly(DateTime.now());
    WidgetsBinding.instance.addObserver(this);
    languageController.addListener(_onLanguageChanged);
    store.changeNotifier.addListener(_onStoreChanged);
    Future<void>.microtask(_loadDailyBonuses);
  }

  void _onLanguageChanged() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    languageController.removeListener(_onLanguageChanged);
    store.changeNotifier.removeListener(_onStoreChanged);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      Future<void>.microtask(reload);
    }
  }

  Future<void> reload() async {
    if (!mounted) return;
    final next = store.load();
    final bonuses = await store.loadDailyBonuses();
    if (mounted) {
      setState(() {
        future = next;
        dailyBonuses = bonuses;
      });
    } else {
      future = next;
      dailyBonuses = bonuses;
    }
    await next;
  }

  Future<void> _loadDailyBonuses() async {
    final bonuses = await store.loadDailyBonuses();
    if (!mounted) return;
    setState(() => dailyBonuses = bonuses);
  }

  Future<void> refreshFromButton() async {
    if (refreshing) return;
    setState(() => refreshing = true);
    try {
      await reload();
    } finally {
      if (mounted) setState(() => refreshing = false);
    }
  }

  Future<void> exportHistory() async {
    if (exporting) return;
    final ar = languageController.isArabic;
    setState(() => exporting = true);
    try {
      final allRides = await store.load();
      final bonuses = await store.loadDailyBonuses();
      final rides = selectedDay == null
          ? allRides
          : allRides
              .where((ride) => isSameDay(ride.createdAt, selectedDay!))
              .toList();
      final bonus = selectedDay == null
          ? bonuses.values.fold<double>(0, (sum, value) => sum + value)
          : bonuses[dayKey(selectedDay!)] ?? 0.0;
      if (rides.isEmpty && bonus <= 0) {
        if (!mounted) return;
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(ar
                ? 'لا توجد بيانات لتصديرها في الفترة المختارة.'
                : 'There is no data to export for the selected period.'),
          ),
        );
        return;
      }

      final csv = HistoryCsvExporter.build(
        rides: allRides,
        dailyBonuses: bonuses,
        selectedDay: selectedDay,
      );
      final directory = await getTemporaryDirectory();
      final file = File(
        '${directory.path}${Platform.pathSeparator}'
        '${HistoryCsvExporter.fileName(selectedDay)}',
      );
      await file.writeAsString('\uFEFF$csv', encoding: utf8, flush: true);
      await Share.shareXFiles(
        [XFile(file.path, mimeType: 'text/csv')],
        subject: ar ? 'سجل رحلات TripValue' : 'TripValue ride history',
        text: selectedDay == null
            ? (ar ? 'نسخة من سجل كل الرحلات' : 'All TripValue rides')
            : (ar
                ? 'نسخة من رحلات يوم ${dayKey(selectedDay!)}'
                : 'TripValue rides for ${dayKey(selectedDay!)}'),
      );
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(ar
              ? 'تعذر تصدير السجل. حاول مرة أخرى.'
              : 'Could not export history. Please try again.'),
        ),
      );
    } finally {
      if (mounted) setState(() => exporting = false);
    }
  }

  void _onStoreChanged() {
    if (!mounted) return;
    Future<void>.microtask(reload);
  }

  Future<void> addRideManually() async {
    final ar = languageController.isArabic;
    final fareController = TextEditingController();
    final pickupController = TextEditingController(text: '0.0');
    final tripController = TextEditingController();
    DateTime selectedManualDay = selectedDay ?? dayOnly(DateTime.now());
    final result = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => StatefulBuilder(
        builder: (dialogContext, setDialogState) => AlertDialog(
          scrollable: true,
          title: Text(ar ? 'إضافة رحلة يدويًا' : 'Add ride manually'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              ListTile(
                contentPadding: EdgeInsets.zero,
                leading: const Icon(Icons.calendar_month_rounded),
                title: Text(ar ? 'يوم الرحلة' : 'Ride day'),
                subtitle: Text(
                  '${selectedManualDay.day.toString().padLeft(2, '0')}/'
                  '${selectedManualDay.month.toString().padLeft(2, '0')}/'
                  '${selectedManualDay.year}',
                ),
                trailing: TextButton(
                  onPressed: () async {
                    final now = DateTime.now();
                    final today = DateTime(now.year, now.month, now.day);
                    final picked = await showDatePicker(
                      context: dialogContext,
                      initialDate: selectedManualDay,
                      firstDate:
                          DateTime(today.year - 2, today.month, today.day),
                      lastDate:
                          DateTime(today.year + 1, today.month, today.day),
                    );
                    if (picked == null) return;
                    setDialogState(() => selectedManualDay = dayOnly(picked));
                  },
                  child: Text(ar ? 'تغيير' : 'Change'),
                ),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: fareController,
                autofocus: true,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: InputDecoration(
                  labelText: ar ? 'سعر الرحلة' : 'Ride fare',
                  suffixText: ar ? 'ج.م' : 'EGP',
                ),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: pickupController,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: InputDecoration(
                  labelText: ar ? 'مسافة الوصول' : 'Pickup distance',
                  suffixText: ar ? 'كم' : 'km',
                ),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: tripController,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: InputDecoration(
                  labelText: ar ? 'مسافة الرحلة' : 'Trip distance',
                  suffixText: ar ? 'كم' : 'km',
                ),
              ),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(dialogContext, false),
              child: Text(ar ? 'إلغاء' : 'Cancel'),
            ),
            FilledButton.icon(
              onPressed: () => Navigator.pop(dialogContext, true),
              icon: const Icon(Icons.add_rounded),
              label: Text(ar ? 'إضافة' : 'Add'),
            ),
          ],
        ),
      ),
    );

    double? numberOf(String value) => double.tryParse(
          value
              .trim()
              .replaceAll('٬', '')
              .replaceAll('٫', '.')
              .replaceAll(',', '.'),
        );
    final fare = numberOf(fareController.text);
    final pickup = numberOf(pickupController.text);
    final trip = numberOf(tripController.text);
    await Future<void>.delayed(const Duration(milliseconds: 300));
    fareController.dispose();
    pickupController.dispose();
    tripController.dispose();
    if (result != true) return;
    if (fare == null ||
        fare <= 0 ||
        pickup == null ||
        pickup < 0 ||
        trip == null ||
        trip <= 0) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
            content: Text(
                ar ? 'أدخل بيانات رحلة صحيحة' : 'Enter valid ride values')),
      );
      return;
    }

    final prefs = await SharedPreferences.getInstance();
    final minimumRate =
        (prefs.getInt('evaluation_min_rate_tenths') ?? 80) / 10.0;
    final includePickup = prefs.getBool('evaluation_include_pickup') ?? true;
    final ratedDistance = includePickup ? pickup + trip : trip;
    final rate = fare / ratedDistance.clamp(0.1, double.infinity);
    final now = DateTime.now();
    final createdAt = DateTime(
      selectedManualDay.year,
      selectedManualDay.month,
      selectedManualDay.day,
      now.hour,
      now.minute,
      now.second,
      now.millisecond,
      now.microsecond,
    );
    await store.add(Ride(
      fare: fare,
      pickupKm: pickup,
      tripKm: trip,
      rate: rate,
      isGood: rate >= minimumRate,
      createdAt: createdAt,
      isExplicitDecision: true,
    ));
    if (!mounted) return;
    await reload();
  }

  Future<void> chooseDay(List<Ride> rides) async {
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final rideDays = rides.map((ride) => dayOnly(ride.createdAt)).toList();
    final earliest = rideDays.isEmpty
        ? DateTime(today.year - 1, today.month, today.day)
        : rideDays.reduce((a, b) => a.isBefore(b) ? a : b);
    final latestRide = rideDays.isEmpty
        ? today
        : rideDays.reduce((a, b) => a.isAfter(b) ? a : b);
    final lastDate = latestRide.isAfter(today) ? latestRide : today;
    final initial = selectedDay ?? (rideDays.isEmpty ? today : latestRide);

    final picked = await showDatePicker(
      context: context,
      initialDate: initial,
      firstDate: earliest,
      lastDate: lastDate,
    );
    if (picked != null && mounted) {
      setState(() => selectedDay = dayOnly(picked));
    }
  }

  DateTime dayOnly(DateTime value) {
    final local = value.toLocal();
    return DateTime(local.year, local.month, local.day);
  }

  String dayKey(DateTime value) {
    final day = dayOnly(value);
    return '${day.year.toString().padLeft(4, '0')}-'
        '${day.month.toString().padLeft(2, '0')}-'
        '${day.day.toString().padLeft(2, '0')}';
  }

  bool isSameDay(DateTime value, DateTime day) => dayOnly(value) == day;

  Future<void> editDailyBonus(DateTime day) async {
    final ar = languageController.isArabic;
    final key = dayKey(day);
    final controller = TextEditingController(
      text: (dailyBonuses[key] ?? 0) > 0
          ? dailyBonuses[key]!.toStringAsFixed(2)
          : '',
    );
    final result = await showDialog<String?>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(ar ? 'بونص اليوم' : 'Daily bonus'),
        content: TextField(
          controller: controller,
          autofocus: true,
          keyboardType: const TextInputType.numberWithOptions(decimal: true),
          decoration: InputDecoration(
            labelText: ar ? 'مبلغ البونص' : 'Bonus amount',
            suffixText: ar ? 'ج.م' : 'EGP',
            helperText: ar
                ? 'اتركها فاضية أو 0 لمسح البونص'
                : 'Leave empty or 0 to remove the bonus',
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: Text(ar ? 'إلغاء' : 'Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, controller.text),
            child: Text(ar ? 'حفظ' : 'Save'),
          ),
        ],
      ),
    );
    await Future<void>.delayed(const Duration(milliseconds: 250));
    controller.dispose();
    if (result == null) return;
    final normalized = result
        .trim()
        .replaceAll('٬', '')
        .replaceAll('٫', '.')
        .replaceAll(',', '.');
    final value = normalized.isEmpty ? 0.0 : double.tryParse(normalized);
    if (value == null || value < 0) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
            content: Text(
                ar ? 'أدخل مبلغ بونص صحيح' : 'Enter a valid bonus amount')),
      );
      return;
    }
    await store.setDailyBonus(key, value);
    if (!mounted) return;
    await reload();
  }

  Future<void> clear() async {
    final ar = languageController.isArabic;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(ar ? 'مسح سجل الرحلات؟' : 'Clear ride history?'),
        content: Text(
          ar
              ? 'سيتم حذف كل الرحلات المحفوظة نهائيًا. هل تريد المتابعة؟'
              : 'All saved rides will be permanently deleted. Continue?',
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

    if (confirmed != true || !mounted) return;
    setState(() => clearing = true);

    await store.clear();
    if (!mounted) return;

    setState(() {
      future = Future.value(const <Ride>[]);
      clearing = false;
    });

    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(ar ? 'تم مسح سجل الرحلات' : 'Ride history cleared'),
      ),
    );
  }

  Future<void> editRide(Ride ride) async {
    final ar = languageController.isArabic;
    final fareController = TextEditingController(
      text: ride.finalFare?.toStringAsFixed(2) ?? '',
    );
    final tripController = TextEditingController(
      text: ride.tripKm.toStringAsFixed(1),
    );

    final result = await showDialog<Map<String, String>>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        insetPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 24),
        scrollable: true,
        title: Text(ar ? 'تعديل بيانات الرحلة' : 'Edit ride details'),
        content: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 420),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                ar
                    ? 'سعر العرض: ${ride.fare.toStringAsFixed(2)} ج.م'
                    : 'Offered fare: ${ride.fare.toStringAsFixed(2)} EGP',
              ),
              const SizedBox(height: 12),
              TextField(
                controller: fareController,
                autofocus: true,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: InputDecoration(
                  labelText: ar ? 'السعر بعد انتهاء الرحلة' : 'Fare after trip',
                  suffixText: ar ? 'ج.م' : 'EGP',
                ),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: tripController,
                keyboardType:
                    const TextInputType.numberWithOptions(decimal: true),
                decoration: InputDecoration(
                  labelText: ar ? 'مسافة الرحلة' : 'Trip distance',
                  suffixText: ar ? 'كم' : 'km',
                ),
              ),
            ],
          ),
        ),
        actionsOverflowButtonSpacing: 8,
        actions: [
          if (ride.finalFare != null)
            TextButton(
              onPressed: () => Navigator.pop(dialogContext, {
                'fare': '',
                'trip': tripController.text,
              }),
              child: Text(ar ? 'حذف السعر النهائي' : 'Remove final fare'),
            ),
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: Text(ar ? 'إلغاء' : 'Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, {
              'fare': fareController.text,
              'trip': tripController.text,
            }),
            child: Text(ar ? 'حفظ' : 'Save'),
          ),
        ],
      ),
    );
    // The dialog route is still animating for a few frames after pop returns.
    // Keep the controller alive until its TextField is fully removed.
    await Future<void>.delayed(const Duration(milliseconds: 350));
    fareController.dispose();
    tripController.dispose();
    if (result == null) return;

    final normalizedFare = result['fare']!.trim().replaceAll(',', '.');
    final normalizedTrip = result['trip']!.trim().replaceAll(',', '.');
    final finalFare =
        normalizedFare.isEmpty ? null : double.tryParse(normalizedFare);
    final tripKm = double.tryParse(normalizedTrip);
    if (normalizedFare.isNotEmpty && (finalFare == null || finalFare <= 0)) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(ar ? 'أدخل سعرًا صحيحًا' : 'Enter a valid fare'),
        ),
      );
      return;
    }

    if (tripKm == null || tripKm <= 0) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
              ar ? 'أدخل مسافة رحلة صحيحة' : 'Enter a valid trip distance'),
        ),
      );
      return;
    }

    final prefs = await SharedPreferences.getInstance();
    final minimumRate =
        (prefs.getInt('evaluation_min_rate_tenths') ?? 80) / 10.0;
    await store.update(ride.withHistoryEdits(
      finalFare: finalFare,
      tripKm: tripKm,
      minimumRate: minimumRate,
    ));
    if (!mounted) return;
    await reload();
  }

  Future<void> deleteRide(Ride ride) async {
    final ar = languageController.isArabic;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(ar ? 'مسح الرحلة؟' : 'Delete this ride?'),
        content: Text(
          ar
              ? 'سيتم حذف هذه الرحلة فقط من السجل.'
              : 'Only this ride will be removed from history.',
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
    await store.remove(ride);
    if (!mounted) return;
    await reload();
  }

  @override
  Widget build(BuildContext context) {
    final ar = languageController.isArabic;

    return Scaffold(
      floatingActionButton: null,
      appBar: AppBar(
        title: Text(ar ? 'سجل الرحلات' : 'History',
            style: const TextStyle(fontWeight: FontWeight.w900)),
        actions: [
          IconButton(
            tooltip: ar ? 'تحديث' : 'Refresh',
            onPressed: refreshing ? null : refreshFromButton,
            icon: refreshing
                ? const SizedBox.square(
                    dimension: 20,
                    child: CircularProgressIndicator(strokeWidth: 2.3),
                  )
                : const Icon(Icons.refresh_rounded),
          ),
          IconButton(
            tooltip: selectedDay == null
                ? (ar ? 'تصدير كل السجل' : 'Export all history')
                : (ar ? 'تصدير اليوم المختار' : 'Export selected day'),
            onPressed: exporting ? null : exportHistory,
            icon: exporting
                ? const SizedBox.square(
                    dimension: 20,
                    child: CircularProgressIndicator(strokeWidth: 2.3),
                  )
                : const Icon(Icons.file_download_outlined),
          ),
          IconButton(
            tooltip: ar ? 'مسح السجل' : 'Clear history',
            onPressed: clearing ? null : clear,
            icon: clearing
                ? const SizedBox.square(
                    dimension: 22,
                    child: CircularProgressIndicator(strokeWidth: 2.5),
                  )
                : const Icon(Icons.delete_outline_rounded),
          )
        ],
      ),
      body: FutureBuilder<List<Ride>>(
        future: future,
        builder: (context, snap) {
          final allRides = snap.data ?? [];
          final rides = selectedDay == null
              ? allRides
              : allRides
                  .where((ride) => isSameDay(ride.createdAt, selectedDay!))
                  .toList();
          final rideRevenue =
              rides.fold<double>(0, (s, r) => s + r.effectiveFare);
          final bonus = selectedDay == null
              ? dailyBonuses.values.fold<double>(0, (s, value) => s + value)
              : dailyBonuses[dayKey(selectedDay!)] ?? 0.0;
          final revenue = rideRevenue + bonus;
          final good = rides.where((r) => r.isGood).length;
          final bad = rides.length - good;
          return RefreshIndicator(
            onRefresh: reload,
            child: ListView(
                physics: const AlwaysScrollableScrollPhysics(),
                padding: EdgeInsets.all(
                  MediaQuery.sizeOf(context).width < 360 ? 12 : 18,
                ),
                children: [
                  _HistoryDayFilter(
                    rides: allRides,
                    selectedDay: selectedDay,
                    bonusDays: dailyBonuses.keys.toSet(),
                    ar: ar,
                    onSelected: (day) => setState(() => selectedDay = day),
                    onCalendar: () => chooseDay(allRides),
                  ),
                  const SizedBox(height: 12),
                  Row(children: [
                    Expanded(
                        child: StatTile(
                            label: ar ? 'جيدة' : 'Good',
                            value: '$good',
                            icon: Icons.check_circle_rounded,
                            color: Colors.greenAccent)),
                    const SizedBox(width: 12),
                    Expanded(
                        child: StatTile(
                            label: ar ? 'ضعيفة' : 'Bad',
                            value: '$bad',
                            icon: Icons.cancel_rounded,
                            color: Colors.redAccent)),
                  ]),
                  const SizedBox(height: 12),
                  StatTile(
                    label: ar ? 'الإيراد' : 'Revenue',
                    value: ar
                        ? '${revenue.toStringAsFixed(0)} ج.م'
                        : '${revenue.toStringAsFixed(0)} EGP',
                    icon: Icons.payments_rounded,
                  ),
                  if (bonus > 0 || selectedDay != null) ...[
                    const SizedBox(height: 12),
                    TvCard(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 14, vertical: 12),
                      child: LayoutBuilder(
                        builder: (context, constraints) {
                          final narrow = constraints.maxWidth < 340;
                          final bonusDetails = Row(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Icon(
                                Icons.card_giftcard_rounded,
                                color: bonus > 0
                                    ? Colors.amberAccent
                                    : const Color(0xFF91A4B7),
                              ),
                              const SizedBox(width: 10),
                              Expanded(
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                                    Text(
                                      ar ? 'بونص اليوم' : 'Daily bonus',
                                      style: const TextStyle(
                                          fontWeight: FontWeight.w900),
                                    ),
                                    const SizedBox(height: 2),
                                    Text(
                                      selectedDay == null
                                          ? (ar
                                              ? 'إجمالي بونص كل الأيام: ${bonus.toStringAsFixed(0)} ج.م'
                                              : 'All-days bonus total: ${bonus.toStringAsFixed(0)} EGP')
                                          : (bonus > 0
                                              ? (ar
                                                  ? '+ ${bonus.toStringAsFixed(0)} ج.م مضاف للإيراد'
                                                  : '+ ${bonus.toStringAsFixed(0)} EGP added to revenue')
                                              : (ar
                                                  ? 'لا يوجد بونص لهذا اليوم'
                                                  : 'No bonus for this day')),
                                      style: const TextStyle(
                                          color: Color(0xFF91A4B7)),
                                    ),
                                  ],
                                ),
                              ),
                            ],
                          );
                          final editButton = FilledButton.tonalIcon(
                            onPressed: selectedDay == null
                                ? null
                                : () => editDailyBonus(selectedDay!),
                            icon: const Icon(Icons.edit_rounded, size: 18),
                            label: Text(selectedDay == null
                                ? (ar ? 'اختر يوم' : 'Pick day')
                                : (ar ? 'تعديل' : 'Edit')),
                          );
                          if (narrow) {
                            return Column(
                              crossAxisAlignment: CrossAxisAlignment.stretch,
                              children: [
                                bonusDetails,
                                const SizedBox(height: 10),
                                Align(
                                  alignment: AlignmentDirectional.centerEnd,
                                  child: editButton,
                                ),
                              ],
                            );
                          }
                          return Row(
                            children: [
                              Expanded(child: bonusDetails),
                              editButton,
                            ],
                          );
                        },
                      ),
                    ),
                  ],
                  const SizedBox(height: 12),
                  SizedBox(
                    width: double.infinity,
                    child: FilledButton.icon(
                      onPressed: addRideManually,
                      icon: const Icon(Icons.add_road_rounded),
                      label: Padding(
                        padding: const EdgeInsets.symmetric(vertical: 12),
                        child: Text(
                          ar ? 'إضافة رحلة' : 'Add ride',
                          style: const TextStyle(fontWeight: FontWeight.w800),
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(height: 16),
                  _PerformanceCard(rides: rides),
                  const SizedBox(height: 16),
                  if (rides.isEmpty)
                    TvCard(
                        child: Text(ar
                            ? 'لا توجد رحلات محفوظة.'
                            : 'No saved rides yet.'))
                  else
                    ...rides.map((r) => Padding(
                        padding: const EdgeInsets.only(bottom: 12),
                        child: _RideItem(
                          ride: r,
                          onEdit: () => editRide(r),
                          onDelete: () => deleteRide(r),
                          onAnalyze: () => Navigator.of(context).push(
                            MaterialPageRoute<void>(
                              builder: (_) => TripAnalyzerScreen(ride: r),
                            ),
                          ),
                        ))),
                ]),
          );
        },
      ),
    );
  }
}

class _HistoryDayFilter extends StatelessWidget {
  final List<Ride> rides;
  final DateTime? selectedDay;
  final Set<String> bonusDays;
  final bool ar;
  final ValueChanged<DateTime?> onSelected;
  final VoidCallback onCalendar;

  const _HistoryDayFilter({
    required this.rides,
    required this.selectedDay,
    required this.bonusDays,
    required this.ar,
    required this.onSelected,
    required this.onCalendar,
  });

  @override
  Widget build(BuildContext context) {
    DateTime? parseDayKey(String key) {
      final parts = key.split('-');
      if (parts.length != 3) return null;
      final year = int.tryParse(parts[0]);
      final month = int.tryParse(parts[1]);
      final day = int.tryParse(parts[2]);
      if (year == null || month == null || day == null) return null;
      return DateTime(year, month, day);
    }

    final days = {
      ...rides.map((ride) {
        final local = ride.createdAt.toLocal();
        return DateTime(local.year, local.month, local.day);
      }),
      ...bonusDays.map(parseDayKey).whereType<DateTime>(),
    }.toList()
      ..sort((a, b) => b.compareTo(a));
    if (selectedDay != null && !days.contains(selectedDay)) {
      days.insert(0, selectedDay!);
    }

    String format(DateTime day) => '${day.day.toString().padLeft(2, '0')}/'
        '${day.month.toString().padLeft(2, '0')}/${day.year}';

    return TvCard(
      padding: const EdgeInsets.fromLTRB(14, 10, 8, 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(Icons.calendar_month_rounded, size: 22),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  selectedDay == null
                      ? (ar ? 'كل الأيام' : 'All days')
                      : format(selectedDay!),
                  style: const TextStyle(fontWeight: FontWeight.w900),
                ),
              ),
              IconButton(
                tooltip: ar ? 'اختيار يوم' : 'Choose day',
                onPressed: onCalendar,
                icon: const Icon(Icons.date_range_rounded),
              ),
            ],
          ),
          SizedBox(
            height: 42,
            child: ListView.separated(
              scrollDirection: Axis.horizontal,
              itemCount: days.length + 1,
              separatorBuilder: (_, __) => const SizedBox(width: 8),
              itemBuilder: (context, index) {
                final day = index == 0 ? null : days[index - 1];
                return ChoiceChip(
                  label:
                      Text(day == null ? (ar ? 'الكل' : 'All') : format(day)),
                  selected: selectedDay == day,
                  onSelected: (_) => onSelected(day),
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

enum _PerformanceView { distribution, trend }

class _PerformanceCard extends StatefulWidget {
  final List<Ride> rides;

  const _PerformanceCard({required this.rides});

  @override
  State<_PerformanceCard> createState() => _PerformanceCardState();
}

class _PerformanceCardState extends State<_PerformanceCard> {
  _PerformanceView view = _PerformanceView.distribution;

  @override
  Widget build(BuildContext context) {
    final ar = languageController.isArabic;
    final rides = widget.rides;
    final total = rides.length;
    final good = rides.where((ride) => ride.isGood).length;
    final bad = total - good;
    final successRate = total == 0 ? 0.0 : good * 100.0 / total;
    final averageRate = total == 0
        ? 0.0
        : rides.fold<double>(0, (sum, ride) => sum + ride.effectiveRate) /
            total;
    final recent = rides.take(12).toList().reversed.toList();

    final level = total == 0
        ? (ar
            ? 'ابدأ قبول الرحلات لتظهر إحصائياتك'
            : 'Accept rides to build your stats')
        : successRate >= 80
            ? (ar ? 'مستوى ممتاز — حافظ عليه' : 'Excellent level — keep it up')
            : successRate >= 60
                ? (ar
                    ? 'تقدم جيد — أنت تتحسن'
                    : 'Good progress — you are improving')
                : (ar
                    ? 'استمر — اختيارات أدق تصنع الفرق'
                    : 'Keep going — smarter choices add up');

    return TvCard(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            ar ? 'مستوى الأداء' : 'Performance',
            style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w900),
          ),
          const SizedBox(height: 6),
          Text(level, style: const TextStyle(color: Color(0xFF91A4B7))),
          const SizedBox(height: 14),
          SizedBox(
            width: double.infinity,
            child: SegmentedButton<_PerformanceView>(
              segments: [
                ButtonSegment(
                  value: _PerformanceView.distribution,
                  icon: const Icon(Icons.donut_large_rounded),
                  label: Text(ar ? 'دائرة' : 'Circle'),
                ),
                ButtonSegment(
                  value: _PerformanceView.trend,
                  icon: const Icon(Icons.bar_chart_rounded),
                  label: Text(ar ? 'الرسم' : 'Trend'),
                ),
              ],
              selected: {view},
              showSelectedIcon: false,
              onSelectionChanged: (selection) {
                setState(() => view = selection.first);
              },
            ),
          ),
          const SizedBox(height: 18),
          if (view == _PerformanceView.distribution)
            Row(
              children: [
                SizedBox.square(
                  dimension: 126,
                  child: Stack(
                    alignment: Alignment.center,
                    children: [
                      CustomPaint(
                        size: const Size.square(126),
                        painter: _RideDonutPainter(
                          good: good,
                          bad: bad,
                        ),
                      ),
                      Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(
                            '${successRate.toStringAsFixed(0)}%',
                            style: const TextStyle(
                              fontSize: 25,
                              fontWeight: FontWeight.w900,
                            ),
                          ),
                          Text(
                            ar ? 'جيدة' : 'Good',
                            style: const TextStyle(
                              color: Color(0xFF91A4B7),
                              fontSize: 12,
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 18),
                Expanded(
                  child: Column(
                    children: [
                      _PerformanceStat(
                        color: Colors.greenAccent,
                        label: ar ? 'جيدة' : 'Good',
                        value: '$good',
                      ),
                      const SizedBox(height: 10),
                      _PerformanceStat(
                        color: Colors.redAccent,
                        label: ar ? 'ضعيفة' : 'Bad',
                        value: '$bad',
                      ),
                      const SizedBox(height: 10),
                      _PerformanceStat(
                        color: Theme.of(context).colorScheme.primary,
                        label: ar ? 'متوسط الكيلو' : 'Average rate',
                        value: ar
                            ? '${averageRate.toStringAsFixed(2)} ج.م'
                            : '${averageRate.toStringAsFixed(2)} EGP',
                      ),
                    ],
                  ),
                ),
              ],
            ),
          if (view == _PerformanceView.trend && recent.isNotEmpty) ...[
            const SizedBox(height: 20),
            Text(
              ar ? 'آخر ${recent.length} رحلة' : 'Last ${recent.length} rides',
              style: const TextStyle(fontWeight: FontWeight.w800),
            ),
            const SizedBox(height: 10),
            SizedBox(
              width: double.infinity,
              height: 132,
              child: CustomPaint(
                key: const ValueKey('stock_trend_chart'),
                painter: _StockTrendPainter(rides: recent),
              ),
            ),
            const SizedBox(height: 8),
            Row(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                _LegendDot(
                    color: Colors.greenAccent, label: ar ? 'جيدة' : 'Good'),
                const SizedBox(width: 16),
                _LegendDot(
                    color: Colors.redAccent, label: ar ? 'ضعيفة' : 'Bad'),
              ],
            ),
          ],
          if (view == _PerformanceView.trend && recent.isEmpty)
            SizedBox(
              height: 126,
              child: Center(
                child: Text(
                  ar ? 'لا توجد رحلات للرسم بعد' : 'No rides to chart yet',
                  style: const TextStyle(color: Color(0xFF91A4B7)),
                ),
              ),
            ),
        ],
      ),
    );
  }
}

class _PerformanceStat extends StatelessWidget {
  final Color color;
  final String label;
  final String value;

  const _PerformanceStat({
    required this.color,
    required this.label,
    required this.value,
  });

  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        Container(
          width: 10,
          height: 10,
          decoration: BoxDecoration(color: color, shape: BoxShape.circle),
        ),
        const SizedBox(width: 8),
        Expanded(
          child: Text(
            label,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(color: Color(0xFF91A4B7)),
          ),
        ),
        const SizedBox(width: 4),
        Flexible(
          child: FittedBox(
            fit: BoxFit.scaleDown,
            alignment: AlignmentDirectional.centerEnd,
            child: Text(
              value,
              style: const TextStyle(fontWeight: FontWeight.w900),
            ),
          ),
        ),
      ],
    );
  }
}

class _LegendDot extends StatelessWidget {
  final Color color;
  final String label;

  const _LegendDot({required this.color, required this.label});

  @override
  Widget build(BuildContext context) {
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        Container(
          width: 8,
          height: 8,
          decoration: BoxDecoration(color: color, shape: BoxShape.circle),
        ),
        const SizedBox(width: 5),
        Text(label, style: const TextStyle(fontSize: 12)),
      ],
    );
  }
}

class _StockTrendPainter extends CustomPainter {
  final List<Ride> rides;

  const _StockTrendPainter({required this.rides});

  @override
  void paint(Canvas canvas, Size size) {
    if (rides.isEmpty || size.isEmpty) return;

    const horizontalPadding = 8.0;
    const verticalPadding = 12.0;
    final chart = Rect.fromLTWH(
      horizontalPadding,
      verticalPadding,
      size.width - horizontalPadding * 2,
      size.height - verticalPadding * 2,
    );

    final gridPaint = Paint()
      ..color = const Color(0x332D4558)
      ..strokeWidth = 1;
    for (var i = 0; i <= 4; i++) {
      final y = chart.top + chart.height * i / 4;
      canvas.drawLine(Offset(chart.left, y), Offset(chart.right, y), gridPaint);
    }
    final verticalLines = math.min(6, math.max(2, rides.length));
    for (var i = 0; i <= verticalLines; i++) {
      final x = chart.left + chart.width * i / verticalLines;
      canvas.drawLine(Offset(x, chart.top), Offset(x, chart.bottom), gridPaint);
    }

    final rates = rides.map((ride) => ride.effectiveRate).toList();
    var minimum = rates.reduce(math.min);
    var maximum = rates.reduce(math.max);
    if ((maximum - minimum).abs() < 0.01) {
      minimum -= 1;
      maximum += 1;
    } else {
      final padding = (maximum - minimum) * 0.16;
      minimum -= padding;
      maximum += padding;
    }

    final points = <Offset>[];
    for (var i = 0; i < rates.length; i++) {
      final x = rates.length == 1
          ? chart.center.dx
          : chart.left + chart.width * i / (rates.length - 1);
      final normalized = (rates[i] - minimum) / (maximum - minimum);
      points.add(Offset(x, chart.bottom - normalized * chart.height));
    }

    if (points.length > 1) {
      final area = Path()..moveTo(points.first.dx, chart.bottom);
      for (final point in points) {
        area.lineTo(point.dx, point.dy);
      }
      area
        ..lineTo(points.last.dx, chart.bottom)
        ..close();
      canvas.drawPath(
        area,
        Paint()
          ..shader = const LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [Color(0x5500E5C3), Color(0x0000E5C3)],
          ).createShader(chart),
      );

      final glowPaint = Paint()
        ..color = const Color(0x5500E5C3)
        ..style = PaintingStyle.stroke
        ..strokeWidth = 7
        ..strokeCap = StrokeCap.round
        ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 5);
      final glowPath = Path()..moveTo(points.first.dx, points.first.dy);
      for (final point in points.skip(1)) {
        glowPath.lineTo(point.dx, point.dy);
      }
      canvas.drawPath(glowPath, glowPaint);

      for (var i = 1; i < points.length; i++) {
        final rising = rates[i] >= rates[i - 1];
        canvas.drawLine(
          points[i - 1],
          points[i],
          Paint()
            ..color = rising ? Colors.greenAccent : Colors.redAccent
            ..strokeWidth = 3
            ..strokeCap = StrokeCap.round,
        );
      }
    }

    for (var i = 0; i < points.length; i++) {
      canvas.drawCircle(points[i], 5, Paint()..color = const Color(0xFF0B0F14));
      canvas.drawCircle(
        points[i],
        3.2,
        Paint()
          ..color = rides[i].isGood ? Colors.greenAccent : Colors.redAccent,
      );
    }
  }

  @override
  bool shouldRepaint(covariant _StockTrendPainter oldDelegate) {
    if (rides.length != oldDelegate.rides.length) return true;
    for (var i = 0; i < rides.length; i++) {
      if (rides[i].effectiveRate != oldDelegate.rides[i].effectiveRate ||
          rides[i].isGood != oldDelegate.rides[i].isGood) {
        return true;
      }
    }
    return false;
  }
}

class _RideDonutPainter extends CustomPainter {
  final int good;
  final int bad;

  const _RideDonutPainter({required this.good, required this.bad});

  @override
  void paint(Canvas canvas, Size size) {
    final center = size.center(Offset.zero);
    final radius = math.min(size.width, size.height) / 2 - 10;
    const strokeWidth = 14.0;
    final rect = Rect.fromCircle(center: center, radius: radius);
    final total = good + bad;

    final background = Paint()
      ..color = const Color(0xFF263442)
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth;
    canvas.drawCircle(center, radius, background);

    if (total == 0) return;

    final goodSweep = math.pi * 2 * good / total;
    final badSweep = math.pi * 2 - goodSweep;
    final goodPaint = Paint()
      ..color = Colors.greenAccent
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth
      ..strokeCap = StrokeCap.round;
    final badPaint = Paint()
      ..color = Colors.redAccent
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth
      ..strokeCap = StrokeCap.round;

    const start = -math.pi / 2;
    if (badSweep > 0) canvas.drawArc(rect, start, badSweep, false, badPaint);
    if (goodSweep > 0) {
      canvas.drawArc(rect, start + badSweep, goodSweep, false, goodPaint);
    }
  }

  @override
  bool shouldRepaint(covariant _RideDonutPainter oldDelegate) {
    return good != oldDelegate.good || bad != oldDelegate.bad;
  }
}

class _RideItem extends StatelessWidget {
  final Ride ride;
  final VoidCallback onEdit;
  final VoidCallback onDelete;
  final VoidCallback onAnalyze;

  const _RideItem({
    required this.ride,
    required this.onEdit,
    required this.onDelete,
    required this.onAnalyze,
  });

  @override
  Widget build(BuildContext context) {
    final excellent = ride.isGood && ride.effectiveRate >= 10.0;
    final color = excellent
        ? const Color(0xFF43E6A8)
        : ride.isGood
            ? const Color(0xFFB6F36B)
            : Colors.redAccent;
    final ar = languageController.isArabic;
    final createdAt = ride.createdAt.toLocal();
    final date =
        '${_twoDigits(createdAt.day)}/${_twoDigits(createdAt.month)}/${createdAt.year} | '
        '${_twoDigits(createdAt.hour)}:${_twoDigits(createdAt.minute)}';
    return TvCard(
        child: Row(children: [
      Icon(
          excellent
              ? Icons.auto_graph_rounded
              : ride.isGood
                  ? Icons.trending_up_rounded
                  : Icons.trending_down_rounded,
          color: color),
      const SizedBox(width: 12),
      Expanded(
          child:
              Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(
          ride.finalFare == null
              ? (ar
                  ? 'العرض ${ride.fare.toStringAsFixed(2)} ج.م | ${ride.rate.toStringAsFixed(2)} ج.م/كم'
                  : 'Offer ${ride.fare.toStringAsFixed(2)} EGP | ${ride.rate.toStringAsFixed(2)} EGP/km')
              : (ar
                  ? 'العرض: ${ride.fare.toStringAsFixed(2)} ج.م'
                  : 'Offer: ${ride.fare.toStringAsFixed(2)} EGP'),
          maxLines: 2,
          overflow: TextOverflow.ellipsis,
          style: const TextStyle(fontWeight: FontWeight.w900),
        ),
        if (ride.finalFare != null) ...[
          const SizedBox(height: 3),
          Text(
            ar
                ? 'النهائي: ${ride.finalFare!.toStringAsFixed(2)} ج.م | ${ride.effectiveRate.toStringAsFixed(2)} ج.م/كم'
                : 'Final: ${ride.finalFare!.toStringAsFixed(2)} EGP | ${ride.effectiveRate.toStringAsFixed(2)} EGP/km',
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: const TextStyle(
              color: Colors.amberAccent,
              fontWeight: FontWeight.w800,
            ),
          ),
        ],
        const SizedBox(height: 3),
        Text(
            ar
                ? 'الاستلام ${ride.pickupKm.toStringAsFixed(1)} كم | الرحلة ${ride.tripKm.toStringAsFixed(1)} كم'
                : 'Pickup ${ride.pickupKm.toStringAsFixed(1)} km | Trip ${ride.tripKm.toStringAsFixed(1)} km',
            style: const TextStyle(color: Color(0xFF91A4B7))),
        const SizedBox(height: 3),
        Wrap(
          spacing: 8,
          runSpacing: 3,
          children: [
            Text(
              excellent
                  ? (ar ? 'رحلة ممتازة' : 'Excellent ride')
                  : ride.isGood
                      ? (ar ? 'رحلة جيدة' : 'Good ride')
                      : (ar ? 'رحلة ضعيفة' : 'Poor ride'),
              style: TextStyle(color: color, fontWeight: FontWeight.w700),
            ),
            Text(
              date,
              style: const TextStyle(
                color: Color(0xFF71869A),
                fontSize: 12,
              ),
            ),
          ],
        ),
      ])),
      Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          IconButton(
            tooltip: ar ? 'تحليل الرحلة' : 'Analyze ride',
            onPressed: onAnalyze,
            color: Theme.of(context).colorScheme.primary,
            icon: const Icon(Icons.analytics_rounded),
          ),
          IconButton(
            tooltip: ar ? 'تعديل السعر والمسافة' : 'Edit fare and distance',
            onPressed: onEdit,
            icon: const Icon(Icons.edit_rounded),
          ),
          IconButton(
            tooltip: ar ? 'مسح الرحلة' : 'Delete ride',
            onPressed: onDelete,
            color: Colors.redAccent,
            icon: const Icon(Icons.delete_outline_rounded),
          ),
        ],
      ),
    ]));
  }

  String _twoDigits(int value) => value.toString().padLeft(2, '0');
}
