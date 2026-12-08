// NEWDAYS: widget tests of the report screen (spec PHASE5 s14.4; checklist rows 26a, 28, 29). The Kotlin ReportText
// is the one implementation (JUnit ReportTextTest runs the golden vectors); here a fake api answers like it, so the
// tests prove the screen uses ONLY the api's answers: counter, refused edits, Send enabled, result texts.
// Licence: AGPL-3.0.
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_hbb/newdays/report_api.dart';
import 'package:flutter_hbb/newdays/report_screen.dart';
import 'package:flutter_hbb/newdays/support_screen.dart';
import 'package:flutter_hbb/newdays/theme.dart';
import 'package:flutter_test/flutter_test.dart';

/// Answers like the Kotlin ReportText for plain test input (trim spaces/LF, length, lines). Not a Dart cleaner: test
/// inputs only contain characters the trim covers.
class FakeReportApi implements ReportApi {
  final checks = <String>[];
  final sent = <String>[];
  int retries = 0;
  Completer<ReportOutcome>? sendResult;
  ReportOutcome outcome = ReportOutcome.saved;

  @override
  Future<TextCheck> check(String text) async {
    checks.add(text);
    var cleaned = text;
    while (cleaned.isNotEmpty &&
        (cleaned.startsWith(' ') || cleaned.startsWith('\n'))) {
      cleaned = cleaned.substring(1);
    }
    while (cleaned.isNotEmpty &&
        (cleaned.endsWith(' ') || cleaned.endsWith('\n'))) {
      cleaned = cleaned.substring(0, cleaned.length - 1);
    }
    final lines = 1 + '\n'.allMatches(cleaned).length;
    final result = cleaned.isEmpty
        ? 'reject:empty'
        : cleaned.length > 1000
            ? 'reject:too_long'
            : lines > 50
                ? 'reject:too_many_lines'
                : 'accept';
    return TextCheck(
      cleaned: cleaned,
      length: cleaned.length,
      lines: lines,
      result: result,
    );
  }

  @override
  Future<ReportOutcome> send(String text) {
    sent.add(text);
    return sendResult?.future ?? Future.value(outcome);
  }

  @override
  Future<void> retryPending() async => retries++;
}

