import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import '../core/language_controller.dart';
import '../screens/account_dashboard_screen.dart';
import '../screens/diagnostics_screen.dart';
import '../screens/history_screen.dart';
import '../screens/settings_screen.dart';
import '../screens/splash_screen.dart';
import '../screens/subscription_guard_screen.dart';
import '../screens/auth/forgot_password_screen.dart';
import '../screens/auth/login_screen.dart';
import '../screens/auth/register_screen.dart';
import '../screens/auth/reset_password_screen.dart';
import '../services/deep_link_service.dart';
import '../screens/admin/admin_payment_requests_screen.dart';
import 'package:tripvalue/app/screens/admin_screen.dart';

final GlobalKey<NavigatorState> rootNavigatorKey = GlobalKey<NavigatorState>();

class TripValueApp extends StatefulWidget {
  const TripValueApp({super.key});

  @override
  State<TripValueApp> createState() => _TripValueAppState();
}

class _TripValueAppState extends State<TripValueApp> {
  late final DeepLinkService _deepLinkService;

  @override
  void initState() {
    super.initState();
    _deepLinkService = DeepLinkService(rootNavigatorKey);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _deepLinkService.initialize();
    });
  }

  @override
  void dispose() {
    _deepLinkService.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    const seed = Color(0xFF00C2A8);
    return AnimatedBuilder(
      animation: languageController,
      builder: (context, _) => MaterialApp(
        navigatorKey: rootNavigatorKey,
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
          '/account-dashboard': (_) => const AccountDashboardScreen(),
          '/history': (_) => const HistoryScreen(),
          '/settings': (_) => const SettingsScreen(),
          '/diagnostics': (_) => const DiagnosticsScreen(),
          '/login': (_) => const LoginScreen(),
          '/register': (_) => const RegisterScreen(),
          '/forgot-password': (_) => const ForgotPasswordScreen(),
          '/reset-password': (_) => const ResetPasswordScreen(),
          '/subscription-guard': (_) => const SubscriptionGuardScreen(),
          '/admin/payment-requests': (_) => const AdminPaymentRequestsScreen(),
          '/admin': (context) => const AdminScreen(),
        },
      ),
    );
  }
}
