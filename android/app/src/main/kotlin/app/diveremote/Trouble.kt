package app.diveremote

import android.util.Log
import java.io.IOException
import kotlinx.coroutines.CancellationException

/** What keeps the phone from using the Mac, in words for the user. */
sealed interface Trouble {
    /** `tailscale` is set when Tailscale could help. */
    data class Unreachable(val tailscale: Boolean) : Trouble
    data object OnlyTailscale : Trouble
    data object Blocked : Trouble
    data object Mismatch : Trouble
    data object Unsure : Trouble
    data object Unpaired : Trouble
    data class Locked(val text: String) : Trouble
    data object UsedCode : Trouble
    data object LostCode : Trouble
    data class Said(val text: String) : Trouble
    data object Unknown : Trouble

    val message: String
        get() = when (this) {
            is Unreachable ->
                "Can't reach the computer. Check that it's awake and on the same Wi-Fi as this phone." +
                    if (tailscale) " Away from that Wi-Fi, turn on Tailscale on both." else ""
            OnlyTailscale -> "Can't reach the computer. Check that Tailscale is on here and the computer is running."
            Blocked -> "This phone doesn't let Dive Remote use your local network. Allow Nearby devices in the app's settings."
            Mismatch -> "Something else answered instead of your computer, so nothing was sent. If phone access was reset on the computer, pair again."
            Unsure -> "The connection dropped. The computer may have received that, so check before you try again."
            Unpaired -> "The computer no longer accepts this phone. Pair it again from the computer."
            is Locked -> text
            is Said -> text
            UsedCode -> "This code expired or was already used. If you didn't use it, press Disconnect phones on the computer, then get a new code."
            LostCode -> "The connection dropped before the computer answered. Get a new code on the computer and scan it."
            Unknown -> "The computer sent something this app doesn't understand."
        }

    val isLocked: Boolean get() = this is Locked

    /** Nothing reached the Mac, so the same code may still work. */
    val canRetryCode: Boolean get() = this is Unreachable || this == Blocked || this == Mismatch

    companion object {
        /** Null when the request was simply cancelled. */
        fun from(error: Exception, address: MacAddress?): Trouble? = when (error) {
            is CancellationException -> null
            is RouteError -> when (error.why) {
                RouteError.Why.UNREACHABLE -> unreachable(address)
                RouteError.Why.BLOCKED -> Blocked
                RouteError.Why.MISMATCH -> Mismatch
                RouteError.Why.UNSURE -> Unsure
            }
            is IOException -> unreachable(address)
            is MacError -> when (error.status) {
                401 -> Unpaired
                423 -> Locked(error.message)
                else -> Said(error.message)
            }
            else -> {
                Log.w("Trouble", "Unexpected ${error.javaClass.simpleName}")
                Unknown
            }
        }

        /** The same, for a code being traded. */
        fun fromPairing(error: Exception, address: MacAddress): Trouble? {
            if (error is MacError && error.status == 403) return UsedCode
            val trouble = from(error, address)
            return if (trouble == Unsure) LostCode else trouble
        }

        private fun unreachable(address: MacAddress?) = if (address == null) OnlyTailscale else Unreachable(address.hasTailscale)
    }
}
