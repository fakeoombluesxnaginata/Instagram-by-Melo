/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 * Features inspired by k4z3x0r/kazexor-patches (GPL-3.0-or-later); implemented independently.
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.privacyshield

import app.crimera.patches.instagram.links.interceptUriPatch
import app.crimera.patches.instagram.misc.settings.settingsPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.Constants.PATCHES_DESCRIPTOR
import app.crimera.patches.instagram.utils.enableSettings
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.smali.ExternalLabel
import org.w3c.dom.Element

private const val AD_ID_GUARD_DESCRIPTOR = "$PATCHES_DESCRIPTOR/security/AdIdGuard;"
private const val AD_ID_CLIENT = "Lcom/google/android/gms/ads/identifier/AdvertisingIdClient;"

@Suppress("unused")
val blockBlendVisitPatch =
    patch(
        name = "Block Blend visit reporting",
        description = "Stops Instagram from telling the server when you open a shared Blend feed.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(settingsPatch, interceptUriPatch)

        execute {
            enableSettings("blockBlendVisit")
        }
    }

@Suppress("unused")
val blockCrashDiagnosticsPatch =
    patch(
        name = "Block crash & diagnostics uploads",
        description = "Stops Instagram from uploading crash reports and mobile diagnostics in the background.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(settingsPatch, interceptUriPatch)

        execute {
            enableSettings("blockCrashDiagnostics")
        }
    }

@Suppress("unused")
val autoEcoCachePatch =
    patch(
        name = "Auto eco mode & cache cleaner",
        description = "Skips analytics event uploads and the app rating prompt on low battery or a metered connection, " +
            "and clears cache files older than a day when the cache passes 512 MB.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(settingsPatch, interceptUriPatch, securityRuntimeHookPatch)

        execute {
            enableSettings("autoEcoMode")
            enableSettings("autoCacheCleaner")
        }
    }

@Suppress("unused")
val unlockFlagSecurePatch =
    patch(
        name = "Unlock screenshots (FLAG_SECURE)",
        description = "Removes Android's screenshot and screen recording block from Instagram screens.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(settingsPatch, securityRuntimeHookPatch)

        execute {
            enableSettings("unlockFlagSecure")
        }
    }

@Suppress("unused")
val zeroAdIdPatch =
    patch(
        name = "Zero advertising ID",
        description = "Makes Instagram see an empty advertising ID with ad tracking limited, " +
            "the same answer Google gives when you opt out of ad personalization.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(settingsPatch)

        execute {
            // The class is only present when Instagram bundles the Google ads identifier library.
            if (classDefByOrNull(AD_ID_CLIENT) == null) return@execute

            val client = mutableClassDefBy(AD_ID_CLIENT)

            // Match by signature, not name: the method may be renamed in this build. It takes a Context
            // and returns the Info object, which can also be renamed, so its real type is used below.
            val method =
                client.methods.firstOrNull {
                    it.name == "getAdvertisingIdInfo" &&
                        it.parameterTypes.map { type -> type.toString() } == listOf("Landroid/content/Context;") &&
                        it.implementation != null
                } ?: client.methods.firstOrNull {
                    it.parameterTypes.map { type -> type.toString() } == listOf("Landroid/content/Context;") &&
                        it.returnType.startsWith("L") &&
                        it.returnType != "Ljava/lang/String;" &&
                        it.implementation != null &&
                        it.implementation!!.registerCount - 1 >= 1
                }

            // Nothing suitable in this build: skip quietly instead of failing the whole patching run.
            if (method == null || method.implementation == null || method.implementation!!.registerCount - 1 < 1) {
                return@execute
            }

            val infoType = method.returnType

            // If the guard cannot build the zero value (null), the original code runs unchanged.
            method.addInstructionsWithLabels(
                0,
                """
                    invoke-static {}, $AD_ID_GUARD_DESCRIPTOR->shouldSuppress()Z
                    move-result v0
                    if-eqz v0, :allow_ad_id
                    const-class v0, $infoType
                    invoke-static {v0}, $AD_ID_GUARD_DESCRIPTOR->zeroInfo(Ljava/lang/Class;)Ljava/lang/Object;
                    move-result-object v0
                    if-eqz v0, :allow_ad_id
                    check-cast v0, $infoType
                    return-object v0
                """,
                ExternalLabel("allow_ad_id", method.getInstruction(0)),
            )

            enableSettings("zeroAdId")
        }
    }

private val STRIPPABLE_PERMISSIONS =
    setOf(
        "com.google.android.gms.permission.AD_ID",
        "android.permission.ACCESS_ADSERVICES_ATTRIBUTION",
        "android.permission.ACCESS_ADSERVICES_AD_ID",
        "android.permission.ACCESS_ADSERVICES_TOPICS",
        "android.permission.ACTIVITY_RECOGNITION",
        "android.permission.BODY_SENSORS",
    )

@Suppress("unused")
val stripManifestPermissionsPatch =
    patch(
        name = "Strip unused manifest permissions",
        description = "Removes advertising ID, ad services and motion sensor permissions Instagram doesn't need " +
            "from AndroidManifest.xml.",
        default = false,
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)

        execute {
            document("AndroidManifest.xml").use { manifest ->
                val nodes = manifest.getElementsByTagName("uses-permission")
                val remove =
                    (0 until nodes.length)
                        .mapNotNull { nodes.item(it) as? Element }
                        .filter { it.getAttribute("android:name") in STRIPPABLE_PERMISSIONS }
                remove.forEach { it.parentNode?.removeChild(it) }
            }
        }
    }
