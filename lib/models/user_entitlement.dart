class UserEntitlement {
  const UserEntitlement({
    required this.hasAccess,
    required this.status,
    required this.source,
    required this.isEnabled,
    required this.isLifetime,
    this.startsAt,
    this.expiresAt,
    this.activatedAt,
    this.remainingDays,
    this.planCode,
    this.planNameAr,
    this.planNameEn,
    this.billingPeriod,
  });

  final bool hasAccess;
  final String status;
  final String source;
  final bool isEnabled;
  final bool isLifetime;
  final DateTime? startsAt;
  final DateTime? expiresAt;
  final DateTime? activatedAt;
  final int? remainingDays;
  final String? planCode;
  final String? planNameAr;
  final String? planNameEn;
  final String? billingPeriod;

  factory UserEntitlement.fromJson(Map<String, dynamic> json) {
    return UserEntitlement(
      hasAccess: _toBool(json['has_access']),
      status: json['status']?.toString().toLowerCase() ?? 'inactive',
      source: json['source']?.toString() ?? '',
      isEnabled: _toBool(json['is_enabled']),
      isLifetime: _toBool(json['is_lifetime']),
      startsAt: _toDate(json['starts_at']),
      expiresAt: _toDate(json['expires_at']),
      activatedAt: _toDate(json['activated_at']),
      remainingDays: _toInt(json['remaining_days']),
      planCode: json['plan_code']?.toString(),
      planNameAr: json['plan_name_ar']?.toString(),
      planNameEn: json['plan_name_en']?.toString(),
      billingPeriod: json['billing_period']?.toString().toLowerCase(),
    );
  }

  bool get isTrial => status == 'trial' || billingPeriod == 'trial';

  bool get isExpired {
    if (status == 'expired') return true;
    final expiry = expiresAt;
    return expiry != null && expiry.isBefore(DateTime.now());
  }

  String get displayPlanNameEn {
    if (planNameEn?.trim().isNotEmpty ?? false) return planNameEn!.trim();
    if (isLifetime) return 'Lifetime License';
    if (isTrial) return '14-Day Free Trial';
    if (billingPeriod == 'monthly') return 'Monthly Subscription';
    if (billingPeriod == 'yearly') return 'Yearly Subscription';
    return 'TripValue Account';
  }

  String get displayPlanNameAr {
    if (planNameAr?.trim().isNotEmpty ?? false) return planNameAr!.trim();
    if (isLifetime) return 'ØªØ±Ø®ÙŠØµ Ø¯Ø§Ø¦Ù…';
    if (isTrial) return 'ØªØ¬Ø±Ø¨Ø© Ù…Ø¬Ø§Ù†ÙŠØ© Ù„Ù…Ø¯Ø© 14 ÙŠÙˆÙ…';
    if (billingPeriod == 'monthly') return 'Ø§Ø´ØªØ±Ø§Ùƒ Ø´Ù‡Ø±ÙŠ';
    if (billingPeriod == 'yearly') return 'Ø§Ø´ØªØ±Ø§Ùƒ Ø³Ù†ÙˆÙŠ';
    return 'Ø­Ø³Ø§Ø¨ TripValue';
  }

  static bool _toBool(dynamic value) {
    if (value is bool) return value;
    if (value is num) return value != 0;
    return value?.toString().toLowerCase() == 'true';
  }

  static int? _toInt(dynamic value) {
    if (value is int) return value;
    if (value is num) return value.toInt();
    return int.tryParse(value?.toString() ?? '');
  }

  static DateTime? _toDate(dynamic value) {
    return DateTime.tryParse(value?.toString() ?? '');
  }
}
