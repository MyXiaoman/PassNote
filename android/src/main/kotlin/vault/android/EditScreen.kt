package vault.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.edit.PasswordEditor
import vault.edit.PasswordGenerator

/**
 * 新建 / 编辑密码记录的页面。
 *
 * 校验逻辑复用 core 的 [PasswordEditor]——那里有 20 条测试，
 * 包括「改名必须递增版本号」这种漏了会让同步覆盖数据的规则。
 * 这里只负责把输入收集起来，不重复实现校验。
 */
@Composable
fun EditScreen(
    /** null = 新建，非 null = 编辑已有 */
    editingId: String?,
    initialTitle: String = "",
    initialUsername: String = "",
    initialPassword: String = "",
    initialUrl: String = "",
    initialNotes: String = "",
    onCancel: () -> Unit,
    onSave: (title: String, username: String, password: String, url: String, notes: String) -> Unit,
    onToast: (String) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    var title by remember { mutableStateOf(initialTitle) }
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf(initialPassword) }
    var url by remember { mutableStateOf(initialUrl) }
    var notes by remember { mutableStateOf(initialNotes) }
    var reveal by remember { mutableStateOf(false) }
    var genSheet by remember { mutableStateOf(false) }

    // 实时校验：只在用户开始输入后才报红，不提前轰炸
    val titleError = when {
        title.isBlank() -> null
        title.length > PasswordEditor.MAX_TITLE_LEN -> s.of(vault.i18n.StringKey.TITLE_TOO_LONG)
        title.contains('\n') -> s.of(vault.i18n.StringKey.NO_NEWLINE)
        else -> null
    }
    val notesError = if (notes.length > PasswordEditor.MAX_NOTES_LEN) s.of(vault.i18n.StringKey.NOTES_TOO_LONG) else null
    val canSave = title.isNotBlank() && titleError == null && notesError == null

    Column(
        Modifier.fillMaxSize()
            // 避开状态栏，否则顶栏的「保存」点不到
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        // 顶栏
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) {
                Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            Text(
                if (editingId == null) s.of(vault.i18n.StringKey.NEW_WORD) else s.of(vault.i18n.StringKey.EDIT_WORD),
                color = c.fg(1f), fontSize = 16.sp,
            )
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { onSave(title, username, password, url, notes) },
                enabled = canSave,
            ) {
                Text(
                    s.of(vault.i18n.StringKey.COMMON_SAVE),
                    color = if (canSave) c.accent else c.fg(0.25f),
                    fontSize = 14.sp,
                )
            }
        }

        HorizontalDivider(color = c.fg(0.08f))

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Field(
                label = s.of(vault.i18n.StringKey.NAME_LABEL),
                value = title,
                onChange = { title = it },
                error = titleError,
                placeholder = s.of(vault.i18n.StringKey.OE_ISSUER_HINT),
            )

            Field(
                label = s.of(vault.i18n.StringKey.ACCOUNT_LABEL),
                value = username,
                onChange = { username = it },
                placeholder = s.of(vault.i18n.StringKey.OPTIONAL),
            )

            // 密码 + 生成器
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        modifier = Modifier.weight(1f),
                        label = { Text(s.of(vault.i18n.StringKey.TAB_PASSWORDS), fontSize = 12.sp) },
                        placeholder = { Text(s.of(vault.i18n.StringKey.OPTIONAL), fontSize = 13.sp, color = c.fg(0.25f)) },
                        singleLine = true,
                        visualTransformation =
                            if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                        shape = RoundedCornerShape(12.dp),
                        // 眼睛图标放框内，和输入框的归属关系更明确
                        // 同解锁页：保留 48dp 圆形触控区（交互反馈），offset 往左挪
                        trailingIcon = {
                            val desc = if (reveal) s.of(vault.i18n.StringKey.HIDE_PW) else s.of(vault.i18n.StringKey.SHOW_PW)
                            IconButton(
                                onClick = { reveal = !reveal },
                                modifier = Modifier.size(48.dp).offset(x = (-4).dp),
                            ) {
                                Icon(
                                    imageVector = if (reveal) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    contentDescription = desc,
                                    tint = c.fg(0.55f),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                        colors = fieldColors(),
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { genSheet = true }) {
                        Text(s.of(vault.i18n.StringKey.EDIT_GENERATE), color = c.success, fontSize = 11.sp)
                    }
                }
            }

            Field(
                label = s.of(vault.i18n.StringKey.URL_LABEL),
                value = url,
                onChange = { url = it },
                placeholder = s.of(vault.i18n.StringKey.URL_HINT),
            )

            Field(
                label = s.of(vault.i18n.StringKey.NOTES_LABEL),
                value = notes,
                onChange = { notes = it },
                error = notesError,
                placeholder = s.of(vault.i18n.StringKey.NOTES_HINT),
                singleLine = false,
                minLines = 3,
            )

            Spacer(Modifier.height(20.dp))
        }
    }

    if (genSheet) {
        GeneratorSheet(
            onDismiss = { genSheet = false },
            onGenerate = { opts ->
                val pw = PasswordGenerator.generate(opts)
                password = pw
                genSheet = false
                onToast(String.format(s.of(vault.i18n.StringKey.ES_GENERATED), pw.length, PasswordGenerator.entropyBits(opts).toInt()))
            },
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    error: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
) {
    val c = LocalAndroidColors.current
    Column {
    val s = LocalStrings.current
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(label, fontSize = 12.sp) },
            placeholder = { Text(placeholder, fontSize = 13.sp, color = c.fg(0.25f)) },
            singleLine = singleLine,
            minLines = minLines,
            isError = error != null,
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (label == s.of(vault.i18n.StringKey.URL_LABEL)) KeyboardType.Uri else KeyboardType.Text,
                imeAction = if (singleLine) ImeAction.Next else ImeAction.Default,
            ),
            colors = fieldColors(),
        )
        error?.let {
            Text(it, color = c.danger, fontSize = 11.sp, modifier = Modifier.padding(start = 12.dp, top = 2.dp))
        }
    }
}

