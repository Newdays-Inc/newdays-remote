// NEWDAYS: the "Report an issue" screen (spec PHASE5 s14.4). Title, one multi-line field, a counter "n / 1000", Send
// and Cancel; after Send a check mark in sun, ONE text ("Sent" or "Saved, will send when online") and Done. Nothing
// else: no device data, no screenshot, no attachment, never an error code or technical text.
// Every limit comes from the Kotlin ReportText through the platform channel (report_api.dart): the counter shows the
// cleaned length, an edit that makes the text too long (1000 UTF-16 code units) or too many lines (50) is refused,
// and Send is enabled only while the CURRENT text is accepted (not empty after cleaning).
// Opened from the Support screen (pos) and, in the dev flavor, from a link on the Share screen (harness tests).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
import 'package:flutter/material.dart';

import 'report_api.dart';
import 'primary_button.dart';
import 'theme.dart';

/// Placeholder copy (spec s14.4, open question 2).
const String kReportTitle = 'Report an issue';
const String kReportHint = 'What is wrong? A few words are enough.';
const String kSendLabel = 'Send';
const String kCancelLabel = 'Cancel';
const String kDoneLabel = 'Done';
const String kSentText = 'Sent';
const String kSavedText = 'Saved, will send when online';

/// The counter's limit (Appendix A; the Kotlin ReportText enforces it, this is only the label).
const int kReportMaxLength = 1000;

class ReportScreen extends StatefulWidget {
  const ReportScreen({super.key, this.api});

  /// Null = the platform channel (ChannelReportApi).
  final ReportApi? api;

  @override
  State<ReportScreen> createState() => _ReportScreenState();
}

class _ReportScreenState extends State<ReportScreen> {
  late final ReportApi _api = widget.api ?? const ChannelReportApi();
  final _controller = TextEditingController();
  final _focus = FocusNode();

  /// The newest value ReportText found within the limits (an edit past them is reverted to it), its check and the
  /// sequence number of that check. Updated by every within-limits answer newer than it, even one that is no longer
  /// current (typing ran ahead of the channel): so a refused edit falls back to the last good text, not an older one.
  TextEditingValue _accepted = TextEditingValue.empty;
  TextCheck? _acceptedCheck;
  int _acceptedSeq = 0;

  /// The check of [_checkedText]; Send needs it to be the current text.
  TextCheck? _check;
  String? _checkedText;

  /// Numbers every text change; an answer for an older number than [_seq] is stale (it never sets the counter/Send).
  int _seq = 0;

  bool _sending = false;
  ReportOutcome? _outcome;

  @override
  void initState() {
    super.initState();
    _controller.addListener(_onChanged);
    _api.retryPending();
  }

  @override
  void dispose() {
    _controller.removeListener(_onChanged);
    _controller.dispose();
    _focus.dispose();
    super.dispose();
  }

  Future<void> _onChanged() async {
    final value = _controller.value;
    if (value.text == _accepted.text) {
      // Back on the accepted text (a selection change, a revert, or typed back): any check still in flight is stale.
      _acceptedSeq = ++_seq; // older answers in flight may no longer replace it
      _accepted = value;
      if (_checkedText != value.text) {
        setState(() {
          _check = _acceptedCheck;
          _checkedText = value.text;
        });
      }
      return;
    }
    final seq = ++_seq;
    final check = await _api.check(value.text);
    if (!mounted) return;
    if (!check.overLimit && seq > _acceptedSeq) {
      _accepted = value;
      _acceptedCheck = check;
      _acceptedSeq = seq;
    }
    if (seq != _seq) return; // stale: a newer change is being checked
    if (check.overLimit) {
      // Refused: the field goes back to the last accepted value (the listener then restores its check).
      _controller.value = _accepted;
      return;
    }
    setState(() {
      _check = check;
      _checkedText = value.text;
    });
  }

