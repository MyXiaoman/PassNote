package vault.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.otp.Base32
import vault.otp.OtpAuthUri
import vault.otp.Totp

/**
 * 桌面端 OTP 编辑页。
 *
 * 三种录入方式里，「粘贴 otpauth:// 链接」最省事——粘进去全部字段自动填好。
 * 手输时逐字符校验 Base32 合法性，不让用户填完才发现错了。
 */
@Composable
fun OtpEditView(
    isNew: Boolean,
    initialIssuer: String,
    initialAccount: String,
    initialSecret: String,
    initialAlgorithm: String,
    initialDigits: Int,
    initialPeriod: Int,
    onCancel: () -> Unit,
    onSave: (issuer: String, account: String, secret: String, algo: String, digits: Int, period: Int) -> Unit,
    onToast: (String) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var issuer by remember { mutableStateOf(initialIssuer) }
    var account by remember { mutableStateOf(initialAccount) }
    var secret by remember { mutableStateOf(initialSecret) }
    var algo by remember { mutableStateOf(initialAlgorithm) }
    var digits by remember { mutableStateOf(initialDigits) }
    var period by remember { mutableStateOf(initialPeriod) }
    var uriInput by remember { mutableStateOf("") }

    // 从图片导入二维码（B3）
    var showQrImport by remember { mutableStateOf(false) }

    val secretError = remember(secret) {
        if (secret.isBlank()) null
        else runCatching { Base32.decode(secret) }.exceptionOrNull()?.message
    }
    val canSave = issuer.isNotBlank() && secret.isNotBlank() && secretError == null

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) {
                Text(s.of(vault.i18n.StringKey.COMMON_CANCEL), color = c.fg(0.6f), fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            Text(if (isNew) s.of(vault.i18n.StringKey.OE_ADD_TITLE) else s.of(vault.i18n.StringKey.OE_EDIT_TITLE), color = c.fg(1f), fontSize = 16.sp)
            Spacer(Modifier.weight(1f))
            Button(
                onClick = { onSave(issuer, account, secret, algo, digits, period) },
                enabled = canSave,
                shape = RoundedCornerShape(10.dp),
            ) { Text(s.of(vault.i18n.StringKey.COMMON_SAVE), fontSize = 14.sp) }
        }

        Divider(color = c.fg(0.08f))

        Column(
            Modifier.width(520.dp).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaultButton(
                    onClick = { showQrImport = true },
                    background = c.accent.copy(alpha = 0.15f),
                    contentColor = c.accent,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 14.dp, vertical = 6.dp,
                    ),
                ) { Text(s.of(vault.i18n.StringKey.OTP_IMPORT_IMAGE), fontSize = 12.sp) }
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
                    Text("otpauth://totp/GitHub:me@x.com?secret=…", fontSize = 11.sp, color = c.fg(0.25f))
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = otpColors(),
            )

            Text(s.of(vault.i18n.StringKey.OE_OR_MANUAL), color = c.fg(0.3f), fontSize = 11.sp)

            OutlinedTextField(
                value = issuer, onValueChange = { issuer = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.of(vault.i18n.StringKey.OTP_FIELD_ISSUER), fontSize = 12.sp) },
                placeholder = { Text(s.of(vault.i18n.StringKey.OE_ISSUER_HINT), fontSize = 13.sp, color = c.fg(0.25f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = otpColors(),
            )

            OutlinedTextField(
                value = account, onValueChange = { account = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.of(vault.i18n.StringKey.EDIT_FIELD_USERNAME), fontSize = 12.sp) },
                placeholder = { Text(s.of(vault.i18n.StringKey.OE_OPTIONAL), fontSize = 13.sp, color = c.fg(0.25f)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = otpColors(),
            )

            Column {
                OutlinedTextField(
                    value = secret, onValueChange = { secret = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(s.of(vault.i18n.StringKey.OE_SECRET_LABEL), fontSize = 12.sp) },
                    placeholder = { Text("JBSWY3DPEHPK3PXP", fontSize = 12.sp, color = c.fg(0.25f)) },
                    singleLine = true,
                    isError = secretError != null,
                    shape = RoundedCornerShape(12.dp),
                    colors = otpColors(),
                )
                secretError?.let {
                    Text(it, color = c.danger, fontSize = 11.sp, modifier = Modifier.padding(start = 12.dp, top = 2.dp))
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.of(vault.i18n.StringKey.OTP_FIELD_ALGO), color = c.fg(0.5f), fontSize = 12.sp)
                Spacer(Modifier.width(10.dp))
                listOf("SHA1", "SHA256", "SHA512").forEach { a ->
                    TextButton(
                        onClick = { algo = a },
                        modifier = Modifier.background(
                            if (algo == a) c.accent.copy(alpha = 0.25f) else Color.Transparent,
                            RoundedCornerShape(8.dp),
                        ),
                    ) { Text(a, fontSize = 11.sp, color = if (algo == a) c.accent else c.fg(0.5f)) }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.of(vault.i18n.StringKey.OTP_FIELD_DIGITS), color = c.fg(0.5f), fontSize = 12.sp)
                Spacer(Modifier.width(10.dp))
                listOf(6, 8).forEach { d ->
                    TextButton(
                        onClick = { digits = d },
                        modifier = Modifier.background(
                            if (digits == d) c.accent.copy(alpha = 0.25f) else Color.Transparent,
                            RoundedCornerShape(8.dp),
                        ),
                    ) { Text(String.format(s.of(vault.i18n.StringKey.OE_DIGITS), d), fontSize = 11.sp, color = if (digits == d) c.accent else c.fg(0.5f)) }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.of(vault.i18n.StringKey.OE_PERIOD), color = c.fg(0.5f), fontSize = 12.sp)
                Spacer(Modifier.width(10.dp))
                listOf(30, 60).forEach { p ->
                    TextButton(
                        onClick = { period = p },
                        modifier = Modifier.background(
                            if (period == p) c.accent.copy(alpha = 0.25f) else Color.Transparent,
                            RoundedCornerShape(8.dp),
                        ),
                    ) { Text(String.format(s.of(vault.i18n.StringKey.OE_PERIOD_SECONDS), p), fontSize = 11.sp, color = if (period == p) c.accent else c.fg(0.5f)) }
                }
            }
        }
    }

    // 从图片导入（B3）
    if (showQrImport) {
        QrImportDialog(
            onDismiss = { showQrImport = false },
            onDecoded = { text ->
                showQrImport = false
                if (text == null) {
                    onToast(s.of(vault.i18n.StringKey.OE_QR_EMPTY))
                } else {
                    when (val content = vault.otp.QrDecoder.classify(text)) {
                        is vault.otp.QrDecoder.Content.OtpUri -> {
                            val pp = content.parsed
                            issuer = pp.issuer
                            account = pp.account
                            secret = pp.secret
                            algo = pp.algorithm
                            digits = pp.digits
                            period = pp.period
                            onToast(String.format(s.of(vault.i18n.StringKey.OE_RECOGNIZED), pp.issuer))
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
    }
}

@Composable
private fun otpColors(): androidx.compose.material.TextFieldColors {
    val c = LocalVaultColors.current
    return TextFieldDefaults.outlinedTextFieldColors(
    textColor = c.fg(1f),
    focusedBorderColor = c.accent,
    unfocusedBorderColor = c.fg(0.12f),
    focusedLabelColor = c.accent,
    unfocusedLabelColor = c.fg(0.4f),
    )
}