import 'package:flutter/material.dart';

class TvCard extends StatelessWidget {
  final Widget child;
  final EdgeInsetsGeometry padding;

  const TvCard(
      {super.key,
      required this.child,
      this.padding = const EdgeInsets.all(18)});

  @override
  Widget build(BuildContext context) {
    return Card(
        margin: EdgeInsets.zero,
        child: Padding(padding: padding, child: child));
  }
}
