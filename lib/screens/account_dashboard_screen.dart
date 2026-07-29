import 'package:flutter/material.dart';

import '../core/language_controller.dart';
import '../models/user_entitlement.dart';
import '../models/user_profile.dart';
import '../services/entitlement_service.dart';
import '../services/profile_service.dart';

class AccountDashboardScreen extends StatefulWidget {
  const AccountDashboardScreen({
    this.profileLoader,
    this.entitlementLoader,
    super.key,
  });

  final Future<UserProfile> Function()? profileLoader;
  final Future<UserEntitlement> Function()? entitlementLoader;

  @override
  State<AccountDashboardScreen> createState() => _AccountDashboardScreenState();
}

class _AccountDashboardScreenState extends State<AccountDashboardScreen> {
  UserProfile? _profile;
  UserEntitlement? _entitlement;
  bool _loading = true;
  Object? _error;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load({bool clearCache = false}) async {
    if (mounted) {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    if (clearCache) {
      ProfileService.clearCache();
      EntitlementService.clearCache();
    }
    try {
      final results = await Future.wait<Object>([
        (widget.profileLoader ?? ProfileService.getMyProfile)(),
        (widget.entitlementLoader ?? EntitlementService.getMyAccessStatus)(),
      ]);
      if (!mounted) return;
      setState(() {
        _profile = results[0] as UserProfile;
        _entitlement = results[1] as UserEntitlement;
        _loading = false;
      });
    } catch (error) {
      if (!mounted) return;
      setState(() {
        _profile = ProfileService.cachedProfile;
        _entitlement = EntitlementService.cachedEntitlement;
        _error = error;
        _loading = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: languageController,
      builder: (context, _) {
        final ar = languageController.isArabic;
        return Scaffold(
          appBar: AppBar(
            title: Text(ar ? 'لوحة الحساب' : 'Dashboard'),
            actions: [
              IconButton(
                tooltip: ar ? 'تحديث' : 'Refresh',
                onPressed: _loading ? null : () => _load(clearCache: true),
                icon: const Icon(Icons.refresh_rounded),
              ),
            ],
          ),
          body: RefreshIndicator(
            onRefresh: () => _load(clearCache: true),
            child: _body(ar),
          ),
        );
      },
    );
  }

  Widget _body(bool ar) {
    if (_loading && _profile == null && _entitlement == null) {
      return ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        children: const [
          SizedBox(height: 220),
          Center(child: CircularProgressIndicator()),
        ],
      );
    }
    if (_error != null && _profile == null && _entitlement == null) {
      return ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        padding: const EdgeInsets.all(24),
        children: [
          const SizedBox(height: 120),
          const Icon(Icons.cloud_off_rounded, size: 58),
          const SizedBox(height: 18),
          Text(
            ar
                ? 'تعذر تحميل بيانات الحساب والاشتراك.'
                : 'Unable to load account and subscription data.',
            textAlign: TextAlign.center,
            style: Theme.of(context).textTheme.titleLarge,
          ),
          const SizedBox(height: 18),
          Center(
            child: FilledButton.icon(
              onPressed: () => _load(clearCache: true),
              icon: const Icon(Icons.refresh_rounded),
              label: Text(ar ? 'إعادة المحاولة' : 'Retry'),
            ),
          ),
        ],
      );
    }

    return ListView(
      physics: const AlwaysScrollableScrollPhysics(),
      padding: const EdgeInsets.all(18),
      children: [
        if (_loading) const LinearProgressIndicator(minHeight: 3),
        _ProfileCard(profile: _profile, isArabic: ar),
const SizedBox(height: 14),

if (_profile?.isAdmin == true) ...[
  FilledButton.icon(
    onPressed: () {
      // هنحط هنا فتح صفحة الأدمن
    },
    icon: const Icon(Icons.admin_panel_settings_rounded),
    label: Text(ar ? 'لوحة الإدارة' : 'Admin Panel'),
  ),
  const SizedBox(height: 14),
],

_SubscriptionCard(entitlement: _entitlement, isArabic: ar),
const SizedBox(height: 14),

FilledButton.icon(
          onPressed: _loading ? null : () => _load(clearCache: true),
          icon: const Icon(Icons.refresh_rounded),
          label: Text(ar ? 'تحديث بيانات الحساب' : 'Refresh account data'),
        ),
      ],
    );
  }
}

class _ProfileCard extends StatelessWidget {
  const _ProfileCard({required this.profile, required this.isArabic});

