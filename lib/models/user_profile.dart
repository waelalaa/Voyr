class UserProfile {
  const UserProfile({
    required this.id,
    required this.fullName,
    required this.preferredLanguage,
    this.email,
    this.phone,
    this.avatarUrl,
  });

  final String id;
  final String fullName;
  final String? email;
  final String? phone;
  final String? avatarUrl;
  final String preferredLanguage;

  factory UserProfile.fromJson(
    Map<String, dynamic> json, {
    String? email,
  }) {
    final safeEmail = _clean(email);
    final name = _clean(json['full_name']?.toString());
    return UserProfile(
      id: _clean(json['id']?.toString()) ?? '',
      fullName: name ?? _emailName(safeEmail),
      email: safeEmail,
      phone: _clean(json['phone']?.toString()),
      avatarUrl: _clean(json['avatar_url']?.toString()),
      preferredLanguage: _clean(json['preferred_language']?.toString()) ?? 'en',
    );
  }

  String get displayName =>
      fullName.trim().isNotEmpty ? fullName.trim() : _emailName(email);

  static String _emailName(String? email) {
    final value = _clean(email);
    if (value == null) return '';
    return value.split('@').first.trim();
  }

  static String? _clean(String? value) {
    final cleaned = value?.trim();
    return cleaned == null || cleaned.isEmpty ? null : cleaned;
  }
}