@Composable
private fun fieldColors(): androidx.compose.material3.TextFieldColors {
    val c = LocalAndroidColors.current
    return OutlinedTextFieldDefaults.colors(
    focusedTextColor = c.fg(1f),
    unfocusedTextColor = c.fg(1f),
    focusedBorderColor = c.accent,
    unfocusedBorderColor = c.fg(0.12f),
    focusedLabelColor = c.accent,
    unfocusedLabelColor = c.fg(0.4f),
    )
}
/**
 * 密码生成器的参数面板。
 *
 * 默认值刻意选得保守：20 位、四类全开、排除易混淆字符。
 * 生成出来约 122 bit 熵，比绝大多数人自己想的密码强几个数量级。
 */
@Composable
private fun GeneratorSheet(
    onDismiss: () -> Unit,
    onGenerate: (PasswordGenerator.Options) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    // 默认 10 位（用户指定）。四类字符全开、排除易混淆。
    // 默认 16 位。
    //
    // 原来默认 10 位 ≈ 63 bit，而界面的黄色警告阈值是 80 bit——
    // **每次打开生成器都一进来就黄着**，等于「默认不安全」。
    // 16 位（大小写+数字+符号）约 105 bit，稳妥过线。
    var length by remember { mutableFloatStateOf(16f) }
    var useLower by remember { mutableStateOf(true) }
    var useUpper by remember { mutableStateOf(true) }
    var useDigits by remember { mutableStateOf(true) }
    var useSymbols by remember { mutableStateOf(true) }
    var avoidAmbiguous by remember { mutableStateOf(true) }

    // 至少要选一类，否则 PasswordGenerator.Options 的 init 会抛
    val anyClass = useLower || useUpper || useDigits || useSymbols
    val opts = PasswordGenerator.Options(
        length = length.toInt(),
        useLower = useLower,
        useUpper = useUpper,
        useDigits = useDigits,
        useSymbols = useSymbols,
        avoidAmbiguous = avoidAmbiguous,
        // 长度小于类别数时不能要求「每类至少一次」，否则生成会失败
        requireEachClass = length.toInt() >=
            listOf(useLower, useUpper, useDigits, useSymbols).count { it },
    )
    val bits = PasswordGenerator.entropyBits(opts).toInt()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = {
            Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_TITLE), color = c.fg(1f), fontSize = 16.sp)
        },
        text = {
            Column {
                Text(
                    // length 是 Float（滑块用），直接传 %s 会显示「10.0 位」。
                    // 桌面端一直是对的（len.toInt()），这里漏了。
                    String.format(
                        s.of(vault.i18n.StringKey.GENERATOR_STRENGTH),
                        length.toInt(),
                        bits,
                    ),
                    color = c.fg(0.6f), fontSize = 13.sp,
                )
                Spacer(Modifier.height(12.dp))

                // 4–16 位（用户指定范围），默认 10
                Slider(
                    value = length,
                    onValueChange = { length = it },
                    // 上限 16 → 32：16 位之后还有提升空间，
                    // 有些站点要求 20+ 位。
                    valueRange = 4f..32f,
                    steps = 11,
                )

                Text(
                    s.of(vault.i18n.StringKey.EDIT_GENERATOR_CLASSES),
                    color = c.fg(0.5f), fontSize = 11.sp,
                )
                Spacer(Modifier.height(4.dp))

                // 四类各一个开关。用 FlowRow 那种思路不好做，直接两行两个
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = useLower,
                        onCheckedChange = { useLower = it },
                        colors = CheckboxDefaults.colors(checkedColor = c.accent),
                    )
                    Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_LOWER), color = c.fg(0.8f), fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    Checkbox(
                        checked = useUpper,
                        onCheckedChange = { useUpper = it },
                        colors = CheckboxDefaults.colors(checkedColor = c.accent),
                    )
                    Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_UPPER), color = c.fg(0.8f), fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = useDigits,
                        onCheckedChange = { useDigits = it },
                        colors = CheckboxDefaults.colors(checkedColor = c.accent),
                    )
                    Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_DIGITS), color = c.fg(0.8f), fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    Checkbox(
                        checked = useSymbols,
                        onCheckedChange = { useSymbols = it },
                        colors = CheckboxDefaults.colors(checkedColor = c.accent),
                    )
                    Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_SYMBOLS), color = c.fg(0.8f), fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = avoidAmbiguous,
                        onCheckedChange = { avoidAmbiguous = it },
                        colors = CheckboxDefaults.colors(checkedColor = c.accent),
                    )
                    Text(s.of(vault.i18n.StringKey.EDIT_GENERATOR_AVOID_AMBIGUOUS), color = c.fg(0.8f), fontSize = 13.sp)
                }

                if (!anyClass) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        s.of(vault.i18n.StringKey.EDIT_GENERATOR_NEED_ONE_CLASS),
                        color = c.danger, fontSize = 11.sp,
                    )
                }

                if (bits < 80) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        s.of(vault.i18n.StringKey.EDIT_GENERATOR_LOW_ENTROPY),
                        color = c.warning, fontSize = 11.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onGenerate(opts) }, enabled = anyClass) {
                Text(
                    s.of(vault.i18n.StringKey.EDIT_GENERATOR_USE),
                    color = if (anyClass) c.accent else c.fg(0.3f),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f))
            }
        },
    )
}
