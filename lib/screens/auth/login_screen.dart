import 'package:flutter/material.dart';

import '../../core/language_controller.dart';
import '../../services/auth_service.dart';
import '../../widgets/auth/auth_primary_button.dart';
import '../../widgets/auth/auth_text_field.dart';
import '../subscription_guard_screen.dart';
import 'forgot_password_screen.dart';
import 'register_screen.dart';

class LoginScreen extends StatefulWidget {
  const LoginScreen({super.key});

  @override
  State<LoginScreen> createState() => _LoginScreenState();
}

class _LoginScreenState extends State<LoginScreen> {
  final _formKey = GlobalKey<FormState>();
  final _emailController = TextEditingController();
  final _passwordController = TextEditingController();
  bool _obscurePassword = true;
  bool _loading = false;

  bool get _ar => languageController.isArabic;

  @override
  void initState() {
    super.initState();
    languageController.addListener(_onLanguageChanged);
  }

  void _onLanguageChanged() {
    if (mounted) setState(() {});
  }

  String? _emailValidator(String? value) {
    final email = value?.trim() ?? '';
    if (email.isEmpty) return _ar ? 'البريد الإلكتروني مطلوب.' : 'Email is required.';
    if (!RegExp(r'^[^@\s]+@[^@\s]+\.[^@\s]+$').hasMatch(email)) {
      return _ar
          ? 'أدخل بريدًا إلكترونيًا صالحًا.'
          : 'Enter a valid email address.';
    }
    return null;
  }

  Future<void> _login() async {
    if (!_formKey.currentState!.validate()) return;
    setState(() => _loading = true);
    try {
      await AuthService.signIn(
        email: _emailController.text,
        password: _passwordController.text,
      );
      if (!mounted) return;
      Navigator.of(context).pushAndRemoveUntil(
        MaterialPageRoute<void>(
          builder: (_) => const SubscriptionGuardScreen(),
        ),
        (_) => false,
      );
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(AuthService.friendlyError(error, isArabic: _ar)),
        ),
      );
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  @override
  void dispose() {
    languageController.removeListener(_onLanguageChanged);
    _emailController.dispose();
    _passwordController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(24),
          child: Form(
            key: _formKey,
            child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
                Align(
                  alignment: AlignmentDirectional.centerEnd,
                  child: TextButton.icon(
                    onPressed: () => languageController.setArabic(
                      !languageController.isArabic,
                    ),
                    icon: const Icon(Icons.language_rounded),
                    label: Text(
                      languageController.isArabic ? 'English' : 'العربية',
                    ),
                  ),
                ),
                const SizedBox(height: 36),
                Icon(
                  Icons.route_rounded,
                  size: 72,
                  color: Theme.of(context).colorScheme.primary,
                ),
                const SizedBox(height: 20),
                Text(
                  _ar ? 'مرحبًا بعودتك' : 'Welcome Back',
                  textAlign: TextAlign.center,
                  style: Theme.of(context).textTheme.headlineMedium?.copyWith(
                        fontWeight: FontWeight.w900,
                      ),
                ),
                const SizedBox(height: 8),
                Text(
                  _ar
                      ? 'سجّل الدخول للمتابعة باستخدام TripValue.'
                      : 'Log in to continue using TripValue.',
                  textAlign: TextAlign.center,
                ),
                const SizedBox(height: 34),
                AuthTextField(
                  controller: _emailController,
                  label: _ar ? 'البريد الإلكتروني' : 'Email',
                  icon: Icons.email_outlined,
                  keyboardType: TextInputType.emailAddress,
                  textInputAction: TextInputAction.next,
                  validator: _emailValidator,
                ),
                const SizedBox(height: 16),
                AuthTextField(
                  controller: _passwordController,
                  label: _ar ? 'كلمة المرور' : 'Password',
                  icon: Icons.lock_outline_rounded,
                  textInputAction: TextInputAction.done,
                  obscureText: _obscurePassword,
                  onToggleVisibility: () => setState(
                    () => _obscurePassword = !_obscurePassword,
                  ),
                  validator: (value) => (value?.isEmpty ?? true)
                      ? (_ar ? 'كلمة المرور مطلوبة.' : 'Password is required.')
                      : null,
                ),
                Align(
                  alignment: AlignmentDirectional.centerEnd,
                  child: TextButton(
                    onPressed: _loading
                        ? null
                        : () => Navigator.of(context).push(
                              MaterialPageRoute<void>(
                                builder: (_) => const ForgotPasswordScreen(),
                              ),
                            ),
                    child: Text(_ar ? 'نسيت كلمة المرور؟' : 'Forgot Password?'),
                  ),
                ),
                const SizedBox(height: 8),
                AuthPrimaryButton(
                  label: _ar ? 'تسجيل الدخول' : 'Login',
                  loading: _loading,
                  onPressed: _login,
                ),
                const SizedBox(height: 18),
                TextButton(
                  onPressed: _loading
                      ? null
                      : () => Navigator.of(context).push(
                            MaterialPageRoute<void>(
                              builder: (_) => const RegisterScreen(),
                            ),
                          ),
                  child: Text(_ar
                      ? 'ليس لديك حساب؟ إنشاء حساب'
                      : "Don't have an account? Create Account"),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
