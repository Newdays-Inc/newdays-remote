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

/// True in the APK built with `flutter build apk --flavor pos` (Flutter passes the flavor as [appFlavor]).
bool get isNewdaysPos => appFlavor == 'pos';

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
