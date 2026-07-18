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
      'active': 'Ù…ÙØ¹Ù„',
      'trial': 'ØªØ¬Ø±ÙŠØ¨ÙŠ',
      'expired': 'Ù…Ù†ØªÙ‡ÙŠ',
      'inactive': 'ØºÙŠØ± Ù…ÙØ¹Ù„',
      'suspended': 'Ù…ÙˆÙ‚ÙˆÙ',
      'revoked': 'Ù…Ù„ØºÙŠ',
    };
    return (_ar ? ar : en)[status] ?? (_ar ? 'ØºÙŠØ± Ù…Ø¹Ø±ÙˆÙ' : 'Unknown');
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
            title: Text(_ar ? 'ØªØ³Ø¬ÙŠÙ„ Ø§Ù„Ø®Ø±ÙˆØ¬' : 'Logout'),
            content: Text(_ar
                ? 'Ù‡Ù„ Ø£Ù†Øª Ù…ØªØ£ÙƒØ¯ Ø£Ù†Ùƒ ØªØ±ÙŠØ¯ ØªØ³Ø¬ÙŠÙ„ Ø§Ù„Ø®Ø±ÙˆØ¬ØŸ'
                : 'Are you sure you want to log out?'),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(context, false),
                child: Text(_ar ? 'Ø¥Ù„ØºØ§Ø¡' : 'Cancel'),
              ),
              FilledButton(
                onPressed: () => Navigator.pop(context, true),
                child: Text(_ar ? 'ØªØ³Ø¬ÙŠÙ„ Ø§Ù„Ø®Ø±ÙˆØ¬' : 'Logout'),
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
    if (value != null && value.isNotEmpty) return value.split('@').first;
    return _ar ? 'Ø­Ø³Ø§Ø¨ ØºÙŠØ± Ù…Ø¹Ø±ÙˆÙ' : 'Unknown account';
  }

  String _initials(String name) {
    final words = name.trim().split(RegExp(r'\s+')).where((e) => e.isNotEmpty);
    if (words.isEmpty ||
        name == 'Unknown account' ||
        name == 'Ø­Ø³Ø§Ø¨ ØºÙŠØ± Ù…Ø¹Ø±ÙˆÙ') {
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
      label:
          _ar ? 'ØªØºÙŠÙŠØ± ØµÙˆØ±Ø© Ø§Ù„Ø­Ø³Ø§Ø¨' : 'Change profile picture',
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
    return AnimatedBuilder(
      animation: languageController,
      builder: (context, _) {
        final email = widget.accountEmail ??
            AuthService.currentUser?.email ??
            (_ar ? 'Ø­Ø³Ø§Ø¨ ØºÙŠØ± Ù…Ø¹Ø±ÙˆÙ' : 'Unknown account');
        final name = _displayName(email);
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
                  title: Text(name,
                      style: const TextStyle(fontWeight: FontWeight.w900)),
                  subtitle: Text(email),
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
                  title: Text(_ar ? 'Ø§Ù„Ø±Ø¦ÙŠØ³ÙŠØ©' : 'Home'),
                  onTap: () => Navigator.pop(context),
                ),
                ListTile(
                  leading: const Icon(Icons.history_rounded),
                  title: Text(_ar ? 'Ø§Ù„Ø³Ø¬Ù„' : 'History'),
                  onTap: () => _openRoute('/history'),
                ),
                ListTile(
                  leading: const Icon(Icons.settings_rounded),
                  title: Text(_ar ? 'Ø§Ù„Ø¥Ø¹Ø¯Ø§Ø¯Ø§Øª' : 'Settings'),
                  onTap: () => _openRoute('/settings'),
                ),
                ListTile(
                  leading: const Icon(Icons.monitor_heart_outlined),
                  title: Text(_ar ? 'Ø§Ù„ØªØ´Ø®ÙŠØµ' : 'Diagnostics'),
                  onTap: () => _openRoute('/diagnostics'),
                ),
                const Divider(),
                ListTile(
                  leading: accountBusy
                      ? const SizedBox.square(
                          dimension: 22,
                          child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.refresh_rounded),
                  title:
                      Text(_ar ? 'ØªØ­Ø¯ÙŠØ« Ø§Ù„Ø­Ø³Ø§Ø¨' : 'Refresh account'),
                  onTap: accountBusy ? null : _refresh,
                ),
                ListTile(
                  leading: _loggingOut
                      ? const SizedBox.square(
                          dimension: 22,
                          child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.logout_rounded),
                  title: Text(_ar ? 'ØªØ³Ø¬ÙŠÙ„ Ø§Ù„Ø®Ø±ÙˆØ¬' : 'Logout'),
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
          ? 'ØªØ¹Ø°Ø± ØªØ­Ù…ÙŠÙ„ Ø­Ø§Ù„Ø© Ø§Ù„Ø­Ø³Ø§Ø¨.'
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
              ? '${value.remainingDays} ÙŠÙˆÙ… Ù…ØªØ¨Ù‚ÙŠ'
              : '${value.remainingDays} days remaining'),
        ],
        if (!value.isLifetime && value.expiresAt != null) ...[
          const SizedBox(height: 6),
          Text(
              '${isArabic ? 'ÙŠÙ†ØªÙ‡ÙŠ ÙÙŠ' : 'Expires'}: ${formatDate(value.expiresAt!)}'),
        ],
      ],
    );
  }
}
