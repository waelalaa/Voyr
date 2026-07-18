import '../core/supabase/supabase_initializer.dart';
import '../models/user_entitlement.dart';

class EntitlementService {
  EntitlementService._();

  static UserEntitlement? _cachedEntitlement;
  static UserEntitlement? get cachedEntitlement => _cachedEntitlement;

  static Future<UserEntitlement> getMyAccessStatus() async {
    if (!SupabaseInitializer.isInitialized) {
      throw StateError('Account service is not initialized.');
    }
    final dynamic response =
        await SupabaseInitializer.client.rpc('get_my_access_status');
    if (response is! Map) {
      throw const FormatException('Invalid account status response.');
    }
    final json = response.map<String, dynamic>(
      (key, value) => MapEntry(key.toString(), value),
    );
    final entitlement = UserEntitlement.fromJson(json);
    _cachedEntitlement = entitlement;
    return entitlement;
  }

  static void clearCache() => _cachedEntitlement = null;
}
