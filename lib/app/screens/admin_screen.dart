import 'package:flutter/material.dart';
import '../../services/admin_service.dart';
import 'package:android_intent_plus/android_intent.dart';

class AdminScreen extends StatefulWidget {
  const AdminScreen({super.key});

  @override
  State<AdminScreen> createState() => _AdminScreenState();
}

class _AdminScreenState extends State<AdminScreen> {
  AdminDashboardStats? _stats;
  bool _loading = true;
  String? _error;

  List<Map<String, dynamic>> _paymentRequests = [];
  bool _paymentsLoading = false;
  final Set<String> _busyRequestIds = {};

  @override
  void initState() {
    super.initState();
    _loadAll(showFullScreenLoader: true);
  }

  Future<void> _loadAll({bool showFullScreenLoader = false}) async {
    await Future.wait([
      _loadDashboard(showFullScreenLoader: showFullScreenLoader),
      _loadPaymentRequests(),
    ]);
  }

  Future<void> _loadDashboard({bool showFullScreenLoader = false}) async {
    setState(() {
      if (showFullScreenLoader || _stats == null) {
        _loading = true;
      }
      _error = null;
    });

    try {
      final stats = await AdminService.getDashboardStats();

      if (!mounted) return;

      setState(() {
        _stats = stats;
        _loading = false;
      });
    } catch (error) {
      if (!mounted) return;

      setState(() {
        _error = error.toString();
        _loading = false;
      });
    }
  }

