package vault.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import vault.clipboard.ClipboardGuard
import vault.model.VaultPayload
import vault.otp.OtpDisplayState
import vault.otp.OtpList
import vault.otp.OtpRow

/**
 * OTP 标签页。
 *
 * 整行点击复制——一行里只有一个可复制的东西，不会误触。
 * 长按整行进编辑（省一个按钮，也让界面干净）。
 */
@Composable
fun OtpTab(
    payload: VaultPayload,
    guard: ClipboardGuard,
    /** 上次同步测到的时钟偏差（秒）。0 = 没测过。 */
    clockSkewSeconds: Long,
    onToast: (String) -> Unit,
    onEdit: (String) -> Unit,
    onNew: () -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    /** 用户的双列开关。 */
    twoColumn: Boolean,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    var otpQuery by remember { mutableStateOf("") }
    val allRows = remember(payload) { OtpList.rows(payload) }
    val rows = remember(allRows, otpQuery) { vault.otp.search(allRows, otpQuery) }
    var now by remember { mutableStateOf(System.currentTimeMillis() / 1000) }

    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis() / 1000
            kotlinx.coroutines.delay(1000)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(10.dp))

            // 搜索框：和密码页一致
            OutlinedTextField(
                value = otpQuery,
                onValueChange = { otpQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        s.of(vault.i18n.StringKey.SEARCH_OTP),
                        color = c.fg(0.3f),
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                // 有内容才显示清除按钮
                trailingIcon = if (otpQuery.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { otpQuery = "" },
                            // 48dp 最小触控区，和桌面端一致
                            modifier = Modifier.size(48.dp).offset(x = (-8).dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = s.of(vault.i18n.StringKey.SEARCH_CLEAR),
                                tint = c.fg(0.45f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else null,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.fg(1f),
                    unfocusedTextColor = c.fg(1f),
                    focusedBorderColor = c.accent,
                    unfocusedBorderColor = c.fg(0.1f),
                ),
            )
            Spacer(Modifier.height(10.dp))

            // 时钟偏差警示（U2）。
            // TOTP 依赖系统时间，差多了验证码一定不对，
            // 而用户不会想到去校准时间，只会觉得软件坏了。
            val skewMsg = vault.clock.ClockSkew.message(
                vault.clock.ClockSkew.fromServerTime(
                    System.currentTimeMillis() / 1000 - clockSkewSeconds,
                    System.currentTimeMillis() / 1000,
                ),
            )
            if (skewMsg != null) {
                Text(
                    skewMsg,
                    color = c.warning,
                    fontSize = 11.sp,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
            }

            // 空态：**居中对齐**，和密码页一致（用户指出这边没居中）。
            // weight(1f) 占剩余空间，居中才是看得见那块的中心。
            //
            // ### 这里原来有个 `return`，是 bug（b74 用户实测发现）
            //
            // 原代码：
            //     if (rows.isEmpty()) { Box(...); return }
            //
            // 而「+ 新建」的 FAB 写在**这个分支之后**。
            // 于是第一次打开 OTP 页（还没有任何条目）时，
            // `return` 把整个函数截断，FAB 永远不渲染 ——
            // **空库时用户没有任何办法加第一条 OTP**，只能先加个密码？
            // 不，密码页是另一个 Composable，也帮不上。
            //
            // 修法：不 return，把空态和列表做成 if/else 两个分支，
            // 让 FAB 始终在布局流里。
            if (rows.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (allRows.isEmpty()) {
                            // 换行保留：手机屏幕窄，一行放不下。
                            // 措辞和桌面一致，只有「右上角/右下角」不同。
                            s.of(vault.i18n.StringKey.OT_EMPTY)
                        } else {
                            s.of(vault.i18n.StringKey.NO_MATCH)
                        },
                        color = c.fg(0.3f), fontSize = 13.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            } else {
            // 不加 Spacer：和密码页一致，间距靠 Row 自己的 padding
            

            // 双列（D2）。阈值 600dp 同密码页——手机竖屏不放两列。
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            // 双列判据：**每列至少 400dp**（不是写死总宽度）。
            //
            // 为什么不写死一个总阈值：那必然要按某台设备调，
            // 换个屏幕就错。问「分成两列后还剩多少」才是本质问题。
            //
            // 400dp 的依据：一行要放下「标题 + 账号 + 复制×2 + 更多」，
            // 实测少于 400dp 按钮文字就开始截断。
            //
            //  手机竖屏 400dp → 每列 200 → 单列
            //  手机横屏 873dp → 每列 436 → 双列
            //  小平板 768dp → 每列 384 → 单列（确实挤）
            //  大平板 1280dp → 双列
            val twoColumns = twoColumn && maxWidth / 2 >= 400.dp
            val chunked = if (twoColumns) rows.chunked(2) else rows.chunked(1)

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 88.dp),
            ) {
                items(chunked.size, key = { it }) { idx ->
                  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  chunked[idx].forEach { row ->
                    Box(Modifier.weight(1f)) {
                    OtpCardAndroid(
                        row = row,
                        now = now,
                        guard = guard,
                        onToast = onToast,
                        onEdit = onEdit,
                        onDelete = onDelete,
                        onTogglePin = onTogglePin,
                    )
                    }
                  }
                  if (chunked[idx].size == 1 && twoColumns) { Box(Modifier.weight(1f)) }
                  }
                }

                // 「点整行复制」提示放列表底部（和桌面端一致）。
                // 放顶部会让 OTP 页比密码页多一行，两页搜索框位置错开。
                if (rows.isNotEmpty()) {
                    item {
                        Text(
                            String.format(s.of(vault.i18n.StringKey.OTP_ROW_HINT), rows.size),
                            color = c.fg(0.25f), fontSize = 11.sp,
                            modifier = Modifier.fillMaxWidth()
                                .padding(top = 10.dp, bottom = 20.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }
            }
            }   // ← 闭合 else（列表分支）

        }

        // 新建按钮（手机端 FAB）。
        //
        // 和密码页同样的问题：重写接双列时把按钮弄丢了，
        // onNew 参数一路传进来但内部没调用。编译通过、界面没按钮。
        androidx.compose.material3.FloatingActionButton(
            onClick = onNew,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 24.dp),
            containerColor = c.accent,
            contentColor = c.background,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = s.of(vault.i18n.StringKey.LIST_NEW_BUTTON),
            )
        }
    }
}

