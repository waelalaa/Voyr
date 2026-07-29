import 'package:flutter/material.dart';
import 'app/tripvalue_app.dart';
import 'core/language_controller.dart';
import 'core/supabase/supabase_initializer.dart';
import 'storage/local_storage.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final storage = LocalStorage();
  await Future.wait<void>([
    storage.init(),
    SupabaseInitializer.initialize(),
    languageController.load(),
  ]);
  runApp(const TripValueApp());
}