  Future<void> _loadPaymentRequests() async {
    setState(() {
      _paymentsLoading = true;
    });

    try {
      final requests = await AdminService.getPaymentRequests();

      if (!mounted) return;

      setState(() {
        _paymentRequests = requests;
        _paymentsLoading = false;
      });
    } catch (error) {
      if (!mounted) return;

      setState(() {
        _paymentsLoading = false;
      });

      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('Failed to load payment requests: $error'),
        ),
      );
    }
  }

  Future<void> _approve(String requestId) async {
    if (_busyRequestIds.contains(requestId)) return;

    final request = _paymentRequests.firstWhere(
      (r) => r['id']?.toString() == requestId,
      orElse: () => <String, dynamic>{},
    );
    final senderPhone = request['sender_phone']?.toString() ?? '';

    setState(() => _busyRequestIds.add(requestId));

    try {
      final result = await AdminService.approvePaymentRequest(requestId);
      if (!mounted) return;

      if (result['success'] == true) {
        final code = result['code']?.toString() ?? '';
        await showDialog<void>(
          context: context,
          builder: (_) => AlertDialog(
            scrollable: true,
            title: const Text('Code Generated'),
            content: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('Send this code to the user:'),
                const SizedBox(height: 12),
                SelectableText(
                  code,
                  style: const TextStyle(
                    fontSize: 28,
                    fontWeight: FontWeight.w900,
                    letterSpacing: 4,
                  ),
                ),
              ],
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('Done'),
              ),
              if (senderPhone.isNotEmpty)
                FilledButton.icon(
                  onPressed: () async {
                    Navigator.pop(context);
                    await _sendWhatsAppMessage(senderPhone, code);
                  },
                  icon: const Icon(Icons.chat_rounded),
                  label: const Text('Send via WhatsApp'),
                ),
            ],
            actionsOverflowButtonSpacing: 8,
            actionsAlignment: MainAxisAlignment.end,
          ),
        );
        await _loadAll();
      } else {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Failed: ${result['reason']}')),
        );
      }
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Error: $error')),
      );
    } finally {
      if (mounted) setState(() => _busyRequestIds.remove(requestId));
    }
  }

  Future<void> _sendWhatsAppMessage(String phone, String code) async {
    var digits = phone.replaceAll(RegExp(r'[^0-9]'), '');
    if (digits.startsWith('0')) {
      digits = '20${digits.substring(1)}'; // كود مصر +20
    } else if (!digits.startsWith('20')) {
      digits = '20$digits';
    }

    final message = Uri.encodeComponent(
      'كود التفعيل الخاص بك في TripValue: $code',
    );

    try {
      final intent = AndroidIntent(
        action: 'action_view',
        data: 'https://wa.me/$digits?text=$message',
      );
      await intent.launch();
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Unable to open WhatsApp: $error')),
      );
    }
  }

  Future<void> _reject(String requestId) async {
    if (_busyRequestIds.contains(requestId)) return;

    final reason = await showDialog<String>(
      context: context,
      builder: (context) {
        final controller = TextEditingController();
        return AlertDialog(
          title: const Text('Reject Request'),
          content: TextField(
            controller: controller,
            decoration: const InputDecoration(
              labelText: 'Reason (optional)',
              border: OutlineInputBorder(),
            ),
            maxLines: 2,
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('Cancel'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, controller.text),
              child: const Text('Reject'),
            ),
          ],
        );
      },
    );

    if (reason == null) return; // user cancelled

    setState(() => _busyRequestIds.add(requestId));

    try {
      final result = await AdminService.rejectPaymentRequest(
        requestId,
        reason: reason.trim().isEmpty ? null : reason.trim(),
      );
      if (!mounted) return;

      if (result['success'] == true) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('Request rejected.')),
        );
        await _loadAll();
      } else {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('Failed: ${result['reason']}')),
        );
      }
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Error: $error')),
      );
    } finally {
      if (mounted) setState(() => _busyRequestIds.remove(requestId));
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Admin Panel'),
        actions: [
          IconButton(
            icon: const Icon(Icons.refresh_rounded),
            onPressed: (_loading && _stats == null) ? null : () => _loadAll(),
          ),
        ],
      ),
      body: _buildBody(),
    );
  }

  Widget _buildBody() {
    if (_loading && _stats == null) {
      return const Center(
        child: CircularProgressIndicator(),
      );
    }

    if (_error != null) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              const Icon(
                Icons.error_outline_rounded,
                size: 48,
              ),
              const SizedBox(height: 16),
              Text(
                _error!,
                textAlign: TextAlign.center,
              ),
              const SizedBox(height: 16),
              ElevatedButton(
                onPressed: _loadAll,
                child: const Text('Retry'),
              ),
            ],
          ),
        ),
      );
    }

    final stats = _stats;

    if (stats == null) {
      return const Center(
        child: Text('No dashboard data available'),
      );
    }

    return RefreshIndicator(
      onRefresh: _loadAll,
      child: ListView(
        physics: const AlwaysScrollableScrollPhysics(),
        padding: const EdgeInsets.all(16),
        children: [
          if (_loading)
            const Padding(
              padding: EdgeInsets.only(bottom: 12),
              child: LinearProgressIndicator(minHeight: 3),
            ),
          const Text(
            'Dashboard Overview',
            style: TextStyle(
              fontSize: 24,
              fontWeight: FontWeight.bold,
            ),
          ),
          const SizedBox(height: 20),
          LayoutBuilder(
            builder: (context, constraints) {
              final width = constraints.maxWidth;
              final crossAxisCount = width >= 900
                  ? 4
                  : width >= 600
                      ? 3
                      : 2;

              return GridView.count(
                shrinkWrap: true,
                physics: const NeverScrollableScrollPhysics(),
                crossAxisCount: crossAxisCount,
                crossAxisSpacing: 12,
                mainAxisSpacing: 12,
                childAspectRatio: width < 400 ? 1.05 : 1.25,
                children: [
                  _statCard(
                    icon: Icons.people_alt_rounded,
                    title: 'Users',
                    value: stats.totalUsers.toString(),
                  ),
                  _statCard(
                    icon: Icons.payments_rounded,
                    title: 'Pending Payments',
                    value: stats.pendingPayments.toString(),
                  ),
                  _statCard(
                    icon: Icons.card_membership_rounded,
                    title: 'Active Subscriptions',
                    value: stats.activeSubscriptions.toString(),
                  ),
                  _statCard(
                    icon: Icons.vpn_key_rounded,
                    title: 'Activation Codes',
                    value: stats.availableCodes.toString(),
                  ),
                ],
              );
            },
          ),
          const SizedBox(height: 24),
          const Text(
            'Payment Requests',
            style: TextStyle(
              fontSize: 24,
              fontWeight: FontWeight.bold,
            ),
          ),
          const SizedBox(height: 12),
          _buildPaymentRequestsSection(),
        ],
      ),
    );
  }

  Widget _statCard({
    required IconData icon,
    required String title,
    required String value,
  }) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(icon, size: 32),
            const SizedBox(height: 8),
            Text(
              title,
              textAlign: TextAlign.center,
            ),
            const SizedBox(height: 6),
            Text(
              value,
              style: const TextStyle(
                fontSize: 24,
                fontWeight: FontWeight.bold,
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildPaymentRequestsSection() {
    if (_paymentsLoading) {
      return const Center(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: CircularProgressIndicator(),
        ),
      );
    }

    if (_paymentRequests.isEmpty) {
      return const Card(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: Center(
            child: Text('No payment requests found'),
          ),
        ),
      );
    }

    return Column(
      children: _paymentRequests.map((request) {
        final id = request['id']?.toString() ?? '';
        final status = request['status']?.toString() ?? 'pending';
        final planCode = request['plan_code']?.toString().trim();
        final paymentReference =
            request['payment_reference']?.toString().trim();
        final email = request['email']?.toString().trim();
        final amount = request['amount_egp']?.toString() ?? '-';
        final method = request['payment_method']?.toString() ?? '-';
        final phone = request['sender_phone']?.toString() ?? '-';
        final reference = request['reference_number']?.toString() ?? '-';
        final displayTitle = (planCode != null && planCode.isNotEmpty)
            ? planCode
            : (paymentReference != null && paymentReference.isNotEmpty)
                ? paymentReference
                : '-';
        final busy = _busyRequestIds.contains(id);

        return Card(
          margin: const EdgeInsets.only(bottom: 12),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(Icons.payment_rounded),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        displayTitle,
                        style: const TextStyle(
                          fontSize: 18,
                          fontWeight: FontWeight.bold,
                        ),
                      ),
                    ),
                    _statusChip(status),
                  ],
                ),
                const SizedBox(height: 12),
                if (email != null && email.isNotEmpty)
                  Text('Email: $email'),
                if (paymentReference != null && paymentReference.isNotEmpty)
                  Text('Payment Ref: $paymentReference'),
                Text('Amount: $amount EGP'),
                Text('Payment Method: $method'),
                Text('Sender Phone: $phone'),
                Text('Reference: $reference'),
                const SizedBox(height: 12),
                if (status == 'pending')
                  Row(
                    children: [
                      Expanded(
                        child: ElevatedButton.icon(
                          onPressed: busy || id.isEmpty
                              ? null
                              : () => _approve(id),
                          icon: busy
                              ? const SizedBox.square(
                                  dimension: 16,
                                  child: CircularProgressIndicator(strokeWidth: 2),
                                )
                              : const Icon(Icons.check),
                          label: const Text('Approve'),
                        ),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: OutlinedButton.icon(
                          onPressed: busy || id.isEmpty
                              ? null
                              : () => _reject(id),
                          icon: const Icon(Icons.close),
                          label: const Text('Reject'),
                        ),
                      ),
                    ],
                  ),
              ],
            ),
          ),
        );
      }).toList(),
    );
  }

  Widget _statusChip(String status) {
    final Color color;
    final String label;

    switch (status) {
      case 'approved':
        color = Colors.green;
        label = 'Approved';
      case 'rejected':
        color = Colors.red;
        label = 'Rejected';
      default:
        color = Colors.orange;
        label = 'Pending';
    }

    return Chip(
      label: Text(label),
      backgroundColor: color.withValues(alpha: 0.1),
      labelStyle: TextStyle(color: color),
    );
  }
}