  final UserProfile? profile;
  final bool isArabic;

  @override
  Widget build(BuildContext context) {
    final value = profile;
    final name = value?.displayName.trim();
    final safeName = name == null || name.isEmpty
        ? (isArabic ? 'مستخدم TripValue' : 'TripValue User')
        : name;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(18),
        child: Column(
          children: [
            CircleAvatar(
              radius: 42,
              backgroundColor: Theme.of(context).colorScheme.primaryContainer,
              child: ClipOval(
                child: SizedBox.square(
                  dimension: 84,
                  child: value?.avatarUrl?.isNotEmpty == true
                      ? Image.network(
                          value!.avatarUrl!,
                          fit: BoxFit.cover,
                          errorBuilder: (_, __, ___) =>
                              const Icon(Icons.person_rounded, size: 46),
                        )
                      : const Icon(Icons.person_rounded, size: 46),
                ),
              ),
            ),
            const SizedBox(height: 12),
            Text(
              safeName,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
              textAlign: TextAlign.center,
              style: const TextStyle(fontSize: 21, fontWeight: FontWeight.w900),
            ),
            if (value?.formattedUsername != null) ...[
              const SizedBox(height: 4),
              Text(
                value!.formattedUsername!,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                textAlign: TextAlign.center,
                style: TextStyle(
                  fontSize: 15,
                  fontWeight: FontWeight.w600,
                  color: Theme.of(context).colorScheme.onSurfaceVariant,
                ),
              ),
            ],
            if (value?.email?.isNotEmpty == true) ...[
              const SizedBox(height: 8),
              _InfoRow(icon: Icons.email_rounded, value: value!.email!),
            ],
            if (value?.phone?.isNotEmpty == true) ...[
              const SizedBox(height: 8),
              _InfoRow(icon: Icons.phone_rounded, value: value!.phone!),
            ],
          ],
        ),
      ),
    );
  }
}

class _SubscriptionCard extends StatelessWidget {
  const _SubscriptionCard({
    required this.entitlement,
    required this.isArabic,
  });

  final UserEntitlement? entitlement;
  final bool isArabic;

