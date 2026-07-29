enum SubscriptionPlanOption { monthly, yearly;
  String get code => this == SubscriptionPlanOption.monthly ? 'MONTHLY' : 'YEARLY';
}