import 'package:supabase_flutter/supabase_flutter.dart';

class AdminDashboardStats {
  final int totalUsers;
  final int activeUsers;
  final int activeSubscriptions;
  final int pendingPayments;
  final int availableCodes;
  final int activePlans;

  const AdminDashboardStats({
    required this.totalUsers,
    required this.activeUsers,
    required this.activeSubscriptions,
    required this.pendingPayments,
    required this.availableCodes,
    required this.activePlans,
  });
}


class AdminService {
  static final SupabaseClient _client = Supabase.instance.client;

  static Future<AdminDashboardStats> getDashboardStats() async {
    final results = await Future.wait<int>([
      _countUsers(),
      _countActiveUsers(),
      _countActiveSubscriptions(),
      _countPendingPayments(),
      _countAvailableCodes(),
      _countActivePlans(),
    ]);

    return AdminDashboardStats(
      totalUsers: results[0],
      activeUsers: results[1],
      activeSubscriptions: results[2],
      pendingPayments: results[3],
      availableCodes: results[4],
      activePlans: results[5],
    );
  }

  static Future<int> _countUsers() async {
    final response = await _client
        .from('users')
        .select('id');

    return response.length;
  }

  static Future<int> _countActiveUsers() async {
    final response = await _client
        .from('users')
        .select('id')
        .eq('is_active', true);

    return response.length;
  }

  static Future<int> _countActiveSubscriptions() async {
    final response = await _client
        .from('user_entitlements')
        .select('id')
        .eq('access_status', 'active');

    return response.length;
  }

  static Future<int> _countPendingPayments() async {
    final response = await _client
        .from('payment_requests')
        .select('id')
        .eq('status', 'pending');

    return response.length;
  }
                    // كل طلبات الدفع للأدمن
static Future<List<Map<String, dynamic>>> getPaymentRequests() async {
  final response = await _client
      .from('payment_requests')
      .select()
      .order('created_at', ascending: false);

  return List<Map<String, dynamic>>.from(response);
}
  static Future<int> _countAvailableCodes() async {
    final response = await _client
        .from('activation_codes')
        .select('id')
        .eq('is_used', false);

    return response.length;
  }

  static Future<int> _countActivePlans() async {
    final response = await _client
        .from('subscription_plans')
        .select('id')
        .eq('is_active', true);

    return response.length;
  }
  static Future<Map<String, dynamic>> approvePaymentRequest(
    String requestId,
  ) async {
    final dynamic response = await _client.rpc(
      'approve_payment_request',
      params: {'p_request_id': requestId},
    );

    if (response is! Map) {
      throw const FormatException('Invalid response from server.');
    }

    return response.map<String, dynamic>(
      (key, value) => MapEntry(key.toString(), value),
    );
  }

  static Future<Map<String, dynamic>> rejectPaymentRequest(
    String requestId, {
    String? reason,
  }) async {
    final dynamic response = await _client.rpc(
      'reject_payment_request',
      params: {
        'p_request_id': requestId,
        'p_reason': reason,
      },
    );

    if (response is! Map) {
      throw const FormatException('Invalid response from server.');
    }

    return response.map<String, dynamic>(
      (key, value) => MapEntry(key.toString(), value),
    );
  }
}