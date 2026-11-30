package vault.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.otp.Base32
import vault.otp.OtpAuthUri
import vault.otp.Totp

/**
 * OTP 条目编辑页。
 *
 * 三种录入方式里最简单的是粘贴 `otpauth://` 整条链接——
 * 粘进去自动填好全部字段，用户什么都不用选。
 */
@Composable
fun OtpEditScreen(
    editingId: String?,
    initialIssuer: String = "",
    initialAccount: String = "",
    initialSecret: String = "",
    initialAlgorithm: String = Totp.DEFAULT_ALGORITHM,
    initialDigits: Int = Totp.DEFAULT_DIGITS,
    initialPeriod: Int = Totp.DEFAULT_PERIOD,
    onCancel: () -> Unit,
    onSave: (issuer: String, account: String, secret: String, algo: String, digits: Int, period: Int) -> Unit,
    onToast: (String) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current


    var issuer by remember { mutableStateOf(initialIssuer) }

    // 扫码添加（B3）
    var showQrScan by remember { mutableStateOf(false) }

    var account by remember { mutableStateOf(initialAccount) }
    var secret by remember { mutableStateOf(initialSecret) }
    var algo by remember { mutableStateOf(initialAlgorithm) }
    var digits by remember { mutableIntStateOf(initialDigits) }
    var period by remember { mutableIntStateOf(initialPeriod) }

    // ---- 扫码页：全屏替换，不用 Dialog ----
    //
    // 为什么不用 Dialog：它有独立 Window，insets 处理和主界面不同，
    // 内容容易被裁在屏幕外——用户两次截图里底部按钮都不完整。
    // 直接 return 一个全屏 Composable，布局就和普通页面完全一致。
    if (showQrScan) {
        // 扫码页也要能按返回退出（通用：AndroidX BackHandler，
        // 手势/三键/实体键都走这条）
        androidx.activity.compose.BackHandler(enabled = true) {
            showQrScan = false
        }
        QrScanSheet(
            onDismiss = { showQrScan = false },
            onDecoded = { text ->
                showQrScan = false
                if (text == null) {
                    onToast(s.of(vault.i18n.StringKey.OE_QR_EMPTY))
                } else {
                    when (val content = vault.otp.QrDecoder.classify(text)) {
                        is vault.otp.QrDecoder.Content.OtpUri -> {
                            val parsed = content.parsed
                            issuer = parsed.issuer
                            account = parsed.account
                            secret = parsed.secret
                            algo = parsed.algorithm
                            digits = parsed.digits
                            period = parsed.period
                            onToast(String.format(s.of(vault.i18n.StringKey.OE_RECOGNIZED), parsed.issuer))
                        }
                        is vault.otp.QrDecoder.Content.RawSecret -> {
                            secret = content.secret
                            onToast(s.of(vault.i18n.StringKey.OE_SECRET_OK))
                        }
                        is vault.otp.QrDecoder.Content.NotOtp -> {
                            onToast(String.format(s.of(vault.i18n.StringKey.OE_NOT_OTP), content.preview.take(40)))
                        }
                    }
                }
            },
        )
        return
    }
    var uriInput by remember { mutableStateOf("") }

    val secretError = remember(secret) {
        if (secret.isBlank()) null
        else runCatching { Base32.decode(secret) }.exceptionOrNull()?.message
    }
    val canSave = issuer.isNotBlank() && secret.isNotBlank() && secretError == null

    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) {
                Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            Text(if (editingId == null) s.of(vault.i18n.StringKey.OE_ADD_TITLE) else s.of(vault.i18n.StringKey.OE_EDIT_TITLE), color = c.fg(1f), fontSize = 16.sp)
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { onSave(issuer, account, secret, algo, digits, period) },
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
            // ---- 最省事：粘链接 ----
            // 扫一扫（B3）：扫码比粘贴链接更常见——
            // 大多数网站给的是一张二维码，不是可复制的文本。
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AndroidVaultButton(
                    onClick = { showQrScan = true },
                    background = c.accent.copy(alpha = 0.15f),
                    contentColor = c.accent,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(s.of(vault.i18n.StringKey.OES_SCAN), fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = uriInput,
                onValueChange = { input ->
                    uriInput = input
                    val parsed = OtpAuthUri.parseOrNull(input)
                    if (parsed != null) {
                        issuer = parsed.issuer
                        account = parsed.account
                        secret = parsed.secret
                        algo = parsed.algorithm
                        digits = parsed.digits
                        period = parsed.period
                        onToast(String.format(s.of(vault.i18n.StringKey.OE_RECOGNIZED), parsed.issuer))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.of(vault.i18n.StringKey.OTP_IMPORT_URI), fontSize = 12.sp) },
                placeholder = {
                    Text(
                        "otpauth://totp/GitHub:me@x.com?secret=…",
                        fontSize = 11.sp, color = c.fg(0.25f),
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = otpFieldColors(),
            )

            Text(s.of(vault.i18n.StringKey.OE_OR_MANUAL), color = c.fg(0.3f), fontSize = 11.sp)

            OutlinedTextField(
                value = issuer,
                onValueChange = { issuer = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.of(vault.i18n.StringKey.OTP_FIELD_ISSUER), fontSize = 12.sp) },
                placeholder = { Text(s.of(vault.i18n.StringKey.OE_ISSUER_HINT), fontSize = 13.sp, color = c.fg(0.25f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = otpFieldColors(),
            )

            OutlinedTextField(
                value = account,
                onValueChange = { account = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.of(vault.i18n.StringKey.EDIT_FIELD_USERNAME), fontSize = 12.sp) },
                placeholder = { Text(s.of(vault.i18n.StringKey.OE_OPTIONAL), fontSize = 13.sp, color = c.fg(0.25f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = otpFieldColors(),
            )

            OutlinedTextField(
                value = secret,
                onValueChange = { secret = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.of(vault.i18n.StringKey.OE_SECRET_LABEL), fontSize = 12.sp) },
                placeholder = { Text("JBSWY3DPEHPK3PXP", fontSize = 12.sp, color = c.fg(0.25f)) },
                singleLine = true,
                isError = secretError != null,
                shape = RoundedCornerShape(12.dp),
                colors = otpFieldColors(),
            )
            secretError?.let {
                Text(it, color = c.danger, fontSize = 11.sp,
                    modifier = Modifier.padding(start = 12.dp))
            }

            // ---- 参数 ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.of(vault.i18n.StringKey.OTP_FIELD_ALGO), color = c.fg(0.5f), fontSize = 12.sp)
                Spacer(Modifier.width(12.dp))
                listOf("SHA1", "SHA256", "SHA512").forEach { a ->
                    FilterChip(
                        selected = algo == a,
                        onClick = { algo = a },
                        label = { Text(a, fontSize = 11.sp) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.of(vault.i18n.StringKey.OTP_FIELD_DIGITS), color = c.fg(0.5f), fontSize = 12.sp)
                Spacer(Modifier.width(12.dp))
                listOf(6, 8).forEach { d ->
                    FilterChip(
                        selected = digits == d,
                        onClick = { digits = d },
                        label = { Text(String.format(s.of(vault.i18n.StringKey.OE_DIGITS), d), fontSize = 11.sp) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.of(vault.i18n.StringKey.OE_PERIOD), color = c.fg(0.5f), fontSize = 12.sp)
                Spacer(Modifier.width(12.dp))
                listOf(30, 60).forEach { p ->
                    FilterChip(
                        selected = period == p,
                        onClick = { period = p },
                        label = { Text(String.format(s.of(vault.i18n.StringKey.OE_PERIOD_SECONDS), p), fontSize = 11.sp) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }

}

@Composable
private fun otpFieldColors(): androidx.compose.material3.TextFieldColors {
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
