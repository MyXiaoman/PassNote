package vault.android

import androidx.compose.runtime.staticCompositionLocalOf
import vault.i18n.ChineseStrings
import vault.i18n.Language
import vault.i18n.Strings

/**
 * 当前界面语言的文案（安卓）。
 *
 * 和 [LocalAndroidColors] 同理：staticCompositionLocalOf，
 * 语言切换是低频操作。
 */
val LocalStrings = staticCompositionLocalOf<Strings> { ChineseStrings }

/** 当前语言。 */
val LocalLanguage = staticCompositionLocalOf { Language.ZH }
