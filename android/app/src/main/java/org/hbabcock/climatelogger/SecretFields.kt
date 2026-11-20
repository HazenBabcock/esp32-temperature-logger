package org.hbabcock.climatelogger

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

// Form helpers.
//
// Passwords and tokens show what's typed, since masked fields cost more in typos than
// they save in privacy, with a button to hide them. Their keyboard stays in password
// mode either way, so it doesn't learn or suggest what's typed.

/**
 * For a scrolling form inside a Scaffold: ends the scroll area at the top of the
 * keyboard, so the focused field stays visible above it instead of the window
 * panning. The Scaffold's own padding already covers the navigation bar, which the
 * keyboard overlaps. Needs windowSoftInputMode="adjustResize".
 */
fun Modifier.keyboardAware(scaffoldPadding: PaddingValues): Modifier =
    consumeWindowInsets(scaffoldPadding).imePadding()

fun secretTransformation(shown: Boolean): VisualTransformation =
    if (shown) VisualTransformation.None else PasswordVisualTransformation()

/** The eye button at the end of a secret field. */
@Composable
fun SecretVisibilityButton(shown: Boolean, onToggle: () -> Unit) {
    IconButton(onClick = onToggle) {
        if (shown) {
            Icon(AppIcons.hide, contentDescription = "Hide")
        } else {
            Icon(AppIcons.show, contentDescription = "Show")
        }
    }
}
