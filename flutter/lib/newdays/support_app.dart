// NEWDAYS: entry of the pos flavor's UI, the Newdays Support app (spec PHASE5 s14).
//
// main.dart's runMobileApp() returns into runNewdaysSupportApp() when the APK was built with `--flavor pos`, before
// any upstream start-up code runs. The pos UI therefore never initialises the Rust core in Dart (no event stream):
// no upstream dialog, toast, permission request, update check or chat page can appear (s14.2). The service, the
// server and the chat window are started and owned by the Kotlin side (ca.newdays.remote.PosService).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
import 'package:flutter/material.dart';
import 'package:flutter/services.dart' show appFlavor;

import 'support_screen.dart';
import 'theme.dart';

/// Compile-time signal: CI builds the pos APK with `--dart-define=NEWDAYS_POS=true` as well as `--flavor pos`.
const bool kNewdaysPosDefine = bool.fromEnvironment('NEWDAYS_POS');

/// True in the pos APK. Two independent signals, either is enough: the dart-define above, and the flavor Flutter
/// passes at runtime as [appFlavor] (`flutter build apk --flavor pos`).
bool get isNewdaysPos => kNewdaysPosDefine || appFlavor == 'pos';

Future<void> runNewdaysSupportApp() async {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const NewdaysSupportApp());
}

class NewdaysSupportApp extends StatelessWidget {
  const NewdaysSupportApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Newdays Support',
      debugShowCheckedModeBanner: false,
      theme: newdaysTheme(),
      themeMode: ThemeMode.light,
      home: const SupportScreen(),
    );
  }
}
