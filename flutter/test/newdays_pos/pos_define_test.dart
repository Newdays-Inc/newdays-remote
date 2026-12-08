// NEWDAYS: run ONLY with `flutter test --dart-define=NEWDAYS_POS=true test/newdays_pos` (CI does): proves the pos
// dart-define reaches isNewdaysPos. Licence: AGPL-3.0.
import 'package:flutter_hbb/newdays/support_app.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('the pos dart-define turns the Support app on', () {
    expect(
      kNewdaysPosDefine,
      isTrue,
      reason: 'run with --dart-define=NEWDAYS_POS=true',
    );
    expect(isNewdaysPos, isTrue);
  });
}