  @override
  Widget build(BuildContext context) {
    final value = entitlement;
    if (value == null) {
      return Card(
        child: Padding(
          padding: const EdgeInsets.all(18),
          child: Text(isArabic
              ? 'بيانات الاشتراك غير متاحة.'
              : 'Subscription data is unavailable.'),
        ),
      );
    }

    final scheme = Theme.of(context).colorScheme;
    final status = _status(value, scheme);
    final plan = _planName(value);
    final days = _remainingDays(value);
    final expiringSoon = !value.isLifetime && days != null && days <= 7;

    return Card(
      child: Padding(
        padding: const EdgeInsets.all(18),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Expanded(
                  child: Text(
                    plan,
                    style: const TextStyle(
                      fontSize: 19,
                      fontWeight: FontWeight.w900,
                    ),
                  ),
                ),
                if (value.isLifetime)
                  Icon(Icons.all_inclusive_rounded,
                      size: 34, color: scheme.primary),
              ],
            ),
            const SizedBox(height: 12),
            _StatusBanner(
              label: isArabic ? status.arabic : status.english,
              icon: status.icon,
              color: status.color,
            ),
            const SizedBox(height: 14),
            _LabeledValue(
              label: isArabic ? 'مصدر التفعيل' : 'Access source',
              value: value.source.trim().isEmpty ? '—' : value.source,
            ),
            const SizedBox(height: 10),
            _BooleanRow(
              label: isArabic ? 'الحساب مفعّل' : 'Account enabled',
              enabled: value.isEnabled,
            ),
            const SizedBox(height: 10),
            _BooleanRow(
              label: isArabic ? 'صلاحية الدخول' : 'Has access',
              enabled: value.hasAccess,
            ),
            if (value.startsAt != null) ...[
              const SizedBox(height: 10),
              _LabeledValue(
                label: isArabic ? 'بداية الاشتراك' : 'Starts at',
                value: _formatDate(value.startsAt!),
              ),
            ],
            if (value.activatedAt != null) ...[
              const SizedBox(height: 10),
              _LabeledValue(
                label: isArabic ? 'تاريخ التفعيل' : 'Activated at',
                value: _formatDate(value.activatedAt!),
              ),
            ],
            if (value.isLifetime) ...[
              const SizedBox(height: 18),
              Row(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Icon(Icons.all_inclusive_rounded,
                      size: 40, color: scheme.primary),
                  const SizedBox(width: 10),
                  Text(
                    isArabic ? 'تفعيل دائم' : 'Lifetime Access',
                    style: const TextStyle(
                      fontSize: 18,
                      fontWeight: FontWeight.w900,
                    ),
                  ),
                ],
              ),
            ] else ...[
              if (value.expiresAt != null) ...[
                const SizedBox(height: 10),
                _LabeledValue(
                  label: isArabic ? 'تاريخ الانتهاء' : 'Expires at',
                  value: _formatDate(value.expiresAt!),
                ),
              ],
              if (days != null) ...[
                const SizedBox(height: 10),
                _LabeledValue(
                  label: isArabic ? 'الأيام المتبقية' : 'Days remaining',
                  value: '$days',
                  valueColor: expiringSoon ? scheme.tertiary : scheme.primary,
                ),
              ],
              if (value.expiresAt != null) ...[
                const SizedBox(height: 12),
                LinearProgressIndicator(
                  value: _progress(value),
                  minHeight: 9,
                  borderRadius: BorderRadius.circular(20),
                  color: expiringSoon ? scheme.tertiary : scheme.primary,
                ),
              ],
              if (expiringSoon) ...[
                const SizedBox(height: 12),
                Container(
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: scheme.tertiaryContainer,
                    borderRadius: BorderRadius.circular(14),
                  ),
                  child: Row(
                    children: [
                      Icon(Icons.warning_amber_rounded,
                          color: scheme.onTertiaryContainer),
                      const SizedBox(width: 9),
                      Expanded(
                        child: Text(
                          isArabic
                              ? 'اشتراكك على وشك الانتهاء'
                              : 'Your subscription expires soon',
                          style: TextStyle(
                            color: scheme.onTertiaryContainer,
                            fontWeight: FontWeight.w800,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
              ],
            ],
          ],
        ),
      ),
    );
  }

  int? _remainingDays(UserEntitlement value) {
    if (value.isLifetime) return null;
    if (value.remainingDays != null) {
      return value.remainingDays!.clamp(0, 100000).toInt();
    }
    final expiry = value.expiresAt;
    if (expiry == null) return null;
    final hours = expiry.difference(DateTime.now()).inHours;
    return (hours <= 0 ? 0 : (hours / 24).ceil()).clamp(0, 100000).toInt();
  }

  String _planName(UserEntitlement value) {
    if (!isArabic) return value.displayPlanNameEn;
    final suppliedName = value.planNameAr?.trim();
    if (suppliedName != null && suppliedName.isNotEmpty) return suppliedName;
    if (value.isLifetime) return 'ترخيص دائم';
    if (value.isTrial) return 'فترة تجريبية';
    if (value.billingPeriod == 'monthly') return 'اشتراك شهري';
    if (value.billingPeriod == 'yearly') return 'اشتراك سنوي';
    return 'حساب TripValue';
  }

  double _progress(UserEntitlement value) {
    final start = value.startsAt ?? value.activatedAt;
    final expiry = value.expiresAt;
    if (start == null || expiry == null) return 0.0;
    final total = expiry.difference(start).inMilliseconds;
    if (total <= 0) return 0.0;
    final elapsed = DateTime.now().difference(start).inMilliseconds;
    return (elapsed / total).clamp(0.0, 1.0).toDouble();
  }