/** OTP 卡片（安卓）。抽出来是为双列。 */
@Composable
private fun OtpCardAndroid(
    row: OtpRow,
    now: Long,
    guard: ClipboardGuard,
    onToast: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit,
    onTogglePin: (String) -> Unit,
) {
    val c = LocalAndroidColors.current
    val s = LocalStrings.current
    // ---- 只缓存「验证码」这一步，不缓存倒计时 ----
    //
    // `now` 每秒刷新一次（为了画倒计时），但**验证码每 30/60 秒才变**。
    // 原来每秒都调 `OtpList.stateOf(row, now)`，里面会跑：
    //   Base32.decode(secret) → HMAC-SHA1 → 动态截断
    // 屏幕上十张卡片就是每秒 10 次 HMAC，白烧 CPU 和电。
    //
    // 现在按「时间片」缓存验证码：
    //   step = now / period     ← 30 秒周期下，每 30 秒才变一次
    //
    // 倒计时秒数**不能**缓存（它每秒都要变），所以单独从 now 算。
    val step = now / row.period.coerceAtLeast(1)
    val code = remember(row.id, row.secret, row.digits, row.algorithm, step) {
        row.code(step * row.period)
    }
    // 秒数每次重组都重算——这是纯算术，非常便宜
    val state = OtpDisplayState(
        code = code,
        secondsRemaining = row.secondsRemaining(now),
        progress = row.progress(now),
        copyEnabled = !row.isTooLateToCopy(now),
    )
    Row(
        Modifier.fillMaxWidth()
            .background(
                if (state.copyEnabled) c.fg(0.04f) else c.fg(0.02f),
                RoundedCornerShape(12.dp),
            )
            .clickable(enabled = state.copyEnabled) {
                guard.copySensitive(state.code)
                onToast(String.format(s.of(vault.i18n.StringKey.COPIED_COUNTDOWN), state.secondsRemaining))
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) Text("📌 ", fontSize = 11.sp)
                Text(
                    row.issuer,
                    color = if (state.copyEnabled) c.fg(1f) else c.fg(0.4f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            if (row.account.isNotEmpty()) {
                Text(
                    row.account, color = c.fg(0.45f), fontSize = 11.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            state.code.chunked(3).joinToString(" "),
            color = if (state.copyEnabled) c.accent else c.fg(0.25f),
            fontSize = 17.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "${state.secondsRemaining}s",
            color = c.fg(0.3f), fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
        )
        Spacer(Modifier.width(6.dp))
        OtpMoreMenu(
            items = listOf(
                OtpMoreItem(if (row.pinned) s.of(vault.i18n.StringKey.UNPIN) else s.of(vault.i18n.StringKey.PIN)) { onTogglePin(row.id) },
                OtpMoreItem(s.of(vault.i18n.StringKey.EDIT_WORD)) { onEdit(row.id) },
                OtpMoreItem(s.of(vault.i18n.StringKey.DELETE_WORD), danger = true) { onDelete(row.id) },
            ),
        )
    }
}

/** 「更多」菜单里的一项（OTP 页）。 */
private data class OtpMoreItem(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

@Composable
private fun OtpMoreMenu(items: List<OtpMoreItem>) {
    val c = LocalAndroidColors.current
    var expanded by remember { mutableStateOf(false) }
    Box {
    val s = LocalStrings.current
        AndroidSmallButton(s.of(vault.i18n.StringKey.MORE)) { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Text(
                            item.label,
                            fontSize = 13.sp,
                            color = if (item.danger) c.danger else c.fg(0.85f),
                        )
                    },
                    onClick = {
                        expanded = false
                        item.onClick()
                    },
                )
            }
        }
    }
}
