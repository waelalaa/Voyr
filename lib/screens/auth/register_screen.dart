import 'package:flutter/material.dart';

import '../../core/language_controller.dart';
import '../../services/auth_service.dart';
import '../../widgets/auth/auth_primary_button.dart';
import '../../widgets/auth/auth_text_field.dart';
import '../subscription_guard_screen.dart';
import 'login_screen.dart';

class RegisterScreen extends StatefulWidget {
  const RegisterScreen({super.key});

  @override
  State<RegisterScreen> createState() => _RegisterScreenState();
}

class _RegisterScreenState extends State<RegisterScreen> {
  final _formKey = GlobalKey<FormState>();
  final _firstNameController = TextEditingController();
  final _lastNameController = TextEditingController();
  final _usernameController = TextEditingController();
  final _emailController = TextEditingController();
  final _passwordController = TextEditingController();
  final _confirmController = TextEditingController();
  bool _hidePassword = true;
  bool _hideConfirmation = true;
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

  String? _validateRequiredName(String? value, String english, String arabic) {
    return (value?.trim().isEmpty ?? true) ? (_ar ? arabic : english) : null;
  }

  String? _validateUsername(String? value) {
    final username = AuthService.normalizeUsername(value ?? '');
    if (username.isEmpty) {
      return _ar ? 'اسم المستخدم مطلوب.' : 'Username is required.';
    }
    if (!AuthService.isValidUsername(username)) {
      return _ar
          ? 'استخدم من 4 إلى 24 حرفًا إنجليزيًا صغيرًا أو رقمًا أو _ فقط.'
          : 'Use 4-24 lowercase letters, numbers, or underscores only.';
    }
    return null;
  }

  String? _validateEmail(String? value) {
    final email = value?.trim() ?? '';
    if (email.isEmpty) {
      return _ar ? 'البريد الإلكتروني مطلوب.' : 'Email is required.';
    }
    if (!RegExp(r'^[^@\s]+@[^@\s]+\.[^@\s]+$').hasMatch(email)) {
      return _ar
          ? 'أدخل بريدًا إلكترونيًا صالحًا.'
          : 'Enter a valid email address.';
    }
    return null;
  }

