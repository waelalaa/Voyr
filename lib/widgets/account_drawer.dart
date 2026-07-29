import 'package:flutter/material.dart';
import 'package:intl/intl.dart';

import '../core/language_controller.dart';
import '../models/user_entitlement.dart';
import '../models/user_profile.dart';
import '../services/auth_service.dart';

class AccountDrawer extends StatefulWidget {
  const AccountDrawer({
    required this.entitlement,
    required this.isLoading,
    required this.onRefresh,
    required this.onLogout,
    required this.onPickAvatar,
    this.profile,
    this.isProfileLoading = false,
    this.isAvatarUploading = false,
    this.accountEmail,
    super.key,
  });

  final UserEntitlement? entitlement;
  final bool isLoading;
  final Future<void> Function() onRefresh;
  final Future<void> Function() onLogout;
  final Future<void> Function() onPickAvatar;
  final UserProfile? profile;
  final bool isProfileLoading;
  final bool isAvatarUploading;
  final String? accountEmail;

  @override
  State<AccountDrawer> createState() => _AccountDrawerState();
}

class _AccountDrawerState extends State<AccountDrawer> {
  bool _refreshing = false;
  bool _loggingOut = false;
  bool _avatarFailed = false;

  bool get _ar => languageController.isArabic;

  @override
  void didUpdateWidget(covariant AccountDrawer oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.profile?.avatarUrl != widget.profile?.avatarUrl) {
      _avatarFailed = false;
    }
  }

  String _statusLabel(String status) {
    const en = {
      'active': 'Active',
      'trial': 'Trial',
      'expired': 'Expired',
      'inactive': 'Inactive',
      'suspended': 'Suspended',
      'revoked': 'Revoked',
    };
    const ar = {
      'active': 'مفعّل',
      'trial': 'تجريبي',
      'expired': 'منتهي',
      'inactive': 'غير مفعّل',
      'suspended': 'موقوف',
      'revoked': 'ملغي',
    };
    return (_ar ? ar : en)[status] ?? (_ar ? 'غير معروف' : 'Unknown');
  }

  String _formatDate(DateTime value) => DateFormat(
        _ar ? 'dd/MM/yyyy' : 'dd MMM yyyy',
      ).format(value.toLocal());

  Future<void> _refresh() async {
    if (_refreshing || widget.isLoading || widget.isProfileLoading) return;
    setState(() => _refreshing = true);
    try {
      await widget.onRefresh();
    } finally {
      if (mounted) setState(() => _refreshing = false);
    }
  }

  Future<void> _confirmLogout() async {
    if (_loggingOut) return;
    final confirmed = await showDialog<bool>(
          context: context,
          builder: (context) => AlertDialog(
            title: Text(_ar ? 'تسجيل الخروج' : 'Logout'),
            content: Text(_ar
                ? 'هل أنت متأكد أنك تريد تسجيل الخروج؟'
                : 'Are you sure you want to log out?'),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(context, false),
                child: Text(_ar ? 'إلغاء' : 'Cancel'),
              ),
              FilledButton(
                onPressed: () => Navigator.pop(context, true),
                child: Text(_ar ? 'تسجيل الخروج' : 'Logout'),
              ),
            ],
          ),
        ) ??
        false;
    if (!confirmed || !mounted) return;
    setState(() => _loggingOut = true);
    await widget.onLogout();
    if (mounted) setState(() => _loggingOut = false);
  }

  void _openRoute(String route) {
    Navigator.pop(context);
    Navigator.pushNamed(context, route);
  }

  String _displayName(String? email) {
    final name = widget.profile?.displayName.trim();
    if (name != null && name.isNotEmpty) return name;
    final value = email?.trim();
    if (value != null && value.isNotEmpty) {
      return UserProfile.emailDisplayName(value);
    }
    return _ar ? 'حساب غير معروف' : 'Unknown account';
  }

  String _initials(String name) {
    final words = name.trim().split(RegExp(r'\s+')).where((e) => e.isNotEmpty);
    if (words.isEmpty ||
        name == 'Unknown account' ||
        name == 'حساب غير معروف') {
      return '';
    }
    return words
        .take(2)
        .map((word) => word.characters.first)
        .join()
        .toUpperCase();
  }

  Widget _fallback(String name) {
    final initials = _initials(name);
    return initials.isEmpty
        ? const Icon(Icons.person_rounded, size: 30)
        : Text(initials,
            style: const TextStyle(fontSize: 18, fontWeight: FontWeight.w900));
  }

  Widget _avatar(String name) {
    final url = widget.profile?.avatarUrl;
    final busy = widget.isAvatarUploading || widget.isProfileLoading;
    return Semantics(
      button: true,
      label: _ar ? 'تغيير صورة الحساب' : 'Change profile picture',
      child: InkWell(
        key: const Key('account-avatar-button'),
        customBorder: const CircleBorder(),
        onTap: busy ? null : widget.onPickAvatar,
        child: Stack(
          clipBehavior: Clip.none,
          children: [
            CircleAvatar(
              radius: 31,
              backgroundColor: Theme.of(context).colorScheme.primaryContainer,
              child: ClipOval(
                child: SizedBox.square(
                  dimension: 62,
                  child: url != null && url.isNotEmpty && !_avatarFailed
                      ? Image.network(
                          url,
                          fit: BoxFit.cover,
                          errorBuilder: (_, __, ___) {
                            WidgetsBinding.instance.addPostFrameCallback((_) {
                              if (mounted && !_avatarFailed) {
                                setState(() => _avatarFailed = true);
                              }
                            });
                            return Center(child: _fallback(name));
                          },
                        )
                      : Center(child: _fallback(name)),
                ),
              ),
            ),
            if (busy)
              const Positioned.fill(
                child: Padding(
                  padding: EdgeInsets.all(7),
                  child: CircularProgressIndicator(strokeWidth: 3),
                ),
              )
            else
              Positioned(
                right: -3,
                bottom: -3,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    color: Theme.of(context).colorScheme.primary,
                    shape: BoxShape.circle,
                    border: Border.all(
                      color: Theme.of(context).colorScheme.surface,
                      width: 2,
                    ),
                  ),
                  child: const Padding(
                    padding: EdgeInsets.all(5),
                    child: Icon(Icons.camera_alt_rounded, size: 15),
                  ),
                ),
              ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    debugPrint(
  'ADMIN DEBUG => '
  'profile=${widget.profile != null}, '
  'email=${widget.profile?.email}, '
  'role=${widget.profile?.role}, '
  'isAdmin=${widget.profile?.isAdmin}',
);
    return AnimatedBuilder(
      animation: languageController,
      builder: (context, _) {
        final email = widget.accountEmail ??
            widget.profile?.email ??
            AuthService.currentUser?.email ??
            (_ar ? 'حساب غير معروف' : 'Unknown account');
        final name = _displayName(email);
        final username = widget.profile?.formattedUsername;
        final accountBusy =
            _refreshing || widget.isLoading || widget.isProfileLoading;
        return Drawer(
          child: SafeArea(
            child: ListView(
              padding: const EdgeInsets.symmetric(vertical: 12),
              children: [
                ListTile(
                  contentPadding: const EdgeInsets.symmetric(horizontal: 18),
                  leading: _avatar(name),
                  isThreeLine: username != null,
                  title: Text(
                    name,
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                      fontSize: 18,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  subtitle: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (username != null)
                        Text(
                          username,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: const TextStyle(
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                          ),
                        ),
                      Text(
                        email,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 12,
                          color: Theme.of(context).colorScheme.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ),
                ),
                Padding(
                  padding: const EdgeInsets.all(16),
                  child: Card(
                    child: Padding(
                      padding: const EdgeInsets.all(16),
                      child: widget.isLoading
                          ? const Center(child: CircularProgressIndicator())
                          : _EntitlementDetails(
                              entitlement: widget.entitlement,
                              isArabic: _ar,
                              statusLabel: _statusLabel,
                              formatDate: _formatDate,
                            ),
                    ),
                  ),
                ),
                ListTile(
                  leading: const Icon(Icons.home_rounded),
                  title: Text(_ar ? 'الرئيسية' : 'Home'),
                  onTap: () => Navigator.pop(context),
                ),
                ListTile(
                  leading: const Icon(Icons.dashboard_rounded),
                  title: Text(_ar ? 'لوحة الحساب' : 'Dashboard'),
                  onTap: () => _openRoute('/account-dashboard'),
                ),
                ListTile(
                  leading: const Icon(Icons.history_rounded),
                  title: Text(_ar ? 'السجل' : 'History'),
                  onTap: () => _openRoute('/history'),
                ),
                ListTile(
                  leading: const Icon(Icons.settings_rounded),
                  title: Text(_ar ? 'الإعدادات' : 'Settings'),
                  onTap: () => _openRoute('/settings'),
                ),
                ListTile(
                  leading: const Icon(Icons.monitor_heart_outlined),
                  title: Text(_ar ? 'التشخيص' : 'Diagnostics'),
                  onTap: () => _openRoute('/diagnostics'),
                ),
                // يظهر للأدمن فقط
              if (widget.profile?.isAdmin == true)
                ListTile(
                  leading: const Icon(Icons.admin_panel_settings_rounded),
                  title: Text(_ar ? 'لوحة الأدمن' : 'Admin Panel'),
                  onTap: () => _openRoute('/admin'),
                ),
                const Divider(),
                ListTile(
                  leading: accountBusy
                      ? const SizedBox.square(
                          dimension: 22,
                          child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.refresh_rounded),
                  title: Text(_ar ? 'تحديث الحساب' : 'Refresh account'),
                  onTap: accountBusy ? null : _refresh,
                ),
                ListTile(
                  leading: _loggingOut
                      ? const SizedBox.square(
                          dimension: 22,
                          child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.logout_rounded),
                  title: Text(_ar ? 'تسجيل الخروج' : 'Logout'),
                  onTap: _loggingOut ? null : _confirmLogout,
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}

class _EntitlementDetails extends StatelessWidget {
  const _EntitlementDetails({
    required this.entitlement,
    required this.isArabic,
    required this.statusLabel,
    required this.formatDate,
  });

  final UserEntitlement? entitlement;
  final bool isArabic;
  final String Function(String) statusLabel;
  final String Function(DateTime) formatDate;

  @override
  Widget build(BuildContext context) {
    final value = entitlement;
    if (value == null) {
      return Text(isArabic
          ? 'تعذر تحميل حالة الحساب.'
          : 'Unable to load account status.');
    }
    final plan = isArabic ? value.displayPlanNameAr : value.displayPlanNameEn;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          children: [
            Expanded(
              child: Text(plan,
                  style: const TextStyle(
                      fontSize: 17, fontWeight: FontWeight.w900)),
            ),
            if (value.isLifetime)
              const Icon(Icons.all_inclusive_rounded, color: Colors.tealAccent),
          ],
        ),
        const SizedBox(height: 8),
        Text(statusLabel(value.isExpired ? 'expired' : value.status)),
        if (value.isTrial && value.remainingDays != null) ...[
          const SizedBox(height: 6),
          Text(isArabic
              ? '${value.remainingDays} يوم متبقي'
              : '${value.remainingDays} days remaining'),
        ],
        if (!value.isLifetime && value.expiresAt != null) ...[
          const SizedBox(height: 6),
          Text(
              '${isArabic ? 'ينتهي في' : 'Expires'}: ${formatDate(value.expiresAt!)}'),
        ],
      ],
    );
  }
}
