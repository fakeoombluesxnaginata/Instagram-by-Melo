/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 * Idea from "Instagram 120Hz Smooth Scroll Refresh Lock" in k4z3x0r/kazexor-patches (GPL-3.0-or-later);
 * implemented independently for Melo.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.refreshrate

import app.crimera.patches.instagram.misc.settings.settingsPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.Constants.PATCHES_DESCRIPTOR
import app.crimera.patches.instagram.utils.enableSettings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.patch
import app.morphe.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

private const val REFRESH_RATE_LOCK_DESCRIPTOR = "$PATCHES_DESCRIPTOR/display/RefreshRateLock;"

private object InstagramAppShellOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/app/InstagramAppShell;",
    name = "onCreate",
)

@Suppress("unused")
val refreshRateLockPatch = patch(
    name = "Refresh rate lock",
    description = "Asks Android for the highest refresh rate your screen supports (90/120/144Hz) while Instagram " +
        "is open, for smoother scrolling. Turn it on or off in Instagram+ settings > Appearance.",
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)
    dependsOn(settingsPatch)

    execute {
        InstagramAppShellOnCreateFingerprint.method.apply {
            val superCall = indexOfFirstInstructionOrThrow(Opcode.INVOKE_SUPER)
            val contextRegister = getInstruction<FiveRegisterInstruction>(superCall).registerC

            addInstruction(
                superCall + 1,
                "invoke-static/range {v$contextRegister .. v$contextRegister}, " +
                    "$REFRESH_RATE_LOCK_DESCRIPTOR->install(Landroid/content/Context;)V",
            )
        }
        enableSettings("refreshRateLock")
    }
}
