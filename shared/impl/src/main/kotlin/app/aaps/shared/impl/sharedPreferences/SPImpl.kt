package app.aaps.shared.impl.sharedPreferences

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.utils.SafeParse
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SPImpl @Inject constructor(
    private val sharedPreferences: SharedPreferences,
    private val context: Context
) : SP {

    @SuppressLint("ApplySharedPref")
    override fun edit(commit: Boolean, block: SP.Editor.() -> Unit) {
        val spEdit = sharedPreferences.edit()

        val edit = object : SP.Editor {
            override fun clear() {
                spEdit.clear()
            }

            override fun remove(@StringRes resourceID: Int) {
                spEdit.remove(context.getString(resourceID))
            }

            override fun remove(key: String) {
                spEdit.remove(key)
            }

            override fun putBoolean(key: String, value: Boolean) {
                spEdit.putBoolean(key, value)
            }

            override fun putBoolean(@StringRes resourceID: Int, value: Boolean) {
                spEdit.putBoolean(context.getString(resourceID), value)
            }

            override fun putDouble(key: String, value: Double) {
                spEdit.putString(key, value.toString())
            }

            override fun putDouble(@StringRes resourceID: Int, value: Double) {
                spEdit.putString(context.getString(resourceID), value.toString())
            }

            override fun putLong(key: String, value: Long) {
                spEdit.putLong(key, value)
            }

            override fun putLong(@StringRes resourceID: Int, value: Long) {
                spEdit.putLong(context.getString(resourceID), value)
            }

            override fun putInt(key: String, value: Int) {
                spEdit.putInt(key, value)
            }

            override fun putInt(@StringRes resourceID: Int, value: Int) {
                spEdit.putInt(context.getString(resourceID), value)
            }

            override fun putString(key: String, value: String) {
                spEdit.putString(key, value)
            }

            override fun putString(@StringRes resourceID: Int, value: String) {
                spEdit.putString(context.getString(resourceID), value)
            }
        }

        block(edit)

        if (commit)
            spEdit.commit()
        else
            spEdit.apply()
    }

    override fun getAll(): Map<String, *> = sharedPreferences.all

    override fun clear() = sharedPreferences.edit().clear().apply()

    override fun contains(key: String): Boolean = sharedPreferences.contains(key)

    override fun contains(resourceId: Int): Boolean = sharedPreferences.contains(context.getString(resourceId))

    override fun remove(resourceID: Int) =
        sharedPreferences.edit().remove(context.getString(resourceID)).apply()

    override fun remove(key: String) =
        sharedPreferences.edit().remove(key).apply()

    override fun getString(resourceID: Int, defaultValue: String): String =
        sharedPreferences.getString(context.getString(resourceID), defaultValue) ?: defaultValue

    override fun getString(key: String, defaultValue: String): String =
        sharedPreferences.getString(key, defaultValue) ?: defaultValue

    override fun getStringOrNull(resourceID: Int, defaultValue: String?): String? =
        sharedPreferences.getString(context.getString(resourceID), defaultValue) ?: defaultValue

    override fun getStringOrNull(key: String, defaultValue: String?): String? =
        sharedPreferences.getString(key, defaultValue)

    override fun getBoolean(resourceID: Int, defaultValue: Boolean): Boolean =
        sharedPreferences.getBoolean(context.getString(resourceID), defaultValue)

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        try {
            sharedPreferences.getBoolean(key, defaultValue)
        } catch (_: Exception) {
            defaultValue
        }

    /**
     * Reads a numeric slot whose stored type does not match the getter that was called.
     *
     * This happens when a preference key gets repurposed to another Kotlin type under the *same*
     * SharedPreferences name (`half_basal_exercise_target` was an `IntKey` and became a
     * `UnitDoubleKey`, so the slot holds an Int on installs that ran the older build), and when a
     * value comes back from a preferences export, where every number is persisted as a String.
     *
     * Every native getter throws on a type mismatch, so each candidate type needs its own guard.
     * Returning the key's default here instead would silently discard the user's setting - the slot
     * heals itself on the next write, but until then the stored value has to stay readable.
     *
     * This is only safe because such retypings kept the value's *meaning* (`half_basal_exercise_target`
     * is mg/dl in both declarations). A key whose meaning changes must get a new name instead.
     *
     * @return the stored number, or null when the slot is absent or holds no parseable number.
     */
    private fun retypedNumber(key: String): Number? {
        if (!sharedPreferences.contains(key)) return null
        try {
            return sharedPreferences.getFloat(key, 0f)
        } catch (_: Exception) { // not a Float
        }
        try {
            return sharedPreferences.getInt(key, 0)
        } catch (_: Exception) { // not an Int
        }
        try {
            return sharedPreferences.getLong(key, 0L)
        } catch (_: Exception) { // not a Long
        }
        val string = try {
            sharedPreferences.getString(key, null)
        } catch (_: Exception) { // not a String either - Boolean or a Set
            null
        }
        // NaN marks "not parseable" so a genuinely stored 0 is not mistaken for a parse failure.
        return SafeParse.stringToDouble(string, Double.NaN).takeUnless { it.isNaN() }
    }

    override fun getDouble(resourceID: Int, defaultValue: Double): Double =
        getDouble(context.getString(resourceID), defaultValue)

    override fun getDouble(key: String, defaultValue: Double): Double =
        try {
            sharedPreferences.getFloat(key, defaultValue.toFloat()).toDouble()
        } catch (_: Exception) {
            retypedNumber(key)?.toDouble() ?: defaultValue
        }

    override fun getInt(resourceID: Int, defaultValue: Int): Int =
        getInt(context.getString(resourceID), defaultValue)

    override fun getInt(key: String, defaultValue: Int): Int =
        try {
            sharedPreferences.getInt(key, defaultValue)
        } catch (_: Exception) {
            retypedNumber(key)?.toInt() ?: defaultValue
        }

    override fun getLong(resourceID: Int, defaultValue: Long): Long =
        getLong(context.getString(resourceID), defaultValue)

    override fun getLong(key: String, defaultValue: Long): Long =
        try {
            sharedPreferences.getLong(key, defaultValue)
        } catch (_: Exception) {
            retypedNumber(key)?.toLong() ?: defaultValue
        }

    override fun incLong(key: String) {
        val value = getLong(key, 0) + 1L
        sharedPreferences.edit().putLong(key, value).apply()
    }

    override fun putBoolean(key: String, value: Boolean) = sharedPreferences.edit().putBoolean(key, value).apply()

    override fun putBoolean(resourceID: Int, value: Boolean) =
        sharedPreferences.edit().putBoolean(context.getString(resourceID), value).apply()

    override fun putDouble(key: String, value: Double) =
        sharedPreferences.edit().putFloat(key, value.toFloat()).apply()

    override fun putDouble(resourceID: Int, value: Double) =
        sharedPreferences.edit().putFloat(context.getString(resourceID), value.toFloat()).apply()

    override fun putLong(key: String, value: Long) =
        sharedPreferences.edit().putLong(key, value).apply()

    override fun putLong(resourceID: Int, value: Long) =
        sharedPreferences.edit().putLong(context.getString(resourceID), value).apply()

    override fun putInt(key: String, value: Int) =
        sharedPreferences.edit().putInt(key, value).apply()

    override fun putInt(resourceID: Int, value: Int) =
        sharedPreferences.edit().putInt(context.getString(resourceID), value).apply()

    override fun incInt(key: String) {
        val value = getInt(key, 0) + 1
        sharedPreferences.edit().putInt(key, value).apply()
    }

    override fun putString(resourceID: Int, value: String) =
        sharedPreferences.edit().putString(context.getString(resourceID), value).apply()

    override fun putString(key: String, value: String) =
        sharedPreferences.edit().putString(key, value).apply()

}