import 'dart:async';
import 'dart:convert';

import 'package:android_intent_plus/android_intent.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:image_picker/image_picker.dart';

import '../core/language_controller.dart';
import '../models/analyzer_settings.dart';
import '../models/ride.dart';
import '../models/user_entitlement.dart';
import '../models/user_profile.dart';
import '../services/auth_service.dart';
import '../services/entitlement_service.dart';
import '../services/profile_service.dart';
import '../storage/ride_history_store.dart';
import '../widgets/account_drawer.dart';
import '../widgets/stat_tile.dart';
import '../widgets/tv_card.dart';
import 'auth/login_screen.dart';

class DashboardScreen extends StatefulWidget {
  const DashboardScreen({super.key});

  static bool shouldPersistRideEvent(Map<String, dynamic> payload) {
    final explicit = payload['isExplicitDecision'];
    if (explicit is bool) {
      return explicit;
    }

    final reason = payload['decisionReason']?.toString().toLowerCase();
    if (reason == null || reason.isEmpty) {
      return false;
    }

    return reason.contains('explicit') || reason.contains('confirm');
  }

  @override
  State<DashboardScreen> createState() => _DashboardScreenState();
}

class _DashboardScreenState extends State<DashboardScreen>
    with WidgetsBindingObserver, SingleTickerProviderStateMixin {
  static const EventChannel _rideEvents =
      EventChannel('com.tripvalue.app/ride_events');

  static const MethodChannel _monitorChannel =
      MethodChannel('com.tripvalue.app/ocr_monitor');

  final _history = RideHistoryStore();

  StreamSubscription<dynamic>? _sub;
  late final AnimationController _observationWheelController;

  Ride? _lastRide;
  int _good = 0;
  int _bad = 0;
  bool _monitoring = false;
  bool _monitorBusy = false;
  bool _accessibilityEnabled = false;
  UserEntitlement? _userEntitlement;
  bool _isEntitlementLoading = true;
  UserProfile? _userProfile;
  bool _isProfileLoading = true;
  bool _isAvatarUploading = false;
  bool _isLoggingOut = false;
  String? _lastRideEventKey;
  DateTime? _lastRideEventAt;

  @override
  void initState() {
    super.initState();
    _observationWheelController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1800),
    );
    WidgetsBinding.instance.addObserver(this);
    languageController.addListener(_onLanguageChanged);
    _loadStats();
    _refreshMonitorStatus();
    _refreshAccessibilityStatus();
    _listenToRides();
    _loadEntitlement();
    _loadProfile();
  }

  Future<void> _loadEntitlement() async {
    if (!_isEntitlementLoading && mounted) {
      setState(() => _isEntitlementLoading = true);
    }
    try {
      final entitlement = await EntitlementService.getMyAccessStatus();
      if (!mounted) return;
      setState(() {
        _userEntitlement = entitlement;
        _isEntitlementLoading = false;
      });
    } catch (_) {
      if (!mounted) return;
      setState(() => _isEntitlementLoading = false);
    }
  }

  Future<void> _loadProfile() async {
    if (mounted) setState(() => _isProfileLoading = true);
    try {
      final profile = await ProfileService.getMyProfile();
      if (!mounted) return;
      setState(() {
        _userProfile = profile;
        _isProfileLoading = false;
      });
    } catch (_) {
      if (!mounted) return;
      setState(() {
        _userProfile = ProfileService.cachedProfile;
        _isProfileLoading = false;
      });
    }
  }

  Future<void> _refreshAccountData() async {
    ProfileService.clearCache();
    await Future.wait([_loadProfile(), _loadEntitlement()]);
  }

  Future<ImageSource?> _chooseAvatarSource() {
    final ar = languageController.isArabic;
    return showModalBottomSheet<ImageSource>(
      context: context,
      showDragHandle: true,
      builder: (context) => SafeArea(
        child: Wrap(
          children: [
            ListTile(
              leading: const Icon(Icons.photo_library_rounded),
              title: Text(ar ? 'اختيار من المعرض' : 'Choose from gallery'),
              onTap: () => Navigator.pop(context, ImageSource.gallery),
            ),
            ListTile(
              leading: const Icon(Icons.photo_camera_rounded),
              title: Text(ar ? 'التقاط صورة' : 'Take a photo'),
              onTap: () => Navigator.pop(context, ImageSource.camera),
            ),
            ListTile(
              leading: const Icon(Icons.close_rounded),
              title: Text(ar ? 'إلغاء' : 'Cancel'),
              onTap: () => Navigator.pop(context),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _pickAndUploadAvatar() async {
    if (_isAvatarUploading || _isProfileLoading) return;
    final source = await _chooseAvatarSource();
    if (source == null || !mounted) return;
    final selected = await ImagePicker().pickImage(
      source: source,
      imageQuality: 82,
      maxWidth: 1024,
      maxHeight: 1024,
    );
    if (selected == null || !mounted) return;
    setState(() => _isAvatarUploading = true);
    try {
      final profile = await ProfileService.uploadMyAvatar(image: selected);
      if (!mounted) return;
      setState(() => _userProfile = profile);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'تم تحديث صورة الحساب.'
              : 'Profile picture updated.'),
        ),
      );
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'تعذر تحديث صورة الحساب.'
              : 'Unable to update profile picture.'),
        ),
      );
    } finally {
      if (mounted) setState(() => _isAvatarUploading = false);
    }
  }

  Future<void> _logout() async {
    if (_isLoggingOut) return;
    setState(() => _isLoggingOut = true);
    try {
      await AuthService.signOut();
      EntitlementService.clearCache();
      ProfileService.clearCache();
      if (!mounted) return;
      Navigator.of(context).pushAndRemoveUntil(
        MaterialPageRoute<void>(builder: (_) => const LoginScreen()),
        (_) => false,
      );
    } catch (_) {
      if (!mounted) return;
      setState(() => _isLoggingOut = false);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'تعذر تسجيل الخروج. حاول مرة أخرى.'
              : 'Unable to log out. Please try again.'),
        ),
      );
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshMonitorStatus();
      _refreshAccessibilityStatus();
    }
  }

  Future<void> _refreshAccessibilityStatus() async {
    try {
      final enabled =
          await _monitorChannel.invokeMethod<bool>('isAccessibilityEnabled') ??
              false;
      if (mounted) setState(() => _accessibilityEnabled = enabled);
    } catch (_) {
      if (mounted) setState(() => _accessibilityEnabled = false);
    }
  }

  Future<void> _refreshMonitorStatus() async {
    try {
      final running =
          await _monitorChannel.invokeMethod<bool>('getMonitorStatus') ?? false;
      _updateMonitoring(running);
    } catch (_) {
      _updateMonitoring(false);
    }
  }

  void _updateMonitoring(bool running) {
    if (!mounted) return;
    setState(() => _monitoring = running);
    if (running) {
      if (!_observationWheelController.isAnimating) {
        _observationWheelController.repeat();
      }
    } else {
      _observationWheelController.stop();
    }
  }

  void _onLanguageChanged() {
    if (mounted) setState(() {});
  }

  Future<void> _loadStats() async {
    final rides = await _history.load();

    if (!mounted) return;

    setState(() {
      _lastRide = rides.isEmpty ? null : rides.first;
      _good = rides.where((r) => r.isGood).length;
      _bad = rides.where((r) => !r.isGood).length;
    });
  }

  Future<void> _refreshDashboard() async {
    await Future.wait([
      _loadStats(),
      _refreshMonitorStatus(),
      _refreshAccessibilityStatus(),
    ]);
  }

  void _listenToRides() {
    _sub?.cancel();

    try {
      _sub = _rideEvents.receiveBroadcastStream().listen(
        (event) {
          try {
            final dynamic decoded = event is String ? jsonDecode(event) : event;

            if (decoded is! Map) return;

            final payload = Map<String, dynamic>.from(decoded);
            if (!DashboardScreen.shouldPersistRideEvent(payload)) {
              return;
            }

            final fare = (payload['fare'] as num?)?.toDouble();
            final pickup = (payload['pickup'] as num?)?.toDouble();
            final trip = (payload['trip'] as num?)?.toDouble();
            final rate = (payload['rate'] as num?)?.toDouble();
            final isGood = payload['isGood'] as bool?;
            final pickupMinutes = (payload['pickupMinutes'] as num?)?.toInt();
            final tripMinutes = (payload['tripMinutes'] as num?)?.toInt();

            if (fare == null || pickup == null || trip == null) return;

            final eventKey = '$fare-$pickup-$trip';
            final now = DateTime.now();
            if (_lastRideEventKey == eventKey &&
                _lastRideEventAt != null &&
                now.difference(_lastRideEventAt!) <
                    const Duration(seconds: 10)) {
              return;
            }

            _lastRideEventKey = eventKey;
            _lastRideEventAt = now;
            _saveRide(
              fare,
              pickup,
              trip,
              detectedRate: rate,
              detectedIsGood: isGood,
              pickupMinutes: pickupMinutes,
              tripMinutes: tripMinutes,
              isExplicitDecision: payload['isExplicitDecision'] as bool?,
            );
          } catch (_) {}
        },
        onError: (_) {},
        cancelOnError: false,
      );
    } catch (_) {}
  }

  Future<void> _startMonitor() async {
    if (_monitorBusy) return;
    setState(() => _monitorBusy = true);

    try {
      final started =
          await _monitorChannel.invokeMethod<bool>('startMonitor') ?? false;
      if (!mounted) return;
      _updateMonitoring(started);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            started
                ? (languageController.isArabic
                    ? 'تم تشغيل مراقبة OCR'
                    : 'OCR Monitor Started')
                : (languageController.isArabic
                    ? 'تم إلغاء إذن تسجيل الشاشة'
                    : 'Screen capture permission was cancelled'),
          ),
        ),
      );
    } on MissingPluginException {
      if (!mounted) return;
      _updateMonitoring(false);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'تعذر الاتصال بخدمة OCR'
              : 'Native OCR channel not found'),
        ),
      );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'فشل تشغيل OCR: $e'
              : 'Start OCR failed: $e'),
        ),
      );
    } finally {
      if (mounted) setState(() => _monitorBusy = false);
    }
  }

  Future<void> _stopMonitor() async {
    if (_monitorBusy) return;
    setState(() => _monitorBusy = true);

    try {
      final stopped =
          await _monitorChannel.invokeMethod<bool>('stopMonitor') ?? false;
      if (!mounted) return;
      if (stopped) _updateMonitoring(false);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            stopped
                ? (languageController.isArabic
                    ? 'تم إيقاف مراقبة OCR'
                    : 'OCR Monitor Stopped')
                : (languageController.isArabic
                    ? 'تعذر إيقاف مراقبة OCR'
                    : 'Could not stop OCR Monitor'),
          ),
        ),
      );
    } on MissingPluginException {
      if (!mounted) return;
      _updateMonitoring(false);
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'تعذر الاتصال بخدمة OCR'
              : 'Native OCR channel not found'),
        ),
      );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'فشل إيقاف OCR: $e'
              : 'Stop OCR failed: $e'),
        ),
      );
    } finally {
      if (mounted) setState(() => _monitorBusy = false);
    }
  }

  Future<void> _openUber() async {
    try {
      final opened =
          await _monitorChannel.invokeMethod<bool>('openUberDriver') ?? false;
      if (!opened) throw StateError('Uber Driver is not installed');
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(languageController.isArabic
              ? 'تعذر فتح تطبيق Uber Driver'
              : 'Could not open Uber Driver'),
        ),
      );
    }
  }

  Future<void> _openAccessibility() async {
    try {
      const intent =
          AndroidIntent(action: 'android.settings.ACCESSIBILITY_SETTINGS');
      await intent.launch();
    } catch (_) {}
  }

  Future<void> _openOverlaySettings() async {
    try {
      const intent = AndroidIntent(
        action: 'android.settings.action.MANAGE_OVERLAY_PERMISSION',
      );
      await intent.launch();
    } catch (_) {}
  }

  Future<void> _saveRide(
    double fare,
    double pickup,
    double trip, {
    double? detectedRate,
    bool? detectedIsGood,
    int? pickupMinutes,
    int? tripMinutes,
    bool? isExplicitDecision,
  }) async {
    final total = pickup + trip;

    if (fare <= 0 || total <= 0) return;

    final rate = detectedRate ?? fare / total;
    final analyzerSettings = await AnalyzerSettings.load();
    final snapshotAnalyzerSettings = analyzerSettings.isConfigured;

    final ride = Ride(
      fare: fare,
      pickupKm: pickup,
      tripKm: trip,
      rate: rate,
      isGood: detectedIsGood ?? (rate >= 8.0 && pickup <= 5.0),
      createdAt: DateTime.now(),
      pickupMinutes: pickupMinutes,
      tripMinutes: tripMinutes,
      fuelPricePerLiter:
          snapshotAnalyzerSettings ? analyzerSettings.fuelPricePerLiter : null,
      fuelConsumptionPer100Km: snapshotAnalyzerSettings
          ? analyzerSettings.fuelConsumptionPer100Km
          : null,
      maintenanceCostPerKm: snapshotAnalyzerSettings
          ? analyzerSettings.maintenanceCostPerKm
          : null,
      isExplicitDecision: isExplicitDecision,
    );

    await _history.add(ride);

    if (!mounted) return;

    setState(() {
      _lastRide = ride;

      if (ride.isGood) {
        _good++;
      } else {
        _bad++;
      }
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    languageController.removeListener(_onLanguageChanged);
    _sub?.cancel();
    _observationWheelController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final last = _lastRide;
    final ar = languageController.isArabic;

    return Scaffold(
      drawer: AccountDrawer(
        profile: _userProfile,
        isProfileLoading: _isProfileLoading,
        isAvatarUploading: _isAvatarUploading,
        onPickAvatar: _pickAndUploadAvatar,
        entitlement: _userEntitlement,
        isLoading: _isEntitlementLoading,
        onRefresh: _refreshAccountData,
        onLogout: _logout,
      ),
      appBar: AppBar(
        title: const Text(
          'TripValue',
          style: TextStyle(fontWeight: FontWeight.w900),
        ),
        actions: [
          IconButton(
            onPressed: () => Navigator.pushNamed(context, '/history')
                .then((_) => _loadStats()),
            icon: const Icon(Icons.history_rounded),
          ),
          IconButton(
            onPressed: () => Navigator.pushNamed(context, '/settings'),
            icon: const Icon(Icons.settings_rounded),
          ),
        ],
      ),
      body: RefreshIndicator(
        onRefresh: _refreshDashboard,
        child: ListView(
          physics: const AlwaysScrollableScrollPhysics(),
          padding: const EdgeInsets.all(18),
          children: [
            TvCard(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Row(
                    children: [
                      AnimatedContainer(
                        duration: const Duration(milliseconds: 250),
                        width: 50,
                        height: 50,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          boxShadow: _monitoring
                              ? const [
                                  BoxShadow(
                                    color: Color(0x6600CDB3),
                                    blurRadius: 14,
                                    spreadRadius: 1,
                                  ),
                                ]
                              : null,
                        ),
                        child: RotationTransition(
                          turns: _observationWheelController,
                          child: ClipOval(
                            child: Image.asset(
                              'assets/images/tripvalue_steering.png',
                              fit: BoxFit.cover,
                            ),
                          ),
                        ),
                      ),
                      const SizedBox(width: 14),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              _monitoring
                                  ? (ar
                                      ? 'المراقبة تعمل'
                                      : 'Observation Running')
                                  : (ar
                                      ? 'ابدأ المراقبة'
                                      : 'Start Observation'),
                              style: const TextStyle(
                                fontSize: 18,
                                fontWeight: FontWeight.w900,
                              ),
                            ),
                            const SizedBox(height: 4),
                            Text(
                              ar
                                  ? 'فعّل إمكانية الوصول ثم افتح Uber Driver'
                                  : 'Keep Accessibility ON, then open Uber Driver',
                              style: const TextStyle(color: Color(0xFF91A4B7)),
                            ),
                          ],
                        ),
                      ),
                      IconButton(
                        tooltip: _monitoring
                            ? (ar ? 'إيقاف' : 'Stop')
                            : (ar ? 'بدء' : 'Start'),
                        onPressed: _monitorBusy
                            ? null
                            : (_monitoring ? _stopMonitor : _startMonitor),
                        icon: _monitorBusy
                            ? const SizedBox.square(
                                dimension: 26,
                                child:
                                    CircularProgressIndicator(strokeWidth: 3),
                              )
                            : Icon(
                                _monitoring
                                    ? Icons.stop_circle_rounded
                                    : Icons.play_circle_fill_rounded,
                                color: _monitoring
                                    ? Colors.redAccent
                                    : Colors.greenAccent,
                                size: 34,
                              ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 16),
                  Row(
                    children: [
                      Expanded(
                        child: FilledButton.icon(
                          onPressed: _monitorBusy || _monitoring
                              ? null
                              : _startMonitor,
                          icon: const Icon(Icons.play_arrow_rounded),
                          label: Text(ar ? 'بدء' : 'Start'),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: _monitorBusy || !_monitoring
                              ? null
                              : _stopMonitor,
                          icon: const Icon(Icons.stop_rounded),
                          label: Text(ar ? 'إيقاف' : 'Stop'),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  FilledButton.tonalIcon(
                    onPressed: _openUber,
                    icon: const Icon(Icons.local_taxi_rounded),
                    label: Text(ar ? 'فتح Uber Driver' : 'Open Uber Driver'),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 16),
            if (last == null)
              TvCard(
                child: Text(
                  ar
                      ? 'لا توجد رحلات بعد. افتح Uber وانتظر كارت رحلة.'
                      : 'No rides yet. Open Uber and wait for a ride card.',
                  style: const TextStyle(color: Color(0xFF91A4B7)),
                ),
              )
            else
              _LastRideCard(ride: last),
            const SizedBox(height: 16),
            Row(
              children: [
                Expanded(
                  child: StatTile(
                    label: ar ? 'جيدة' : 'Good',
                    value: '$_good',
                    icon: Icons.thumb_up_rounded,
                    color: Colors.greenAccent,
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: StatTile(
                    label: ar ? 'ضعيفة' : 'Bad',
                    value: '$_bad',
                    icon: Icons.thumb_down_rounded,
                    color: Colors.redAccent,
                  ),
                ),
              ],
            ),
            const SizedBox(height: 16),
            TvCard(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    ar ? 'الأذونات' : 'Permissions',
                    style: const TextStyle(
                        fontSize: 18, fontWeight: FontWeight.w900),
                  ),
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: _openAccessibility,
                          icon: Icon(
                            _accessibilityEnabled
                                ? Icons.check_circle_rounded
                                : Icons.warning_amber_rounded,
                            color: _accessibilityEnabled
                                ? Colors.greenAccent
                                : Colors.orangeAccent,
                          ),
                          label: Text(
                            ar
                                ? 'إمكانية الوصول: ${_accessibilityEnabled ? 'مفعلة' : 'متوقفة'}'
                                : 'Accessibility: ${_accessibilityEnabled ? 'ON' : 'OFF'}',
                          ),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: _openOverlaySettings,
                          icon: const Icon(Icons.layers_rounded),
                          label: Text(ar ? 'الظهور فوق التطبيقات' : 'Overlay'),
                        ),
                      ),
                    ],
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

class _LastRideCard extends StatelessWidget {
  final Ride ride;

  const _LastRideCard({required this.ride});

  @override
  Widget build(BuildContext context) {
    final excellent = ride.isGood && ride.effectiveRate >= 10.0;
    final color = excellent
        ? const Color(0xFF43E6A8)
        : ride.isGood
            ? const Color(0xFFB6F36B)
            : Colors.redAccent;
    final ar = languageController.isArabic;

    return TvCard(
      padding: const EdgeInsets.all(22),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  ar ? 'آخر رحلة' : 'Last Ride',
                  style: const TextStyle(color: Color(0xFF91A4B7)),
                ),
              ),
              Text(
                excellent
                    ? (ar ? 'ممتازة' : 'EXCELLENT')
                    : ride.isGood
                        ? (ar ? 'جيدة' : 'GOOD')
                        : (ar ? 'ضعيفة' : 'POOR'),
                style: TextStyle(color: color, fontWeight: FontWeight.w900),
              ),
            ],
          ),
          const SizedBox(height: 14),
          Text(
            ar
                ? '${ride.effectiveRate.toStringAsFixed(2)} ج.م/كم'
                : '${ride.effectiveRate.toStringAsFixed(2)} EGP/km',
            style: TextStyle(
              fontSize: 34,
              fontWeight: FontWeight.w900,
              color: color,
            ),
          ),
          const SizedBox(height: 8),
          Text(
            ar
                ? '${ride.effectiveFare.toStringAsFixed(2)} ج.م${ride.finalFare != null ? ' (نهائي)' : ''} • الاستلام ${ride.pickupKm.toStringAsFixed(1)} كم • الرحلة ${ride.tripKm.toStringAsFixed(1)} كم'
                : '${ride.effectiveFare.toStringAsFixed(2)} EGP${ride.finalFare != null ? ' (final)' : ''} • Pickup ${ride.pickupKm.toStringAsFixed(1)} km • Trip ${ride.tripKm.toStringAsFixed(1)} km',
            style: const TextStyle(color: Color(0xFFB8C7D6)),
          ),
        ],
      ),
    );
  }
}
