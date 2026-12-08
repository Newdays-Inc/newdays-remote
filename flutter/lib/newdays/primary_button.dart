// NEWDAYS: the one primary button of the Newdays screens (spec PHASE5 s14.3, s14.4): the Support screen's "Report an
// issue", the report screen's Send and Done. Its own file so support_screen.dart and report_screen.dart do not import
// each other.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
import 'package:flutter/material.dart';

import 'theme.dart';

/// Placeholder copy (spec s14.3, open question 2).
const String kReportIssueLabel = 'Report an issue';

/// The one primary button: sun fill, ink bold text, at least 56 x 280 dp, rounded; sun-deep when pressed or focused.
/// Also the report screen's Send and Done (s14.4: "Send (primary)"); faded while disabled.
class ReportIssueButton extends StatelessWidget {
  const ReportIssueButton({
    super.key,
    required this.onPressed,
    this.label = kReportIssueLabel,
  });

  /// Null = disabled (Send while the message is empty after cleaning).
  final VoidCallback? onPressed;
  final String label;

  @override
  Widget build(BuildContext context) {
    return ElevatedButton(
      onPressed: onPressed,
      style: ButtonStyle(
        minimumSize: const WidgetStatePropertyAll(Size(280, 56)),
        padding: const WidgetStatePropertyAll(
          EdgeInsets.symmetric(horizontal: 32, vertical: 16),
        ),
        elevation: const WidgetStatePropertyAll(0),
        shape: WidgetStatePropertyAll(
          RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        ),
        foregroundColor: WidgetStateProperty.resolveWith(
          (states) => states.contains(WidgetState.disabled)
              ? NewdaysColors.inkSoft
              : NewdaysColors.ink,
        ),
        overlayColor: const WidgetStatePropertyAll(Colors.transparent),
        backgroundColor: WidgetStateProperty.resolveWith(
          (states) => states.contains(WidgetState.disabled)
              ? NewdaysColors.sun.withAlpha(0x59)
              : states.contains(WidgetState.pressed) ||
                      states.contains(WidgetState.focused)
                  ? NewdaysColors.sunDeep
                  : NewdaysColors.sun,
        ),
        side: WidgetStateProperty.resolveWith(
          (states) => states.contains(WidgetState.focused)
              ? const BorderSide(color: NewdaysColors.sunDeep, width: 2)
              : BorderSide.none,
        ),
        textStyle: const WidgetStatePropertyAll(
          TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
        ),
      ),
      child: Text(label),
    );
  }
}
