import 'package:flutter/material.dart';
import 'app/tripvalue_app.dart';
import 'core/language_controller.dart';
import 'core/supabase/supabase_initializer.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
    await SupabaseInitializer.initialize();
   await languageController.load();
  runApp(const TripValueApp());
}
