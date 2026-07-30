import 'package:supabase_flutter/supabase_flutter.dart';

import '../core/supabase/supabase_initializer.dart';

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
  static SupabaseClient get _client {
    if (!SupabaseInitializer.isInitialized) {
      throw StateError('Account service is not initialized.');
    }
    return SupabaseInitializer.client;
  }

  static Future<AdminDashboardStats> getDashboardStats() async {
    final results = await Future.wait<int>([
      _countTable('profiles'),
      _countTable('users', filter: (query) => query.eq('is_active', true)),
      _countTable(
        'user_entitlements',
        filter: (query) => query.eq('access_status', 'active'),
      ),
      _countTable(
        'payment_requests',
        filter: (query) => query.eq('status', 'pending'),
      ),
      _countTable(
        'activation_codes',
        filter: (query) => query.eq('is_used', false),
      ),
      _countTable(
        'subscription_plans',
        filter: (query) => query.eq('is_active', true),
      ),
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

  static Future<int> _countTable(
    String table, {
    PostgrestFilterBuilder Function(PostgrestFilterBuilder)? filter,
  }) async {
    PostgrestFilterBuilder query = _client.from(table).select('id');
    if (filter != null) {
      query = filter(query);
    }

    final response = await query.count(CountOption.exact);
    return response.count;
  }

  static Future<List<Map<String, dynamic>>> getPaymentRequests() async {
    final response = await _client
        .from('payment_requests')
        .select()
        .order('created_at', ascending: false);

    return List<Map<String, dynamic>>.from(response);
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