  bool get _canSend =>
      !_sending &&
      _check != null &&
      _check!.accepted &&
      _checkedText == _controller.text;

  Future<void> _send() async {
    if (!_canSend) return;
    setState(() => _sending = true);
    final outcome = await _api.send(_controller.text);
    if (!mounted) return;
    setState(() {
      _sending = false;
      // invalid / failed: back on the form with the text, Send enabled again (never "Saved" for nothing stored).
      if (outcome == ReportOutcome.sent || outcome == ReportOutcome.saved) {
        _outcome = outcome;
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    return Theme(
      data: newdaysTheme(),
      child: Scaffold(
        backgroundColor: NewdaysColors.paper,
        body: SafeArea(
          child: Center(
            child: SingleChildScrollView(
              padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 32),
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 560),
                child: _outcome == null ? _form() : _result(_outcome!),
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _form() {
    final length = _check?.length ?? 0;
    final atLimit = length >= kReportMaxLength;
    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const Text(
          kReportTitle,
          textAlign: TextAlign.center,
          style: TextStyle(
            fontSize: 24,
            fontWeight: FontWeight.bold,
            color: NewdaysColors.ink,
          ),
        ),
        const SizedBox(height: 24),
        TextField(
          key: const Key('report-field'),
          controller: _controller,
          focusNode: _focus,
          autofocus: true,
          enabled: !_sending,
          minLines: 5,
          maxLines: 10,
          keyboardType: TextInputType.multiline,
          textCapitalization: TextCapitalization.sentences,
          style: const TextStyle(fontSize: 18, color: NewdaysColors.ink),
          cursorColor: NewdaysColors.sunDeep,
          decoration: InputDecoration(
            hintText: kReportHint,
            hintStyle: const TextStyle(color: NewdaysColors.inkSoft),
            filled: true,
            fillColor: Colors.white,
            border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
            focusedBorder: OutlineInputBorder(
              borderRadius: BorderRadius.circular(12),
              borderSide: const BorderSide(
                color: NewdaysColors.sunDeep,
                width: 2,
              ),
            ),
          ),
        ),
        const SizedBox(height: 8),
        Text(
          '$length / $kReportMaxLength',
          key: const Key('report-counter'),
          textAlign: TextAlign.right,
          style: TextStyle(
            fontSize: 14,
            color: atLimit ? NewdaysColors.coral : NewdaysColors.inkSoft,
          ),
        ),
        const SizedBox(height: 24),
        Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            TextButton(
              onPressed: _sending ? null : () => Navigator.of(context).pop(),
              style: TextButton.styleFrom(
                foregroundColor: NewdaysColors.ink,
                minimumSize: const Size(120, 56),
                textStyle: const TextStyle(fontSize: 18),
              ),
              child: const Text(kCancelLabel),
            ),
            const SizedBox(width: 16),
            _sending
                ? const SizedBox(
                    width: 280,
                    height: 56,
                    child: Center(
                      child: SizedBox(
                        width: 28,
                        height: 28,
                        child: CircularProgressIndicator(
                          color: NewdaysColors.sunDeep,
                          strokeWidth: 3,
                        ),
                      ),
                    ),
                  )
                : ReportIssueButton(
                    label: kSendLabel,
                    onPressed: _canSend ? _send : null,
                  ),
          ],
        ),
      ],
    );
  }

  Widget _result(ReportOutcome outcome) {
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        const Icon(
          Icons.check_circle_rounded,
          key: Key('report-check'),
          size: 72,
          color: NewdaysColors.sun,
        ),
        const SizedBox(height: 20),
        Text(
          outcome == ReportOutcome.sent ? kSentText : kSavedText,
          textAlign: TextAlign.center,
          style: const TextStyle(fontSize: 22, color: NewdaysColors.ink),
        ),
        const SizedBox(height: 32),
        ReportIssueButton(
          label: kDoneLabel,
          onPressed: () => Navigator.of(context).pop(),
        ),
      ],
    );
  }
}
