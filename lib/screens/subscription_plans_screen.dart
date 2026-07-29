import 'package:flutter/material.dart';

import '../core/language_controller.dart';
import '../core/supabase/supabase_initializer.dart';
import '../models/subscription_plan_option.dart';
import 'manual_payment_screen.dart';


class SubscriptionPlansScreen extends StatefulWidget {
  const SubscriptionPlansScreen({super.key});

  @override
  State<SubscriptionPlansScreen> createState() =>
      _SubscriptionPlansScreenState();
}

class _SubscriptionPlansScreenState extends State<SubscriptionPlansScreen> {
  SubscriptionPlanOption _selected = SubscriptionPlanOption.yearly;

  late Future<Map<String, _PlanData>> _plansFuture;

  bool get _ar => languageController.isArabic;

  @override
  void initState() {
    super.initState();
    _plansFuture = _loadPlans();
  }

  Future<Map<String, _PlanData>> _loadPlans() async {
    final client = SupabaseInitializer.client;
    final rows = await client
        .from('subscription_plans')
        .select('plan_code, price, is_lifetime')
        .eq('is_active', true) as List<dynamic>;

    final map = <String, _PlanData>{};
    for (final row in rows) {
      final data = row as Map<String, dynamic>;
      final code = data['plan_code']?.toString() ?? '';
      final price = (data['price'] as num?)?.round() ?? 0;
      map[code] = _PlanData(priceEgp: price);
    }
    return map;
  }

  @override
  Widget build(BuildContext context) {
    return Directionality(
      textDirection: _ar ? TextDirection.rtl : TextDirection.ltr,
      child: Scaffold(
        appBar: AppBar(
          title: Text(
            _ar ? 'اختر خطة الاشتراك' : 'Choose your subscription plan',
          ),
        ),
        body: SafeArea(
          child: FutureBuilder<Map<String, _PlanData>>(
            future: _plansFuture,
            builder: (context, snapshot) {
              if (snapshot.connectionState == ConnectionState.waiting) {
                return const Center(child: CircularProgressIndicator());
              }

              if (snapshot.hasError || !snapshot.hasData) {
                return Center(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        const Icon(Icons.error_outline_rounded, size: 48),
                        const SizedBox(height: 12),
                        Text(
                          _ar
                              ? 'تعذر تحميل خطط الاشتراك.'
                              : 'Unable to load subscription plans.',
                          textAlign: TextAlign.center,
                        ),
                        const SizedBox(height: 12),
                        FilledButton(
                          onPressed: () =>
                              setState(() => _plansFuture = _loadPlans()),
                          child: Text(_ar ? 'إعادة المحاولة' : 'Retry'),
                        ),
                      ],
                    ),
                  ),
                );
              }

              final plans = snapshot.data!;
              final monthlyPrice = plans['MONTHLY']?.priceEgp ?? 0;
              final yearlyPrice = plans['YEARLY']?.priceEgp ?? 0;
              final selectedPrice = _selected == SubscriptionPlanOption.monthly
                  ? monthlyPrice
                  : yearlyPrice;
              final total = monthlyPrice * 12;
              final saving = total - yearlyPrice;

              return ListView(
                padding: const EdgeInsets.all(20),
                children: [
                  Icon(
                    Icons.route_rounded,
                    size: 64,
                    color: Theme.of(context).colorScheme.primary,
                  ),
                  const SizedBox(height: 10),
                  Text(
                    'TripValue',
                    textAlign: TextAlign.center,
                    style: Theme.of(context)
                        .textTheme
                        .headlineMedium
                        ?.copyWith(fontWeight: FontWeight.w900),
                  ),
                  const SizedBox(height: 8),
                  Text(
                    _ar
                        ? 'اختار الخطة المناسبة وافتح كل مميزات التطبيق.'
                        : 'Choose the plan that suits you and unlock every feature.',
                    textAlign: TextAlign.center,
                  ),
                  const SizedBox(height: 24),
                  _PlanCard(
                    selected: _selected == SubscriptionPlanOption.monthly,
                    title: _ar ? 'الاشتراك الشهري' : 'Monthly Subscription',
                    price: '$monthlyPrice',
                    period: _ar ? 'جنيه / شهر' : 'EGP / month',
                    icon: Icons.calendar_month_rounded,
                    onTap: () {
                      setState(
                        () => _selected = SubscriptionPlanOption.monthly,
                      );
                    },
                    features: _ar
                        ? const [
                            'كل مميزات TripValue',
                            'تحليل الرحلات وسجل الإحصائيات',
                            'الحصول على التحديثات الجديدة',
                          ]
                        : const [
                            'All TripValue features',
                            'Ride analysis and statistics',
                            'Access to future updates',
                          ],
                  ),
                  const SizedBox(height: 16),
                  _PlanCard(
                    selected: _selected == SubscriptionPlanOption.yearly,
                    title: _ar ? 'الاشتراك السنوي' : 'Yearly Subscription',
                    price: '$yearlyPrice',
                    period: _ar ? 'جنيه / سنة' : 'EGP / year',
                    icon: Icons.workspace_premium_rounded,
                    badge: _ar ? 'الأكثر توفيرًا' : 'Best Value',
                    savingText: saving > 0
                        ? (_ar
                            ? 'بدلًا من $total جنيه — توفير $saving جنيه'
                            : 'Instead of $total EGP — Save $saving EGP')
                        : null,
                    onTap: () {
                      setState(
                        () => _selected = SubscriptionPlanOption.yearly,
                      );
                    },
                    features: _ar
                        ? const [
                            'كل مميزات الاشتراك الشهري',
                            'سعر ثابت لمدة سنة كاملة',
                            'أعلى توفير للمستخدم',
                          ]
                        : const [
                            'Everything in the monthly plan',
                            'One fixed price for a full year',
                            'Maximum user savings',
                          ],
                  ),
                  const SizedBox(height: 24),
                  FilledButton.icon(
                    onPressed: () {
                      Navigator.of(context).push(
                        MaterialPageRoute<void>(
                          builder: (_) => ManualPaymentScreen(
                            plan: _selected,
                            amountEgp: selectedPrice,
                          ),
                        ),
                      );
                    },
                    icon: const Icon(Icons.arrow_forward_rounded),
                    label: Text(
                      _ar
                          ? 'متابعة — $selectedPrice جنيه'
                          : 'Continue — $selectedPrice EGP',
                    ),
                    style: FilledButton.styleFrom(
                      minimumSize: const Size.fromHeight(54),
                    ),
                  ),
                  const SizedBox(height: 12),
                  Text(
                    _ar
                        ? 'لن يتم التفعيل قبل مراجعة التحويل والموافقة عليه.'
                        : 'Activation happens only after payment review and approval.',
                    textAlign: TextAlign.center,
                  ),
                ],
              );
            },
          ),
        ),
      ),
    );
  }
}

