// NEWDAYS: the Support screen, the pos flavor's only main screen (spec PHASE5 s14.3).
// Not shown anywhere: a "RustDesk" title or logo, permission toggles, a start/stop button, the RustDesk ID or
// password, a settings menu, a connection list. Back on this screen closes the activity; the service keeps running.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
import 'package:flutter/material.dart';
import 'package:flutter_svg/flutter_svg.dart';

import 'report_api.dart';
import 'report_screen.dart';
import 'theme.dart';

/// Logo asset. PLACEHOLDER until the owner supplies the final file (spec s14.3, open question 1): today it is the
/// lowercase "newdays" wordmark with the sun, extracted from the website's footer logo (inline SVG). To swap it,
/// replace flutter/assets/newdays_logo.svg (keep the name) or change this constant.
const String kNewdaysLogoAsset = 'assets/newdays_logo.svg';

/// Placeholder copy (spec s14.3, open question 2).
const String kSupportIntro = 'Need help? Tell us what is wrong.';
const String kReportIssueLabel = 'Report an issue';

/// AGPL-3.0 notice (spec s3.5 text; plain text, not a link).
const String kSourceNotice =
    'Based on RustDesk, AGPL-3.0, source: github.com/Newdays-Inc/newdays-remote';

class SupportScreen extends StatefulWidget {
  const SupportScreen({super.key, this.onReportIssue, this.api});

  /// Replaces the default action (open the report screen, spec s14.4); tests only.
  final VoidCallback? onReportIssue;

  /// Null = the platform channel (ChannelReportApi).
  final ReportApi? api;

  @override
  State<SupportScreen> createState() => _SupportScreenState();
}

/// Opening this screen retries pending reports (s14.4 "Pending hand-offs"): when it is first shown and whenever the
/// app comes back to the front.
class _SupportScreenState extends State<SupportScreen>
    with WidgetsBindingObserver {
  late final ReportApi _api = widget.api ?? const ChannelReportApi();

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _api.retryPending();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _api.retryPending();
  }

  void _openReport() {
    Navigator.of(
      context,
    ).push(MaterialPageRoute<void>(builder: (_) => ReportScreen(api: _api)));
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: NewdaysColors.paper,
      body: DecoratedBox(
        decoration: const BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [NewdaysColors.dawnTop, NewdaysColors.paper],
            stops: [0.0, 0.6],
          ),
        ),
        child: SafeArea(
          child: Column(
            children: [
              Expanded(
                child: Center(
                  child: SingleChildScrollView(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 24,
                      vertical: 32,
                    ),
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 560),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          SvgPicture.asset(
                            kNewdaysLogoAsset,
                            height: 48,
                            semanticsLabel: 'Newdays',
                          ),
                          const SizedBox(height: 28),
                          const Text(
                            kSupportIntro,
                            textAlign: TextAlign.center,
                            style: TextStyle(
                              fontSize: 20,
                              color: NewdaysColors.ink,
                            ),
                          ),
                          const SizedBox(height: 32),
                          ReportIssueButton(
                            onPressed: widget.onReportIssue ?? _openReport,
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
              ),
              const Padding(
                padding: EdgeInsets.fromLTRB(16, 8, 16, 12),
                child: Text(
                  kSourceNotice,
                  textAlign: TextAlign.center,
                  style: TextStyle(fontSize: 12, color: NewdaysColors.inkSoft),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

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
