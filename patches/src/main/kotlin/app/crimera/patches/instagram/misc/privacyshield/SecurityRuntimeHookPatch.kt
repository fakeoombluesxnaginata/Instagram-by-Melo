/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 * Features inspired by k4z3x0r/kazexor-patches (GPL-3.0-or-later); implemented independently.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.privacyshield

import app.crimera.patches.instagram.misc.settings.settingsPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.Constants.PATCHES_DESCRIPTOR
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.patch
import app.morphe.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction

internal const val SECURITY_RUNTIME_DESCRIPTOR = "$PATCHES_DESCRIPTOR/security/SecurityRuntime;"

private object PrivacyShieldAppShellOnCreateFingerprint : Fingerprint(
    definingClass = "Lcom/instagram/app/InstagramAppShell;",
    name = "onCreate",
)

/** Starts [SECURITY_RUNTIME_DESCRIPTOR] once, from Application.onCreate. Shared by the patches that need it. */
internal val securityRuntimeHookPatch =
    patch(
        description = "Starts the privacy shield runtime when the app starts.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(settingsPatch)

        execute {
            PrivacyShieldAppShellOnCreateFingerprint.method.apply {
                val superCall = indexOfFirstInstructionOrThrow(Opcode.INVOKE_SUPER)
                val contextRegister = getInstruction<FiveRegisterInstruction>(superCall).registerC

                addInstruction(
                    superCall + 1,
                    "invoke-static/range {v$contextRegister .. v$contextRegister}, " +
                        "$SECURITY_RUNTIME_DESCRIPTOR->install(Landroid/content/Context;)V",
                )
            }
        }
    }
