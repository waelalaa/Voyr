import 'package:supabase_flutter/supabase_flutter.dart';

import '../config/supabase_config.dart';

class SupabaseInitializer {
  SupabaseInitializer._();

  static Future<void> initialize() async {
     await Supabase.initialize(
      url: SupabaseConfig.projectUrl,
      publishableKey: SupabaseConfig.publishableKey,
     );
  }

  static SupabaseClient get client => Supabase.instance.client;
}