class _PlanData {
  const _PlanData({required this.priceEgp});

  final int priceEgp;
}

class _PlanCard extends StatelessWidget {
  const _PlanCard({
    required this.selected,
    required this.title,
    required this.price,
    required this.period,
    required this.icon,
    required this.features,
    required this.onTap,
    this.badge,
    this.savingText,
  });

  final bool selected;
  final String title;
  final String price;
  final String period;
  final IconData icon;
  final List<String> features;
  final VoidCallback onTap;
  final String? badge;
  final String? savingText;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;

    return Material(
      color: selected
          ? scheme.primaryContainer.withValues(alpha: 0.35)
          : scheme.surfaceContainerHighest.withValues(alpha: 0.45),
      borderRadius: BorderRadius.circular(24),
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(24),
        child: Container(
          padding: const EdgeInsets.all(20),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(24),
            border: Border.all(
              color: selected ? scheme.primary : scheme.outlineVariant,
              width: selected ? 2.2 : 1,
            ),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if (badge != null) ...[
                Chip(label: Text(badge!)),
                const SizedBox(height: 8),
              ],
              Row(
                children: [
                  Icon(icon, color: scheme.primary),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text(
                      title,
                      style: Theme.of(context).textTheme.titleLarge?.copyWith(
                            fontWeight: FontWeight.w900,
                          ),
                    ),
                  ),
                  Icon(
                    selected
                        ? Icons.radio_button_checked_rounded
                        : Icons.radio_button_off_rounded,
                    color: selected ? scheme.primary : scheme.outline,
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Text(
                '$price $period',
                style: Theme.of(context).textTheme.headlineMedium?.copyWith(
                      fontWeight: FontWeight.w900,
                    ),
              ),
              if (savingText != null) ...[
                const SizedBox(height: 4),
                Text(
                  savingText!,
                  style: const TextStyle(fontWeight: FontWeight.w700),
                ),
              ],
              const SizedBox(height: 12),
              for (final feature in features)
                Padding(
                  padding: const EdgeInsets.only(bottom: 8),
                  child: Row(
                    children: [
                      Icon(
                        Icons.check_circle_rounded,
                        size: 20,
                        color: scheme.primary,
                      ),
                      const SizedBox(width: 8),
                      Expanded(child: Text(feature)),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}