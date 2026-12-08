// NEWDAYS: Newdays theme for the pos flavor's Support app (spec PHASE5 s14.3).
// The colour values are also in newdays/config/branding.env and in the Kotlin NewdaysColors; CI checks they match.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
import 'package:flutter/material.dart';

class NewdaysColors {
  NewdaysColors._();

  /// Screen background.
  static const paper = Color(0xFFFFFBF6);

  /// Top of the background gradient (dawn-top -> paper), chat accents.
  static const dawnTop = Color(0xFFFDE7D6);

  /// Primary button fill.
  static const sun = Color(0xFFFFC24B);

  /// Primary button pressed/focused, focus ring.
  static const sunDeep = Color(0xFFC0850F);

  /// Main text, button text.
  static const ink = Color(0xFF0E2038);

  /// Secondary text, the AGPL line, counters.
  static const inkSoft = Color(0xFF46506A);

  /// Input hints only (e.g. a counter at its limit); never an error code or an error screen.
  static const coral = Color(0xFFFF5A4D);
}

ThemeData newdaysTheme() {
  final scheme =
      ColorScheme.fromSeed(
        seedColor: NewdaysColors.sun,
        brightness: Brightness.light,
      ).copyWith(
        primary: NewdaysColors.sun,
        onPrimary: NewdaysColors.ink,
        surface: NewdaysColors.paper,
        onSurface: NewdaysColors.ink,
        secondary: NewdaysColors.sunDeep,
      );
  return ThemeData(
    useMaterial3: true,
    colorScheme: scheme,
    scaffoldBackgroundColor: NewdaysColors.paper,
    textTheme: const TextTheme(
      bodyMedium: TextStyle(color: NewdaysColors.ink),
      bodySmall: TextStyle(color: NewdaysColors.inkSoft),
    ),
  );
}
