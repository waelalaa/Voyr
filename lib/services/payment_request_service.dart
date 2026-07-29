import 'dart:math';

import 'package:supabase_flutter/supabase_flutter.dart';

import '../models/subscription_plan_option.dart';

class PaymentRequestService {
  const PaymentRequestService._();

  static SupabaseClient get _client => Supabase.instance.client;

  static Future<void> createRequest({
    required SubscriptionPlanOption plan,
    required int amountEgp,
    required String paymentMethod,
    required String senderPhone,
    required String referenceNumber,
    String? note,
  }) async {
    final user = _client.auth.currentUser;

    if (user == null) {
      throw Exception('Authentication required');
    }

    const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
    final random = Random.secure();

    final paymentReference = List.generate(
      6,
      (_) => chars[random.nextInt(chars.length)],
    ).join();

    await _client.from('payment_requests').insert({
      'user_id': user.id,
      'email': user.email,
      'payment_reference': paymentReference,
      'plan_code': plan.code,
      'amount_egp': amountEgp,
      'payment_method': paymentMethod,
      'sender_phone': senderPhone.trim(),
      'reference_number': referenceNumber.trim(),
      'note': (note == null || note.trim().isEmpty) ? null : note.trim(),
      'status': 'pending',
    });
  }
}