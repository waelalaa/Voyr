import 'package:flutter/foundation.dart';
import 'package:image_picker/image_picker.dart';
import 'package:supabase_flutter/supabase_flutter.dart';

import '../core/supabase/supabase_initializer.dart';
import '../models/user_profile.dart';

class ProfileService {
  ProfileService._();

  static const _maxImageBytes = 5 * 1024 * 1024;
  static UserProfile? _cachedProfile;

  static UserProfile? get cachedProfile => _cachedProfile;

  static Future<UserProfile> getMyProfile() async {
    final client = _client();
    final user = client.auth.currentUser;
    if (user == null) throw StateError('Authentication required.');

    try {
      final response = await client
          .from('profiles')
          .select('id, full_name, avatar_url, phone, preferred_language')
          .eq('id', user.id)
          .maybeSingle();
      final json = response == null
          ? <String, dynamic>{
              'id': user.id,
              'full_name': user.userMetadata?['full_name'],
              'phone': user.userMetadata?['phone'],
            }
          : Map<String, dynamic>.from(response);
      final profile = UserProfile.fromJson(json, email: user.email);
      _cachedProfile = profile;
      return profile;
    } catch (error) {
      _log('Unable to load profile', error);
      rethrow;
    }
  }

  static Future<UserProfile> uploadMyAvatar({required XFile image}) async {
    final client = _client();
    final user = client.auth.currentUser;
    if (user == null) throw StateError('Authentication required.');

    try {
      final length = await image.length();
      if (length <= 0 || length > _maxImageBytes) {
        throw const FormatException('Invalid image size.');
      }

      final type = _imageType(image);
      if (type == null) throw const FormatException('Unsupported image type.');
      final bytes = await image.readAsBytes();
      if (bytes.isEmpty || bytes.length > _maxImageBytes) {
        throw const FormatException('Invalid image size.');
      }

      final path = '${user.id}/avatar.${type.extension}';
      final bucket = client.storage.from('avatars');
      await bucket.uploadBinary(
        path,
        bytes,
        fileOptions: FileOptions(
          upsert: true,
          contentType: type.contentType,
          cacheControl: '3600',
        ),
      );

      final oldPaths = {'jpg', 'png', 'webp'}
          .where((extension) => extension != type.extension)
          .map((extension) => '${user.id}/avatar.$extension')
          .toList();
      if (oldPaths.isNotEmpty) {
        try {
          await bucket.remove(oldPaths);
        } catch (error) {
          _log('Unable to remove an old avatar variant', error);
        }
      }

      final publicUrl = bucket.getPublicUrl(path);
      final separator = publicUrl.contains('?') ? '&' : '?';
      final avatarUrl =
          '$publicUrl${separator}v=${DateTime.now().millisecondsSinceEpoch}';
      await client
          .from('profiles')
          .update({'avatar_url': avatarUrl}).eq('id', user.id);
      _cachedProfile = null;
      return getMyProfile();
    } catch (error) {
      _log('Unable to upload avatar', error);
      rethrow;
    }
  }

  static void clearCache() => _cachedProfile = null;

  static SupabaseClient _client() {
    if (!SupabaseInitializer.isInitialized) {
      throw StateError('Account service is not initialized.');
    }
    return SupabaseInitializer.client;
  }

  static _ImageType? _imageType(XFile image) {
    final mime = image.mimeType?.toLowerCase();
    final path = image.path.toLowerCase().split('?').first;
    if (mime == 'image/jpeg' ||
        path.endsWith('.jpg') ||
        path.endsWith('.jpeg')) {
      return const _ImageType('jpg', 'image/jpeg');
    }
    if (mime == 'image/png' || path.endsWith('.png')) {
      return const _ImageType('png', 'image/png');
    }
    if (mime == 'image/webp' || path.endsWith('.webp')) {
      return const _ImageType('webp', 'image/webp');
    }
    return null;
  }

  static void _log(String message, Object error) {
    if (kDebugMode) debugPrint('$message: $error');
  }
}

class _ImageType {
  const _ImageType(this.extension, this.contentType);

  final String extension;
  final String contentType;
}
