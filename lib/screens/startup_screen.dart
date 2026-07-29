import 'package:flutter/material.dart';

import 'dashboard_screen.dart';

class StartupScreen extends StatefulWidget {
  const StartupScreen({this.onComplete, super.key});

  final VoidCallback? onComplete;

  @override
  State<StartupScreen> createState() => _StartupScreenState();
}

class _StartupScreenState extends State<StartupScreen>
    with TickerProviderStateMixin {
  late final AnimationController wheelController;
  late final AnimationController progressController;
  late final Animation<double> rotation;

  @override
  void initState() {
    super.initState();
    wheelController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1200),
    );
    progressController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 900),
    );
    rotation = Tween<double>(begin: 0, end: 1).animate(wheelController);

    wheelController.repeat();
    progressController.addStatusListener((status) {
      if (status == AnimationStatus.completed) _openDashboard();
    });
    progressController.forward();
  }

  void _openDashboard() {
    if (!mounted) return;
    if (widget.onComplete != null) {
      widget.onComplete!();
      return;
    }
    Navigator.of(context).pushReplacement(
      PageRouteBuilder<void>(
        transitionDuration: const Duration(milliseconds: 140),
        pageBuilder: (_, animation, __) => const DashboardScreen(),
        transitionsBuilder: (_, animation, __, child) => FadeTransition(
          opacity: animation,
          child: child,
        ),
      ),
    );
  }

  @override
  void dispose() {
    wheelController.dispose();
    progressController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final width = MediaQuery.sizeOf(context).width;
    final wheelSize = (width * 0.5).clamp(140.0, 198.0);
    final progressWidth = (width - 48).clamp(220.0, 320.0);

    return Scaffold(
      backgroundColor: const Color(0xFF0B0F14),
      body: SafeArea(
        child: Center(
          child: SingleChildScrollView(
            padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 16),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Container(
                  width: wheelSize,
                  height: wheelSize,
                  decoration: const BoxDecoration(
                    shape: BoxShape.circle,
                    boxShadow: [
                      BoxShadow(
                        color: Color(0x6600E6D2),
                        blurRadius: 34,
                        spreadRadius: 2,
                      ),
                    ],
                  ),
                  child: RotationTransition(
                    turns: rotation,
                    child: ClipOval(
                      child: Image.asset(
                        'assets/images/tripvalue_steering.png',
                        fit: BoxFit.cover,
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 22),
                const Text(
                  'TripValue',
                  style: TextStyle(
                    fontSize: 28,
                    fontWeight: FontWeight.w900,
                    letterSpacing: 0.5,
                  ),
                ),
                const SizedBox(height: 6),
                const Text(
                  'Smarter trips. Better value.',
                  style: TextStyle(color: Color(0xFF91A4B7)),
                ),
                const SizedBox(height: 28),
                SizedBox(
                  width: progressWidth,
                  child: AnimatedBuilder(
                    animation: progressController,
                    builder: (context, _) {
                      final progress = Curves.easeInOutCubicEmphasized
                          .transform(progressController.value);
                      final percent = (progress * 100).round();
                      return Column(
                        children: [
                          Row(
                            mainAxisAlignment: MainAxisAlignment.spaceBetween,
                            children: [
                              const Text(
                                'LOADING',
                                style: TextStyle(
                                  color: Color(0xFF91A4B7),
                                  fontSize: 12,
                                  fontWeight: FontWeight.w800,
                                  letterSpacing: 2.2,
                                ),
                              ),
                              Text(
                                '$percent%',
                                key: const ValueKey('startup_loading_percent'),
                                style: const TextStyle(
                                  color: Color(0xFF43E6D1),
                                  fontWeight: FontWeight.w900,
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 8),
                          Container(
                            height: 14,
                            padding: const EdgeInsets.all(3),
                            decoration: BoxDecoration(
                              color: const Color(0xFF111821),
                              borderRadius: BorderRadius.circular(20),
                              border:
                                  Border.all(color: const Color(0xFF263849)),
                            ),
                            child: ClipRRect(
                              borderRadius: BorderRadius.circular(12),
                              child: LinearProgressIndicator(
                                value: progress,
                                minHeight: 8,
                                backgroundColor: const Color(0xFF17232F),
                                valueColor: const AlwaysStoppedAnimation(
                                  Color(0xFF00D8C4),
                                ),
                              ),
                            ),
                          ),
                        ],
                      );
                    },
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