  Future<void> _register() async {
    if (!_formKey.currentState!.validate()) return;
    setState(() => _loading = true);
    try {
      final response = await AuthService.signUp(
        email: _emailController.text,
        password: _passwordController.text,
        username: _usernameController.text,
        firstName: _firstNameController.text,
        lastName: _lastNameController.text,
        preferredLanguage: _ar ? 'ar' : 'en',
      );
      if (!mounted) return;
      if (response.session != null) {
        Navigator.of(context).pushAndRemoveUntil(
          MaterialPageRoute<void>(
            builder: (_) => const SubscriptionGuardScreen(),
          ),
          (_) => false,
        );
      } else {
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(
            content: Text(_ar
                ? 'تم إنشاء حسابك. راجع بريدك الإلكتروني لتأكيد الحساب.'
                : 'Your account was created. Please check your email to confirm your account.'),
          ),
        );
        Navigator.of(context).pushAndRemoveUntil(
          MaterialPageRoute<void>(builder: (_) => const LoginScreen()),
          (_) => false,
        );
      }
    } catch (error) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
            content: Text(AuthService.friendlyError(error, isArabic: _ar))),
      );
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  @override
  void dispose() {
    languageController.removeListener(_onLanguageChanged);
    _firstNameController.dispose();
    _lastNameController.dispose();
    _usernameController.dispose();
    _emailController.dispose();
    _passwordController.dispose();
    _confirmController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        actions: [
          Builder(
            builder: (context) {
              final compact = MediaQuery.sizeOf(context).width < 360;
              return Padding(
                padding: const EdgeInsetsDirectional.only(end: 8),
                child: compact
                    ? IconButton(
                        tooltip: _ar ? 'English' : 'العربية',
                        onPressed: () =>
                            languageController.setArabic(!_ar),
                        icon: const Icon(Icons.language_rounded),
                      )
                    : TextButton.icon(
                        onPressed: () =>
                            languageController.setArabic(!_ar),
                        icon: const Icon(Icons.language_rounded),
                        label: Text(_ar ? 'English' : 'العربية'),
                      ),
              );
            },
          ),
        ],
      ),
      body: SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.fromLTRB(24, 8, 24, 32),
          child: Form(
            key: _formKey,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  _ar ? 'إنشاء حساب' : 'Create Account',
                  style: Theme.of(context).textTheme.headlineMedium?.copyWith(
                        fontWeight: FontWeight.w900,
                      ),
                ),
                const SizedBox(height: 24),
                AuthTextField(
                  controller: _firstNameController,
                  label: _ar ? 'الاسم الأول' : 'First Name',
                  icon: Icons.person_outline_rounded,
                  textInputAction: TextInputAction.next,
                  validator: (value) => _validateRequiredName(
                    value,
                    'First name is required.',
                    'الاسم الأول مطلوب.',
                  ),
                ),
                const SizedBox(height: 14),
                AuthTextField(
                  controller: _lastNameController,
                  label: _ar ? 'اسم العائلة' : 'Last Name',
                  icon: Icons.person_outline_rounded,
                  textInputAction: TextInputAction.next,
                  validator: (value) => _validateRequiredName(
                    value,
                    'Last name is required.',
                    'اسم العائلة مطلوب.',
                  ),
                ),
                const SizedBox(height: 14),
                AuthTextField(
                  controller: _usernameController,
                  label: _ar ? 'اسم المستخدم' : 'Username',
                  icon: Icons.alternate_email_rounded,
                  textInputAction: TextInputAction.next,
                  validator: _validateUsername,
                ),
                const SizedBox(height: 14),
                AuthTextField(
                  controller: _emailController,
                  label: _ar ? 'البريد الإلكتروني' : 'Email',
                  icon: Icons.email_outlined,
                  keyboardType: TextInputType.emailAddress,
                  textInputAction: TextInputAction.next,
                  validator: _validateEmail,
                ),
                const SizedBox(height: 14),
                AuthTextField(
                  controller: _passwordController,
                  label: _ar ? 'كلمة المرور' : 'Password',
                  icon: Icons.lock_outline_rounded,
                  obscureText: _hidePassword,
                  textInputAction: TextInputAction.next,
                  onToggleVisibility: () =>
                      setState(() => _hidePassword = !_hidePassword),
                  validator: (value) => (value?.length ?? 0) < 6
                      ? (_ar
                          ? 'يجب أن تتكون كلمة المرور من 6 أحرف على الأقل.'
                          : 'Password must contain at least 6 characters.')
                      : null,
                ),
                const SizedBox(height: 14),
                AuthTextField(
                  controller: _confirmController,
                  label: _ar ? 'تأكيد كلمة المرور' : 'Confirm Password',
                  icon: Icons.lock_reset_rounded,
                  obscureText: _hideConfirmation,
                  textInputAction: TextInputAction.done,
                  onToggleVisibility: () => setState(
                    () => _hideConfirmation = !_hideConfirmation,
                  ),
                  validator: (value) => value != _passwordController.text
                      ? (_ar
                          ? 'كلمتا المرور غير متطابقتين.'
                          : 'Passwords do not match.')
                      : null,
                ),
                const SizedBox(height: 24),
                AuthPrimaryButton(
                  label: _ar ? 'إنشاء الحساب' : 'Create Account',
                  loading: _loading,
                  onPressed: _register,
                ),
                TextButton(
                  onPressed:
                      _loading ? null : () => Navigator.of(context).pop(),
                  child: Text(_ar
                      ? 'لديك حساب بالفعل؟ تسجيل الدخول'
                      : 'Already have an account? Login'),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
