// NEWDAYS: input abstraction (spec PHASE5 s7.1, wave 5.5).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

/**
 * Where the supporter's input goes. Calls come from Rust threads (MainService.rustPointerInput / rustKeyEventInput)
 * and must not block them.
 *
 * Only [InjectInputSink] implements it: upstream's accessibility InputService (InputMode.ACCESSIBILITY, dev) stays as
 * it is and handles every event NewdaysInput does not take (newdays/DEVIATIONS.md, wave 5.5: no stock code is moved).
 */
interface InputSink {
    /** A pointer event: [kind] 0 = touch, 1 = mouse (upstream's rustPointerInput), [mask] and position as sent. */
    fun pointer(kind: Int, mask: Int, x: Int, y: Int)

    /** A key event: the serialized hbb KeyEvent protobuf (upstream's rustKeyEventInput). */
    fun key(bytes: ByteArray)
}
