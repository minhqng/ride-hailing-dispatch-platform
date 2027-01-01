package dev.ridehailing.mobile.presentation.toi

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Version of the installed app as shown to users. It is read from the package,
 * so every screen matches the Gradle `versionName`.
 */
@Composable
internal fun rememberAppVersion(): String {
    val context = LocalContext.current
    return remember(context) {
        displayVersion(context.packageManager.getPackageInfo(context.packageName, 0).versionName)
    }
}

/** Drops the build suffix: "1.0.0-qa-local" is shown as "1.0.0". */
internal fun displayVersion(versionName: String?): String = versionName.orEmpty().substringBefore('-')