  _StatusView _status(UserEntitlement value, ColorScheme scheme) {
    if (!value.isEnabled) {
      return _StatusView(
          'الحساب موقوف', 'Disabled', Icons.block_rounded, scheme.error);
    }
    switch (value.isExpired ? 'expired' : value.status.toLowerCase()) {
      case 'active':
        return _StatusView(
            'الحساب نشط', 'Active', Icons.verified_rounded, scheme.primary);
      case 'trial':
        return _StatusView('فترة تجريبية', 'Trial', Icons.hourglass_top_rounded,
            scheme.secondary);
      case 'expired':
        return _StatusView('الاشتراك منتهي', 'Expired',
            Icons.event_busy_rounded, scheme.error);
      case 'inactive':
        return _StatusView('الحساب غير نشط', 'Inactive',
            Icons.info_outline_rounded, scheme.outline);
      case 'suspended':
        return _StatusView('الحساب موقوف مؤقتًا', 'Suspended',
            Icons.pause_circle_rounded, scheme.tertiary);
      case 'revoked':
        return _StatusView(
            'تم إلغاء التفعيل', 'Revoked', Icons.gpp_bad_rounded, scheme.error);
      default:
        return _StatusView('حالة غير معروفة', 'Unknown',
            Icons.help_outline_rounded, scheme.outline);
    }
  }

  String _formatDate(DateTime value) {
    final local = value.toLocal();
    final day = local.day.toString().padLeft(2, '0');
    final month = local.month.toString().padLeft(2, '0');
    return '$day/$month/${local.year}';
  }
}

class _InfoRow extends StatelessWidget {
  const _InfoRow({required this.icon, required this.value});

  final IconData icon;
  final String value;

  @override
  Widget build(BuildContext context) => Row(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          Icon(icon, size: 18, color: Theme.of(context).colorScheme.primary),
          const SizedBox(width: 7),
          Flexible(child: Text(value, overflow: TextOverflow.ellipsis)),
        ],
      );
}

class _LabeledValue extends StatelessWidget {
  const _LabeledValue({
    required this.label,
    required this.value,
    this.valueColor,
  });

  final String label;
  final String value;
  final Color? valueColor;

  @override
  Widget build(BuildContext context) => Row(
        children: [
          Expanded(child: Text(label)),
          const SizedBox(width: 12),
          Flexible(
            child: Text(
              value,
              textAlign: TextAlign.end,
              style: TextStyle(
                color: valueColor,
                fontWeight: FontWeight.w800,
              ),
            ),
          ),
        ],
      );
}

class _BooleanRow extends StatelessWidget {
  const _BooleanRow({required this.label, required this.enabled});

  final String label;
  final bool enabled;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Row(
      children: [
        Expanded(child: Text(label)),
        Icon(
          enabled ? Icons.check_circle_rounded : Icons.cancel_rounded,
          color: enabled ? scheme.primary : scheme.error,
        ),
        const SizedBox(width: 6),
        Text(
          enabled ? 'ON' : 'OFF',
          style: TextStyle(
            color: enabled ? scheme.primary : scheme.error,
            fontWeight: FontWeight.w900,
          ),
        ),
      ],
    );
  }
}

class _StatusBanner extends StatelessWidget {
  const _StatusBanner({
    required this.label,
    required this.icon,
    required this.color,
  });

  final String label;
  final IconData icon;
  final Color color;

  @override
  Widget build(BuildContext context) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        decoration: BoxDecoration(
          color: color.withValues(alpha: 0.12),
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: color.withValues(alpha: 0.42)),
        ),
        child: Row(
          children: [
            Icon(icon, color: color),
            const SizedBox(width: 9),
            Expanded(
              child: Text(
                label,
                style: TextStyle(color: color, fontWeight: FontWeight.w900),
              ),
            ),
          ],
        ),
      );
}

class _StatusView {
  const _StatusView(this.arabic, this.english, this.icon, this.color);

  final String arabic;
  final String english;
  final IconData icon;
  final Color color;
}
