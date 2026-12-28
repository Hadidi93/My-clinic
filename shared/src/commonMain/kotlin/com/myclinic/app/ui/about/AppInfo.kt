package com.myclinic.app.ui.about

/** Which app this is and what it runs on; supplied by each phone build. */
data class AppInfo(
    /** From the build, e.g. "1.0.64". */
    val version: String,
    /** A build for testing, not for real patients. */
    val isTest: Boolean,
    /** Phone model and system, e.g. "Demo X1, Android 14". */
    val device: String,
) {
    /** What a user sends with a problem: nothing about them, their account or their patients. */
    val supportDetails: String get() = "My Clinic $version${if (isTest) " (test version)" else ""}\n$device"
}

/** Shown on the About screen; what isn't decided yet (null) is left out. */
object AppContact {
    val supportEmail: String? = "myclinicapp.help@gmail.com"
    val privacyPolicyUrl: String? = null
    val termsUrl: String? = null
}
