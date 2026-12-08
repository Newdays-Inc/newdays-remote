// NEWDAYS: the report screen's link to the Kotlin side (spec PHASE5 s14.4). Dart never cleans or counts the text: the
// one implementation is the Kotlin ReportText (PHASE3 Appendix A), reached through this platform channel
// (ca.newdays.remote.report.ReportChannel). Failures never surface as errors: a check that fails keeps Send disabled;
// a send that fails keeps the form with the text and Send enabled (`failed`). "Saved" only when the Kotlin side says
// so, or after the 30 s timeout of a Send that reached it (it writes the report ahead before the hand-off). The text
// is never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
import 'dart:async';

import 'package:flutter/services.dart';

/// The result of `reportText.check`: the cleaned text, its UTF-16 length, its line count and the Appendix A result
/// (`accept`, `reject:empty`, `reject:too_long`, `reject:too_many_lines`; `unavailable` when the call failed).
class TextCheck {
  const TextCheck({
    required this.cleaned,
    required this.length,
    required this.lines,
    required this.result,
  });

  /// The channel could not be reached: Send stays disabled, the field refuses nothing.
  static const unavailable = TextCheck(
    cleaned: '',
    length: 0,
    lines: 1,
    result: 'unavailable',
  );

  final String cleaned;
  final int length;
  final int lines;
  final String result;

  bool get accepted => result == 'accept';

  /// Over 1000 UTF-16 code units or over 50 lines: the field refuses the edit.
  bool get overLimit =>
      result == 'reject:too_long' || result == 'reject:too_many_lines';
}

enum ReportOutcome {
  sent,
  saved,

  /// The Kotlin ReportText refused the text (cannot happen while Send is only enabled for an accepted check of the
  /// same text): nothing was stored, the screen stays on the form.
  invalid,

  /// Nothing stored and nothing handed off (the channel failed, or the Kotlin side could not store it): the screen
  /// stays on the form with the text and Send enabled. Never shown as "Saved".
  failed,
}

abstract class ReportApi {
  Future<TextCheck> check(String text);

  /// Steps 1-5 of s14.4 on the Kotlin side; never throws.
  Future<ReportOutcome> send(String text);

  /// Retry pending reports (the Support screen or the report screen opened). Never throws.
  Future<void> retryPending();
}

class ChannelReportApi implements ReportApi {
  const ChannelReportApi();

  static const MethodChannel channel =
      MethodChannel('ca.newdays.remote/report');

  /// The Kotlin side answers within about 10 s (one hand-off plus at most 10 s of status polling); a retry already
  /// running can delay it. Past this the screen shows "Saved": the call reached the Kotlin side, which writes the
  /// report ahead before anything else.
  static const Duration sendTimeout = Duration(seconds: 30);

  @override
  Future<TextCheck> check(String text) async {
    try {
      final r = await channel.invokeMapMethod<String, dynamic>(
        'reportText.check',
        text,
      );
      if (r == null) return TextCheck.unavailable;
      return TextCheck(
        cleaned: r['cleaned'] as String,
        length: r['length'] as int,
        lines: r['lines'] as int,
        result: r['result'] as String,
      );
    } catch (_) {
      return TextCheck.unavailable;
    }
  }

  @override
  Future<ReportOutcome> send(String text) async {
    try {
      final r = await channel
          .invokeMethod<String>('report.send', text)
          .timeout(sendTimeout);
      return switch (r) {
        'sent' => ReportOutcome.sent,
        'saved' => ReportOutcome.saved,
        'invalid' => ReportOutcome.invalid,
        _ => ReportOutcome.failed,
      };
    } on TimeoutException {
      return ReportOutcome.saved;
    } catch (_) {
      // PlatformException, MissingPluginException, a bad answer: nothing known to be stored.
      return ReportOutcome.failed;
    }
  }

  @override
  Future<void> retryPending() async {
    try {
      await channel.invokeMethod<void>('report.retry');
    } catch (_) {
      // Nothing to show: the next trigger retries.
    }
  }
}