void main() {
  late FakeReportApi api;

  setUp(() => api = FakeReportApi());

  Future<void> pumpReport(WidgetTester tester) async {
    await tester.binding.setSurfaceSize(const Size(1920, 1080));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(
      MaterialApp(
        theme: newdaysTheme(),
        home: Builder(
          builder: (context) => Scaffold(
            body: Center(
              child: TextButton(
                onPressed: () => Navigator.of(context).push(
                  MaterialPageRoute<void>(
                    builder: (_) => ReportScreen(api: api),
                  ),
                ),
                child: const Text('open'),
              ),
            ),
          ),
        ),
      ),
    );
    await tester.tap(find.text('open'));
    await tester.pumpAndSettle();
  }

  Finder sendButton() => find.widgetWithText(ReportIssueButton, kSendLabel);

  bool sendEnabled(WidgetTester tester) =>
      tester.widget<ReportIssueButton>(sendButton()).onPressed != null;

  String counter(WidgetTester tester) =>
      tester.widget<Text>(find.byKey(const Key('report-counter'))).data!;

  Future<void> type(WidgetTester tester, String text) async {
    await tester.enterText(find.byKey(const Key('report-field')), text);
    await tester.pumpAndSettle();
  }

  String fieldText(WidgetTester tester) => tester
      .widget<TextField>(find.byKey(const Key('report-field')))
      .controller!
      .text;

  testWidgets('title, field with hint, counter, Send and Cancel; nothing else',
      (
    tester,
  ) async {
    await pumpReport(tester);
    expect(find.text('Report an issue'), findsOneWidget);
    expect(find.text('What is wrong? A few words are enough.'), findsOneWidget);
    expect(counter(tester), '0 / 1000');
    expect(sendButton(), findsOneWidget);
    expect(find.widgetWithText(TextButton, 'Cancel'), findsOneWidget);
    expect(find.byType(TextField), findsOneWidget);
    // No device data, screenshot or attachment.
    expect(find.byType(Image), findsNothing);
    expect(find.byType(Checkbox), findsNothing);
    expect(find.byType(Switch), findsNothing);
    for (final word in ['ID', 'Serial', 'Screenshot', 'Attach', 'RustDesk']) {
      expect(find.textContaining(word), findsNothing, reason: word);
    }
  });

  testWidgets('opening the report screen retries pending reports',
      (tester) async {
    await pumpReport(tester);
    expect(api.retries, 1);
  });

  testWidgets('Send disabled while empty or whitespace only; enabled for text',
      (
    tester,
  ) async {
    await pumpReport(tester);
    expect(sendEnabled(tester), isFalse);
    await type(tester, '   \n  ');
    expect(sendEnabled(tester), isFalse);
    expect(counter(tester), '0 / 1000');
    await type(tester, '  Card reader offline ');
    expect(sendEnabled(tester), isTrue);
    // The counter is the CLEANED length the api reports.
    expect(counter(tester), '19 / 1000');
    await type(tester, '');
    expect(sendEnabled(tester), isFalse);
  });

  testWidgets('every check goes through the api (no cleaning in Dart)',
      (tester) async {
    await pumpReport(tester);
    await type(tester, 'abc');
    expect(api.checks, ['abc']);
  });

  testWidgets('counter in ink-soft, coral at the limit of 1000',
      (tester) async {
    await pumpReport(tester);
    Color color() => tester
        .widget<Text>(find.byKey(const Key('report-counter')))
        .style!
        .color!;
    await type(tester, 'a' * 999);
    expect(counter(tester), '999 / 1000');
    expect(color(), NewdaysColors.inkSoft);
    await type(tester, 'a' * 1000);
    expect(counter(tester), '1000 / 1000');
    expect(color(), NewdaysColors.coral);
    expect(sendEnabled(tester), isTrue);
  });

  testWidgets(
      'an edit past 1000 units is refused: the field keeps the last accepted text',
      (
    tester,
  ) async {
    await pumpReport(tester);
    await type(tester, 'a' * 1000);
    await type(tester, '${'a' * 1000}b');
    expect(fieldText(tester), 'a' * 1000);
    expect(counter(tester), '1000 / 1000');
    expect(sendEnabled(tester), isTrue);
  });

  testWidgets('the 51st line is refused in the field', (tester) async {
    await pumpReport(tester);
    final fifty = List.filled(50, 'x').join('\n');
    await type(tester, fifty);
    expect(fieldText(tester), fifty);
    await type(tester, '$fifty\ny');
    expect(fieldText(tester), fifty);
    expect(sendEnabled(tester), isTrue);
  });

  testWidgets('Send -> Sent: check mark in sun, one text, Done goes back', (
    tester,
  ) async {
    api.outcome = ReportOutcome.sent;
    await pumpReport(tester);
    await type(tester, 'Printer jams');
    await tester.tap(sendButton());
    await tester.pumpAndSettle();
    expect(api.sent, ['Printer jams']);
    expect(find.text('Sent'), findsOneWidget);
    expect(find.text('Saved, will send when online'), findsNothing);
    final icon = tester.widget<Icon>(find.byKey(const Key('report-check')));
    expect(icon.color, NewdaysColors.sun);
    expect(find.byType(TextField), findsNothing);
    await tester.tap(find.widgetWithText(ReportIssueButton, 'Done'));
    await tester.pumpAndSettle();
    expect(find.byType(ReportScreen), findsNothing);
    expect(find.text('open'), findsOneWidget);
  });

  testWidgets('Send -> Saved, will send when online', (tester) async {
    api.outcome = ReportOutcome.saved;
    await pumpReport(tester);
    await type(tester, 'No network');
    await tester.tap(sendButton());
    await tester.pumpAndSettle();
    expect(find.text('Saved, will send when online'), findsOneWidget);
    expect(find.text('Sent'), findsNothing);
  });

  testWidgets('while sending: field and buttons locked, one send only',
      (tester) async {
    api.sendResult = Completer<ReportOutcome>();
    await pumpReport(tester);
    await type(tester, 'Slow');
    await tester.tap(sendButton());
    await tester.pump();
    expect(find.byType(CircularProgressIndicator), findsOneWidget);
    expect(
      tester.widget<TextField>(find.byKey(const Key('report-field'))).enabled,
      isFalse,
    );
    expect(
      tester
          .widget<TextButton>(find.widgetWithText(TextButton, 'Cancel'))
          .onPressed,
      isNull,
    );
    api.sendResult!.complete(ReportOutcome.sent);
    await tester.pumpAndSettle();
    expect(api.sent.length, 1);
    expect(find.text('Sent'), findsOneWidget);
  });

  testWidgets('invalid answer: back on the form, nothing shown',
      (tester) async {
    api.outcome = ReportOutcome.invalid;
    await pumpReport(tester);
    await type(tester, 'x');
    await tester.tap(sendButton());
    await tester.pumpAndSettle();
    expect(find.byType(TextField), findsOneWidget);
    expect(find.text('Sent'), findsNothing);
    expect(find.text('Saved, will send when online'), findsNothing);
  });

  testWidgets('Cancel goes back without sending', (tester) async {
    await pumpReport(tester);
    await type(tester, 'never mind');
    await tester.tap(find.widgetWithText(TextButton, 'Cancel'));
    await tester.pumpAndSettle();
    expect(find.byType(ReportScreen), findsNothing);
    expect(api.sent, isEmpty);
  });

  group('ChannelReportApi', () {
    TestWidgetsFlutterBinding.ensureInitialized();
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    const channel = ChannelReportApi.channel;

    tearDown(() => messenger.setMockMethodCallHandler(channel, null));

    test('reportText.check and report.send map the Kotlin answers', () async {
      final calls = <MethodCall>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        switch (call.method) {
          case 'reportText.check':
            return {
              'cleaned': 'a\nb',
              'length': 3,
              'lines': 2,
              'result': 'accept'
            };
          case 'report.send':
            return 'sent';
          case 'report.retry':
            return null;
        }
        return null;
      });
      const api = ChannelReportApi();
      final c = await api.check(' a\r\nb ');
      expect(c.cleaned, 'a\nb');
      expect(c.length, 3);
      expect(c.lines, 2);
      expect(c.accepted, isTrue);
      expect(await api.send('a\nb'), ReportOutcome.sent);
      await api.retryPending();
      expect(calls.map((c) => c.method),
          ['reportText.check', 'report.send', 'report.retry']);
      expect(calls.first.arguments, ' a\r\nb ');
    });

    test('limits and outcomes', () async {
      var answer = 'reject:too_many_lines';
      var sendAnswer = 'saved';
      messenger.setMockMethodCallHandler(channel, (call) async {
        if (call.method == 'report.send') return sendAnswer;
        return {'cleaned': 'x', 'length': 1, 'lines': 51, 'result': answer};
      });
      const api = ChannelReportApi();
      expect((await api.check('x')).overLimit, isTrue);
      answer = 'reject:too_long';
      expect((await api.check('x')).overLimit, isTrue);
      answer = 'reject:empty';
      final empty = await api.check('x');
      expect(empty.overLimit, isFalse);
      expect(empty.accepted, isFalse);
      expect(await api.send('x'), ReportOutcome.saved);
      sendAnswer = 'invalid';
      expect(await api.send('x'), ReportOutcome.invalid);
    });

    test('failures never surface: check unavailable, send saved', () async {
      messenger.setMockMethodCallHandler(channel, (call) async {
        throw PlatformException(code: 'boom', message: 'stack trace here');
      });
      const api = ChannelReportApi();
      final c = await api.check('x');
      expect(c.accepted, isFalse);
      expect(c.overLimit, isFalse);
      expect(await api.send('x'), ReportOutcome.saved);
      await api.retryPending();
    });

    test('no handler at all (MissingPluginException) is handled too', () async {
      const api = ChannelReportApi();
      expect((await api.check('x')).result, 'unavailable');
      expect(await api.send('x'), ReportOutcome.saved);
    });
  });
}
