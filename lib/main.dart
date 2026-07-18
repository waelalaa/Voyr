import 'package:flutter/material.dart';
import 'app/tripvalue_app.dart';
import 'core/language_controller.dart';
import 'core/supabase/supabase_initializer.dart';
import 'storage/local_storage.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final storage = LocalStorage();
  await storage.init();
  await SupabaseInitializer.initialize();
  await languageController.load();
  runApp(const TripValueApp());
}
