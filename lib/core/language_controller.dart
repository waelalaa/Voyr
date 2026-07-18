import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';

class LanguageController extends ChangeNotifier {
  static const _preferenceKey = 'arabic_language';

  bool _isArabic = false;

  bool get isArabic => _isArabic;
  Locale get locale => Locale(_isArabic ? 'ar' : 'en');

  Future<void> load() async {
    final prefs = await SharedPreferences.getInstance();
    _isArabic = prefs.getBool(_preferenceKey) ?? false;
  }

  Future<void> setArabic(bool value) async {
    if (_isArabic == value) return;
    _isArabic = value;
    notifyListeners();

    final prefs = await SharedPreferences.getInstance();
    await prefs.setBool(_preferenceKey, value);
  }
}

final languageController = LanguageController();
