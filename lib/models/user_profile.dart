class UserProfile {
  const UserProfile({
    required this.id,
    required this.fullName,
    required this.preferredLanguage,
    this.username,
    this.firstName,
    this.lastName,
    this.email,
    this.phone,
    this.avatarUrl,
    this.role,
  });

  final String id;
  final String fullName;
  final String? username;
  final String? firstName;
  final String? lastName;
  final String? email;
  final String? phone;
  final String? avatarUrl;
  final String preferredLanguage;
  final String? role;

bool get isAdmin => role?.toLowerCase() == 'admin';

  factory UserProfile.fromJson(
    Map<String, dynamic> json, {
    String? email,
  }) {
    final safeEmail = _clean(email);
    final name = _clean(json['full_name']?.toString());
    return UserProfile(
      id: _clean(json['id']?.toString()) ?? '',
      fullName: name ?? '',
      username: _clean(json['username']?.toString()),
      firstName: _clean(json['first_name']?.toString()),
      lastName: _clean(json['last_name']?.toString()),
      email: safeEmail,
      phone: _clean(json['phone']?.toString()),
      avatarUrl: _clean(json['avatar_url']?.toString()),
      preferredLanguage: _clean(json['preferred_language']?.toString()) ?? 'en',
      role: _clean(json['role']?.toString()) ?? 'user',
    );
  }

  String get displayName {
    final first = _clean(firstName);
    final last = _clean(lastName);
    if (first != null && last != null) return '$first $last';
    if (first != null) return first;
    if (last != null) return last;
    final legacyName = _clean(fullName);
    if (legacyName != null) return legacyName;
    final user = _clean(username)?.replaceFirst(RegExp(r'^@+'), '');
    if (user != null && user.isNotEmpty) return user;
    return emailDisplayName(email);
  }

  String? get formattedUsername {
    final value = _clean(username)?.replaceFirst(RegExp(r'^@+'), '');
    return value == null || value.isEmpty ? null : '@$value';
  }

  static String emailDisplayName(String? email) {
    final value = _clean(email);
    if (value == null) return '';
    final localPart = value.split('@').first;
    final words = localPart
        .replaceAll(RegExp(r'[._-]+'), ' ')
        .trim()
        .split(RegExp(r'\s+'))
        .where((word) => word.isNotEmpty)
        .map((word) {
      if (!RegExp(r'^[A-Za-z]').hasMatch(word)) return word;
      return '${word[0].toUpperCase()}${word.substring(1).toLowerCase()}';
    });
    return words.join(' ');
  }

  static String? _clean(String? value) {
    final cleaned = value?.trim();
    return cleaned == null || cleaned.isEmpty ? null : cleaned;
  }
}
