package app.aaps.pump.aaruy.protocol

/**
 * AARUY wire opcodes (the `paramId` field of a frame).
 *
 * Read and write share the id space but live in separate frames (`type` 0 vs 1), so the same id can
 * appear in both tables. Reconstructed from the original driver's `AABleUtil` (see docs/aaruy/protocol.md).
 */
object AaruyCommands {

    // Frame types
    const val TYPE_READ = 0
    const val TYPE_WRITE = 1

    // Read requests (no payload)
    const val READ_BASIC_PARAM = 0
    const val READ_BASAL_SETTING_1 = 1
    const val READ_BASAL_SETTING_2 = 2
    const val READ_BASAL_SETTING_3 = 3
    const val READ_BOLUS_SETTING = 4
    const val READ_CURRENT_STATUS = 6
    const val READ_REAL_DATA = 15
    const val READ_SERIAL = 21

    // Write requests
    const val WRITE_SETUP_BASAL = 1
    const val WRITE_BOLUS = 4
    const val WRITE_SET_TIME = 5
    const val WRITE_START_BASAL = 7
    const val WRITE_TEMP_BASAL = 8
    const val WRITE_CANCEL_BOLUS = 9
    const val WRITE_ACTION = 10
    const val WRITE_CLEAR_ALL = 11
    const val WRITE_HISTORY = 13
    const val WRITE_CONFIRM_REPLY = 16
    const val WRITE_SET_CLOSED_MODE = 24
    const val WRITE_ENTER_DFU = -2
    const val WRITE_UNBIND = -3

    // Responses (pump -> app), carried in the same `opcode` field
    const val RESP_BASIC_PARAM = 0
    const val RESP_BASAL_INFO = 1
    const val RESP_BASAL_SETTING_2 = 2
    const val RESP_BASAL_SETTING_3 = 3
    const val RESP_BOLUS_SETTING = 4
    const val RESP_CURRENT_STATUS = 6
    const val RESP_ERROR = 12
    const val RESP_HISTORY_LOG = 14
    const val RESP_REAL_DATA = 15
    const val RESP_CONFIRM_WARN = 16
    const val RESP_REPORT_DEVICE = 17
    const val RESP_HISTORY_DAILY = 20
    const val RESP_SERIAL = 21
    const val RESP_CLOSED_MODE = 24

    // Action sub-commands (WRITE_ACTION)
    const val ACTION_CONTINUE_INJECT = 1
    const val ACTION_STOP_BASAL = 2
    const val ACTION_REPLACE_DEVICE = 3
    const val ACTION_NEEDLE_PUSH_AIR = 4
    const val ACTION_PUSH_POSITION = 5

    // History request kinds
    const val HISTORY_LOG = 0
    const val HISTORY_DAILY = 1
}
