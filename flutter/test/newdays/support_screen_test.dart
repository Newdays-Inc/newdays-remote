// NEWDAYS: widget tests of the pos Support screen (spec PHASE5 s14.3, checklist row 24). Licence: AGPL-3.0.
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart' show rootBundle;
import 'package:flutter_hbb/newdays/report_api.dart';
import 'package:flutter_hbb/newdays/report_screen.dart';
import 'package:flutter_hbb/newdays/support_app.dart';
import 'package:flutter_hbb/newdays/support_screen.dart';
import 'package:flutter_hbb/newdays/theme.dart';
import 'package:flutter_svg/flutter_svg.dart';
import 'package:flutter_test/flutter_test.dart';

/// Counts the retries the Support screen triggers; the report screen is not under test here.
class _CountingApi implements ReportApi {
  int retries = 0;

  @override
  Future<TextCheck> check(String text) async => TextCheck.unavailable;

  @override
  Future<ReportOutcome> send(String text) async => ReportOutcome.saved;

  @override
  Future<void> retryPending() async => retries++;
}

void main() {
  Future<void> pumpScreen(
    WidgetTester tester, {
    VoidCallback? onReport,
    ReportApi? api,
  }) async {
    await tester.binding.setSurfaceSize(const Size(1920, 1080));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    await tester.pumpWidget(
      MaterialApp(
        theme: newdaysTheme(),
        home: SupportScreen(
          onReportIssue: onReport,
          api: api ?? _CountingApi(),
        ),
      ),
    );
    await tester.pump();
  }

  testWidgets('one primary button, the intro, the logo and the AGPL line', (
    tester,
  ) async {
    await pumpScreen(tester);
    expect(find.text('Report an issue'), findsOneWidget);
    expect(find.byType(ElevatedButton), findsOneWidget);
    expect(find.text('Need help? Tell us what is wrong.'), findsOneWidget);
    expect(find.byType(SvgPicture), findsOneWidget);
    expect(
      find.text(
        'Based on RustDesk, AGPL-3.0, source: github.com/Newdays-Inc/newdays-remote',
      ),
      findsOneWidget,
    );
  });

  testWidgets('nothing of the stock screen: no title, toggles, ID or menus', (
    tester,
  ) async {
    await pumpScreen(tester);
    expect(find.byType(AppBar), findsNothing);
    expect(find.byType(Switch), findsNothing);
    expect(find.byType(Checkbox), findsNothing);
    expect(find.byType(TextField), findsNothing);
    expect(find.byType(PopupMenuButton), findsNothing);
    expect(find.byType(IconButton), findsNothing);
    expect(find.text('RustDesk'), findsNothing);
    // "RustDesk" appears only inside the AGPL line.
    final texts = tester
        .widgetList<Text>(find.byType(Text))
        .map((t) => t.data ?? '')
        .where((s) => s.contains('RustDesk'))
        .toList();
    expect(texts, [kSourceNotice]);
    for (final word in ['ID', 'Password', 'Start', 'Stop', 'Settings']) {
      expect(find.textContaining(word), findsNothing, reason: word);
    }
  });

  testWidgets('button: sun fill, ink bold text, at least 280 x 56', (
    tester,
  ) async {
    await pumpScreen(tester);
    final size = tester.getSize(find.byType(ElevatedButton));
    expect(size.width, greaterThanOrEqualTo(280));
    expect(size.height, greaterThanOrEqualTo(56));
    final style = tester
        .widget<ElevatedButton>(find.byType(ElevatedButton))
        .style!;
    expect(style.backgroundColor!.resolve({}), NewdaysColors.sun);
    expect(
      style.backgroundColor!.resolve({WidgetState.pressed}),
      NewdaysColors.sunDeep,
    );
    expect(
      style.backgroundColor!.resolve({WidgetState.focused}),
      NewdaysColors.sunDeep,
    );
    expect(style.foregroundColor!.resolve({}), NewdaysColors.ink);
    expect(style.textStyle!.resolve({})!.fontWeight, FontWeight.bold);
  });

  testWidgets('button calls the report callback; opens the report screen by default', (
    tester,
  ) async {
    var pressed = 0;
    await pumpScreen(tester, onReport: () => pressed++);
    await tester.tap(find.text('Report an issue'));
    expect(pressed, 1);

    await pumpScreen(tester);
    await tester.tap(find.text('Report an issue'));
    await tester.pumpAndSettle();
    expect(find.byType(ReportScreen), findsOneWidget);
    expect(find.text('What is wrong? A few words are enough.'), findsOneWidget);
  });

  testWidgets('opening the Support screen retries pending reports, and coming back to the front', (
    tester,
  ) async {
    final api = _CountingApi();
    await pumpScreen(tester, api: api);
    expect(api.retries, 1);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    expect(api.retries, 1);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    expect(api.retries, 2);
  });

  testWidgets('paper background and the AGPL line in ink-soft, 12', (
    tester,
  ) async {
    await pumpScreen(tester);
    final scaffold = tester.widget<Scaffold>(find.byType(Scaffold));
    expect(scaffold.backgroundColor, NewdaysColors.paper);
    final notice = tester.widget<Text>(find.text(kSourceNotice));
    expect(notice.style!.fontSize, 12);
    expect(notice.style!.color, NewdaysColors.inkSoft);
  });

  testWidgets('app shell: Newdays Support title, light theme', (tester) async {
    await tester.pumpWidget(const NewdaysSupportApp());
    final app = tester.widget<MaterialApp>(find.byType(MaterialApp));
    expect(app.title, 'Newdays Support');
    expect(app.theme!.scaffoldBackgroundColor, NewdaysColors.paper);
    expect(find.byType(SupportScreen), findsOneWidget);
  });

  test('flavor flag is off in tests (no --flavor, no dart-define)', () {
    expect(kNewdaysPosDefine, isFalse);
    expect(isNewdaysPos, isFalse);
  });

  test(
    'logo asset is bundled, parses and is outlined (no font-dependent text)',
    () async {
      TestWidgetsFlutterBinding.ensureInitialized();
      // Through the asset bundle, so a missing pubspec entry or file fails too.
      final svg = await rootBundle.loadString(kNewdaysLogoAsset);
      expect(svg, contains('<svg'));
      expect(
        svg,
        isNot(contains('<text')),
        reason: 'wordmark must be paths: <text> renders with the device font',
      );
      expect(svg, isNot(contains('<tspan')));
      expect(
        RegExp('<path ').allMatches(svg).length,
        greaterThanOrEqualTo(3),
        reason: 'sun arc + "new" + "days"',
      );
      // The wordmark colours of the website: ink "new", coral "days".
      expect(svg, contains('fill="#0E2038"'));
      expect(svg, contains('fill="#FF5A4D"'));
      // flutter_svg can parse it (a broken file throws here).
      final loader = SvgStringLoader(svg);
      final info = await vg.loadPicture(loader, null);
      expect(info.size.width, greaterThan(0));
      info.picture.dispose();
    },
  );

  test('colours match the spec and newdays/config/branding.env', () {
    expect(NewdaysColors.paper, const Color(0xFFFFFBF6));
    expect(NewdaysColors.dawnTop, const Color(0xFFFDE7D6));
    expect(NewdaysColors.sun, const Color(0xFFFFC24B));
    expect(NewdaysColors.sunDeep, const Color(0xFFC0850F));
    expect(NewdaysColors.ink, const Color(0xFF0E2038));
    expect(NewdaysColors.inkSoft, const Color(0xFF46506A));
    expect(NewdaysColors.coral, const Color(0xFFFF5A4D));
    // branding.env holds the same values (the file the spec names as their source).
    final env = File('../newdays/config/branding.env').readAsStringSync();
    String value(String key) => RegExp(
      '^$key="?(#[0-9A-Fa-f]{6})"?',
      multiLine: true,
    ).firstMatch(env)!.group(1)!.toUpperCase();
    String hex(Color c) =>
        '#${(c.value & 0xFFFFFF).toRadixString(16).padLeft(6, '0').toUpperCase()}';
    expect(value('COLOR_PAPER'), hex(NewdaysColors.paper));
    expect(value('COLOR_DAWN_TOP'), hex(NewdaysColors.dawnTop));
    expect(value('COLOR_SUN'), hex(NewdaysColors.sun));
    expect(value('COLOR_SUN_DEEP'), hex(NewdaysColors.sunDeep));
    expect(value('COLOR_INK'), hex(NewdaysColors.ink));
    expect(value('COLOR_INK_SOFT'), hex(NewdaysColors.inkSoft));
    expect(value('COLOR_CORAL'), hex(NewdaysColors.coral));
  });
}
