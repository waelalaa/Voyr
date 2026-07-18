import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import '../core/language_controller.dart';
import '../screens/diagnostics_screen.dart';
import '../screens/history_screen.dart';
import '../screens/settings_screen.dart';

import '../screens/splash_screen.dart';

class TripValueApp extends StatelessWidget {
  const TripValueApp({super.key});

  @override
  Widget build(BuildContext context) {
    const seed = Color(0xFF00C2A8);
    return AnimatedBuilder(
      animation: languageController,
      builder: (context, _) => MaterialApp(
        title: 'TripValue',
        debugShowCheckedModeBanner: false,
        locale: languageController.locale,
        supportedLocales: const [Locale('en'), Locale('ar')],
        localizationsDelegates: const [
          GlobalMaterialLocalizations.delegate,
          GlobalWidgetsLocalizations.delegate,
          GlobalCupertinoLocalizations.delegate,
        ],
        theme: ThemeData(
          brightness: Brightness.dark,
          useMaterial3: true,
          scaffoldBackgroundColor: const Color(0xFF0B0F14),
          colorScheme: ColorScheme.fromSeed(
            seedColor: seed,
            brightness: Brightness.dark,
          ),
          appBarTheme: const AppBarTheme(
            backgroundColor: Color(0xFF0B0F14),
            elevation: 0,
          ),
          cardTheme: CardThemeData(
            color: const Color(0xFF111821),
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(22),
              side: const BorderSide(color: Color(0xFF223041)),
            ),
          ),
        ),
        home: const SplashScreen(),
        routes: {
          '/history': (_) => const HistoryScreen(),
          '/settings': (_) => const SettingsScreen(),
          '/diagnostics': (_) => const DiagnosticsScreen(),
        },
      ),
    );
  }
}
