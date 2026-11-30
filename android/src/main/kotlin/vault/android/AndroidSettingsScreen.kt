package vault.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设置页（安卓端）。
 *
 * ### 为什么和桌面端布局不同
 *
 * 桌面端是「左边分类 + 右边内容」——窗口够宽，横向展开合理。
 * 手机屏幕窄，左右分栏会把内容挤成一条线，所以改成
 * 「分类列表 → 点进去看详情」的两级结构。这是移动端的标准做法
 * （iOS 设置、Android 系统设置都是这样）。
 *
 * 两级的好处：进来先看到有哪几类设置，不熟悉的人不会迷路；
 * 每类内容都有整屏空间，不用在窄弹窗里滚动。
 */
enum class SettingsPage(
    val labelKey: vault.i18n.StringKey,
    /** 副标题的 key；null 表示用固定文案（比如 "WebDAV"）。 */
    val descKey: vault.i18n.StringKey?,
    val descLiteral: String? = null,
) {
    SECURITY(vault.i18n.StringKey.ST_TAB_SECURITY, vault.i18n.StringKey.AS_SUB_SECURITY),
    APPEARANCE(vault.i18n.StringKey.ST_TAB_APPEARANCE, vault.i18n.StringKey.AS_SUB_APPEARANCE),
    DATA(vault.i18n.StringKey.ST_TAB_DATA, vault.i18n.StringKey.AS_SUB_DATA),
    TRASH(vault.i18n.StringKey.ST_TAB_TRASH, vault.i18n.StringKey.AS_SUB_TRASH),
    // WebDAV 是专有名词，两种语言都写它
    SYNC(vault.i18n.StringKey.ST_TAB_SYNC, null, "WebDAV"),
    ABOUT(vault.i18n.StringKey.ST_TAB_ABOUT, vault.i18n.StringKey.AS_SUB_ABOUT),
    ;

    val label: String get() = vault.i18n.AppStrings.of(labelKey)
    val desc: String get() =
        descKey?.let { vault.i18n.AppStrings.of(it) } ?: (descLiteral ?: "") 
}

@Composable
fun AndroidSettingsScreen(
    onBack: () -> Unit,

    // 安全
    bioConfigured: Boolean,
    onEnableBio: () -> Unit,
    onDisableBio: () -> Unit,
    autoLockMinutes: Int,
    onAutoLockChange: (Int) -> Unit,
    onChangePassword: () -> Unit,

    // 外观
    themeMode: vault.ui.ThemeMode,
    onThemeModeChange: (vault.ui.ThemeMode) -> Unit,
    twoColumn: Boolean,
    onTwoColumnChange: (Boolean) -> Unit,
    language: vault.i18n.Language,
    onLanguageChange: (vault.i18n.Language) -> Unit,

    // 数据
    payload: vault.model.VaultPayload,
    onPruneClick: (Int) -> Unit,
    onExport: (String) -> Unit,
    onRestorePassword: (String) -> Unit,
    onRestoreOtp: (String) -> Unit,
    onPurgePassword: (String) -> Unit,
    onPurgeOtp: (String) -> Unit,

    // 数据（危险操作）
    /** 打开「清除所有数据」确认框。 */
    onWipeAll: () -> Unit,

    // 同步
    onOpenSync: () -> Unit,
    /** 是否已配置过同步。用来显示「已配置 / 未配置」两种说明。 */
    syncConfigured: Boolean,

    // 库备份（方案 B）
    /** 最近的库备份，按时间倒序。 */
    backups: List<vault.store.VaultBackups.Backup> = emptyList(),
    /** 打开备份所在文件夹。 */
    onOpenBackupDir: () -> Unit = {},

) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    // null = 停在分类列表；非 null = 进去了某一类
    var page by remember { mutableStateOf<SettingsPage?>(null) }

    /**
     * 设置页内部的返回。
     *
     * ### 为什么需要单独一层
     *
     * 设置页自己有两级（分类列表 → 具体页）。外层 VaultScreen 的
     * BackHandler 只知道「设置页开着」，不知道里面还有二级——
     * 所以从「安全」按返回会一路退回主界面，而不是回到分类列表。
     *
     * 这个 handler 只在 `page != null` 时生效（enabled），
     * 停在分类列表时交回外层处理。
     */
    androidx.activity.compose.BackHandler(enabled = page != null) {
        page = null
    }

    Column(Modifier.fillMaxSize()) {
        // ---- 顶栏 ----
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = {
                if (page != null) page = null else onBack()
            }) {
                Icon(
                    Icons.Filled.KeyboardArrowLeft,
                    contentDescription = s.of(vault.i18n.StringKey.COMMON_BACK),
                    tint = c.accent,
                )
            }
            Text(
                page?.label ?: s.of(vault.i18n.StringKey.AS_SETTINGS),
                color = c.fg(1f),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        HorizontalDivider(color = c.fg(0.08f))

        if (page == null) {
            // ---- 一级：分类列表 ----
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                SettingsPage.entries.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { page = p }
                            .padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.label, color = c.fg(1f), fontSize = 15.sp)
                            Text(p.desc, color = c.fg(0.35f), fontSize = 11.sp)
                        }
                        Icon(
                            Icons.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = c.fg(0.25f),
                        )
                    }
                    HorizontalDivider(color = c.fg(0.06f))
                }


            }
        } else {
            // ---- 二级：具体内容 ----
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                when (page) {
                    SettingsPage.SECURITY -> SecurityPage(
                        bioConfigured = bioConfigured,
                        onEnableBio = onEnableBio,
                        onDisableBio = onDisableBio,
                        autoLockMinutes = autoLockMinutes,
                        onAutoLockChange = onAutoLockChange,
                        onChangePassword = onChangePassword,
                    )
                    SettingsPage.APPEARANCE -> AppearancePage(
                        themeMode = themeMode,
                        onThemeModeChange = onThemeModeChange,
                        twoColumn = twoColumn,
                        onTwoColumnChange = onTwoColumnChange,
                        language = language,
                        onLanguageChange = onLanguageChange,
                    )
                    SettingsPage.DATA -> DataPage(
                        payload = payload,
                        onPruneClick = onPruneClick,
                        onExport = onExport,
                        onWipeAll = onWipeAll,
                        backups = backups,
                        onOpenBackupDir = onOpenBackupDir,
                    )
                    SettingsPage.TRASH -> AndroidRecycleBinPage(
                        payload = payload,
                        onRestorePassword = onRestorePassword,
                        onRestoreOtp = onRestoreOtp,
                        onPurgePassword = onPurgePassword,
                        onPurgeOtp = onPurgeOtp,
                    )
                    SettingsPage.SYNC -> SyncPage(
                        onOpenSync = onOpenSync,
                        syncConfigured = syncConfigured,
                    )
                    SettingsPage.ABOUT -> AboutPage()
                    // `current` 是 `SettingsPage?`（null = 停在分类列表）。
                    // 停在列表时上面已经渲染过别的分支了，这里什么都不做。
                    // 用 else 而不是 `null ->`：编译器说 null 不可达，
                    // 但 when 又要求穷尽——两个都满足只能写 else。
                    else -> {}
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 各页

@Composable
private fun SecurityPage(
    bioConfigured: Boolean,
    onEnableBio: () -> Unit,
    onDisableBio: () -> Unit,
    autoLockMinutes: Int,
    onAutoLockChange: (Int) -> Unit,
    onChangePassword: () -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    var showLockMenu by remember { mutableStateOf(false) }

    // 生物识别
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.of(vault.i18n.StringKey.SECURITY_BIOMETRIC), color = c.fg(1f), fontSize = 15.sp)
            Text(
                if (bioConfigured) s.of(vault.i18n.StringKey.ST_ENABLED) else s.of(vault.i18n.StringKey.ST_DISABLED),
                color = c.fg(0.4f), fontSize = 11.sp,
            )
        }
        vault.shared.VaultSwitch(
            checked = bioConfigured,
            onCheckedChange = { if (it) onEnableBio() else onDisableBio() },
            accent = c.accent,
            background = c.background,
            offTrack = c.fg(0.12f),
            offThumb = c.fg(0.45f),
            disabledTrack = c.fg(0.06f),
            disabledThumb = c.fg(0.2f),
        )
    }
    Text(
        s.of(vault.i18n.StringKey.SECURITY_BIOMETRIC_HINT),
        color = c.fg(0.3f), fontSize = 11.sp,
    )

    // 如实说明生物识别的安全边界（第 2 条的安卓版）。
    //
    // 注意：**不能照抄桌面端那条警告**。
    // Windows 那边 hello.bin 由 DPAPI 保护，只绑 Windows 账户，
    // 同账户进程能解出来；而安卓的 Keystore 密钥在 TEE 里，
    // 加上 app 沙箱，别的应用拿不到。两者威胁模型不同。
    //
    // 所以这里说的是安卓自己的边界：root / 调试模式会削弱它。
    Text(
        s.of(vault.i18n.StringKey.AS_BIO_LIMIT),
        color = c.fg(0.25f), fontSize = 10.sp,
        modifier = Modifier.padding(top = 4.dp),
    )

    Spacer(Modifier.height(14.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(10.dp))

    // 自动锁定
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { showLockMenu = true }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(s.of(vault.i18n.StringKey.SECURITY_AUTOLOCK), color = c.fg(1f), fontSize = 15.sp)
                Text(s.of(vault.i18n.StringKey.SECURITY_AUTOLOCK_HINT), color = c.fg(0.35f), fontSize = 11.sp)
            }
            Text(AndroidSettings.label(autoLockMinutes), color = c.accent, fontSize = 13.sp)
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = s.of(vault.i18n.StringKey.COMMON_SELECT),
                tint = c.fg(0.4f),
                modifier = Modifier.size(18.dp),
            )
        }

        DropdownMenu(
            expanded = showLockMenu,
            onDismissRequest = { showLockMenu = false },
        ) {
            listOf(0, 1, 5, 10, 15, 30, 60).forEach { m ->
                DropdownMenuItem(
                    text = {
                        Text(
                            AndroidSettings.label(m),
                            fontSize = 13.sp,
                            color = if (autoLockMinutes == m) c.accent else c.fg(0.8f),
                        )
                    },
                    onClick = {
                        onAutoLockChange(m)
                        showLockMenu = false
                    },
                )
            }
        }
    }

    if (autoLockMinutes == 0) {
        Spacer(Modifier.height(6.dp))
        Text(
            // 和桌面端一致，只把「电脑」换成「手机」。
            // 「密码库会一直保持解锁」这句有信息量——说明后果，
            // 只说「记得手动锁定」是提醒但没解释为什么重要。
            s.of(vault.i18n.StringKey.AS_AUTOLOCK_OFF_WARN),
            color = c.warning, fontSize = 11.sp,
        )
    }

    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 改主密码（B4）----
    Text(s.of(vault.i18n.StringKey.UNLOCK_PASSWORD_LABEL), color = c.fg(1f), fontSize = 15.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.AS_PW_CHANGE_NOTE),
        color = c.fg(0.35f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    AndroidVaultButton(
        onClick = onChangePassword,
        background = c.fg(0.06f),
        contentColor = c.accent,
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) { Text(s.of(vault.i18n.StringKey.SECURITY_CHANGE_PASSWORD), fontSize = 12.sp) }
}

@Composable
private fun AppearancePage(
    themeMode: vault.ui.ThemeMode,
    onThemeModeChange: (vault.ui.ThemeMode) -> Unit,
    twoColumn: Boolean,
    onTwoColumnChange: (Boolean) -> Unit,
    language: vault.i18n.Language,
    onLanguageChange: (vault.i18n.Language) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current

    Text(s.of(vault.i18n.StringKey.APPEARANCE_THEME), color = c.fg(1f), fontSize = 15.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.AS_THEME_SYSTEM_HINT),
        color = c.fg(0.35f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(12.dp))

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            vault.ui.ThemeMode.SYSTEM to s.of(vault.i18n.StringKey.ST_THEME_SYSTEM),
            vault.ui.ThemeMode.LIGHT to s.of(vault.i18n.StringKey.ST_THEME_LIGHT),
            vault.ui.ThemeMode.DARK to s.of(vault.i18n.StringKey.ST_THEME_DARK),
        ).forEach { (m, label) ->
            val selected = themeMode == m
            Row(
                Modifier.fillMaxWidth()
                    .background(
                        if (selected) c.accent.copy(alpha = 0.14f) else c.fg(0.04f),
                        RoundedCornerShape(10.dp),
                    )
                    .clickable { onThemeModeChange(m) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    color = if (selected) c.accent else c.fg(0.8f),
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                if (selected) {
                    Text("✓", color = c.accent, fontSize = 15.sp)
                }
            }
        }
    }

    Spacer(Modifier.height(20.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 双列显示 ----
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.of(vault.i18n.StringKey.APPEARANCE_TWO_COLUMN), color = c.fg(1f), fontSize = 15.sp)
            Text(
                s.of(vault.i18n.StringKey.AS_TWO_COLUMN_HINT),
                color = c.fg(0.35f), fontSize = 11.sp,
            )
        }
        vault.shared.VaultSwitch(
            checked = twoColumn,
            onCheckedChange = onTwoColumnChange,
            accent = c.accent,
            background = c.background,
            offTrack = c.fg(0.12f),
            offThumb = c.fg(0.45f),
            disabledTrack = c.fg(0.06f),
            disabledThumb = c.fg(0.2f),
        )
    }

    Spacer(Modifier.height(20.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 界面语言（B5）----
    Text(s.of(vault.i18n.StringKey.ST_LANGUAGE), color = c.fg(1f), fontSize = 15.sp)
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            vault.i18n.Language.ZH to "中文",
            vault.i18n.Language.EN to "English",
        ).forEach { (lang, label) ->
            AndroidVaultButton(
                onClick = { onLanguageChange(lang) },
                background = if (language == lang) c.accent.copy(alpha = 0.2f) else c.fg(0.05f),
                contentColor = if (language == lang) c.accent else c.fg(0.6f),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
            ) { Text(label, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun DataPage(
    payload: vault.model.VaultPayload,
    onPruneClick: (Int) -> Unit,
    onExport: (String) -> Unit,
    onWipeAll: () -> Unit,
    /** 库备份列表（方案 B，和桌面同一个数据源）。 */
    backups: List<vault.store.VaultBackups.Backup> = emptyList(),
    /** 打开备份所在文件夹。 */
    onOpenBackupDir: () -> Unit = {},
) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    val prunable = vault.merge.TombstonePruner.countPrunable(payload)

    Text(s.of(vault.i18n.StringKey.DATA_PRUNE_TITLE), color = c.fg(1f), fontSize = 15.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        if (prunable > 0) String.format(s.of(vault.i18n.StringKey.ST_PRUNE_AVAILABLE), prunable)
        else s.of(vault.i18n.StringKey.ST_PRUNE_NONE),
        color = c.fg(0.4f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    AndroidVaultButton(
        onClick = { if (prunable > 0) onPruneClick(prunable) },
        enabled = prunable > 0,
        background = c.fg(0.06f),
        contentColor = if (prunable > 0) c.accent else c.fg(0.3f),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(s.of(vault.i18n.StringKey.DATA_PRUNE_ACTION), fontSize = 12.sp)
    }

    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    Text(s.of(vault.i18n.StringKey.DATA_EXPORT_TITLE), color = c.fg(1f), fontSize = 15.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.ST_EXPORT_WARN_1) +
            s.of(vault.i18n.StringKey.ST_EXPORT_WARN_2),
        color = c.warning, fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AndroidVaultButton(
            onClick = { onExport("csv") },
            background = c.fg(0.06f),
            contentColor = c.accent,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) { Text(s.of(vault.i18n.StringKey.DATA_EXPORT_CSV), fontSize = 12.sp) }
        AndroidVaultButton(
            onClick = { onExport("json") },
            background = c.fg(0.06f),
            contentColor = c.accent,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) { Text(s.of(vault.i18n.StringKey.DATA_EXPORT_JSON), fontSize = 12.sp) }
    }

    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 库备份（方案 B）----
    //
    // 和桌面端同一节、同一顺序、同一组 key。
    // 字号按安卓数据页的策略（标题 15sp，正文 11-12sp），
    // 桌面那边是 14sp / 11-12sp —— 这是两端各自的整体字号差，
    // 不是这一节的特例。
    Text(s.of(vault.i18n.StringKey.DATA_BACKUP_TITLE), color = c.fg(1f), fontSize = 15.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.DATA_BACKUP_HINT),
        color = c.fg(0.4f), fontSize = 11.sp, lineHeight = 16.sp,
    )
    Spacer(Modifier.height(8.dp))

    if (backups.isEmpty()) {
        Text(
            s.of(vault.i18n.StringKey.DATA_BACKUP_EMPTY),
            color = c.fg(0.3f), fontSize = 11.sp,
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            backups.forEach { b ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        b.humanTime() ?: b.path.substringAfterLast('/'),
                        color = c.fg(0.75f), fontSize = 12.sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(b.humanSize(), color = c.fg(0.35f), fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        AndroidVaultButton(
            onClick = onOpenBackupDir,
            background = c.fg(0.06f),
            contentColor = c.accent,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) { Text(s.of(vault.i18n.StringKey.DATA_BACKUP_OPEN_DIR), fontSize = 12.sp) }
    }

    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 危险操作 ----
    //
    // 和桌面端同一位置、同一措辞。
    // 14sp 和桌面端一致。
    // 注意：安卓数据页其它标题是 15sp（比桌面大 1sp），
    // 那是安卓端的整体字号策略。但「危险操作」两端要完全一致，
    // 因为它是最需要用户注意的一节。
    Text(s.of(vault.i18n.StringKey.ST_DANGER), color = c.danger, fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.ST_WIPE_HINT),
        color = c.fg(0.4f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    AndroidVaultButton(
        onClick = onWipeAll,
        background = c.danger.copy(alpha = 0.12f),
        contentColor = c.danger,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) { Text(s.of(vault.i18n.StringKey.ST_WIPE_ACTION), fontSize = 12.sp) }
}

@Composable
private fun SyncPage(onOpenSync: () -> Unit, syncConfigured: Boolean) {

    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    Text(s.of(vault.i18n.StringKey.SYNC_TITLE), color = c.fg(1f), fontSize = 15.sp)
    Spacer(Modifier.height(4.dp))
    // 和桌面端一致：分「已配置 / 未配置」两种说明。
    // 之前安卓只有一句，用户看不出自己到底配没配。
    Text(
        if (syncConfigured) {
            s.of(vault.i18n.StringKey.ST_SYNC_CONFIGURED)
        } else {
            s.of(vault.i18n.StringKey.ST_SYNC_NOT_CONFIGURED)
        },
        color = c.fg(0.4f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(10.dp))
    AndroidVaultButton(
        onClick = onOpenSync,
        background = c.fg(0.06f),
        contentColor = c.accent,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) { Text(s.of(vault.i18n.StringKey.SYNC_OPEN_PANEL), fontSize = 12.sp) }
}

/**
 * 关于页的一行链接：左标签、右地址、最右箭头。
 *
 * 用 ACTION_VIEW 打开系统浏览器。没装浏览器时会抛异常，
 * runCatching 兜住——点了没反应总比崩溃好。
 */
@Composable
private fun AndroidAboutLink(label: String, url: String) {
    val c = LocalAndroidColors.current
    val ctx = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable {
                runCatching {
                    ctx.startActivity(
                        android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(url),
                        )
                    )
                }
            }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = c.fg(0.72f), fontSize = 13.sp)
        Spacer(Modifier.weight(1f))
        Text(url, color = c.accent, fontSize = 12.sp)
        Spacer(Modifier.width(6.dp))
        Text("\u203A", color = c.fg(0.35f), fontSize = 13.sp)
    }
}

@Composable
private fun AboutPage() {
    val s = LocalStrings.current
    val c = LocalAndroidColors.current
    var showLegal by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }
    // 字号和桌面端一致（用户要求「以桌面为准」）。
    //
    // 关键是层级差：标题 34sp（手机上比桌面 44 小，但比例一样），
    // 正文 12-15sp。把差距拉近会让整页糊成一片。
    Text(
        s.of(vault.i18n.StringKey.ST_TAB_ABOUT),
        color = c.fg(1f), fontSize = 34.sp,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        modifier = Modifier.padding(bottom = 14.dp),
    )

    // 产品名（不带版本号，版本在下面单独一行）
    Text(
        vault.legal.Legal.PRODUCT,
        color = c.fg(0.9f), fontSize = 13.sp,
    )
    Spacer(Modifier.height(5.dp))

    // 署名 · 版本
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(vault.Signature.credit(), color = c.fg(0.55f), fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            vault.Signature.versionLine(),
            color = c.fg(0.3f), fontSize = 11.sp,
        )
    }
    Spacer(Modifier.height(5.dp))

    // 项目简介（M 方案）
    Text(
        s.of(vault.i18n.StringKey.ST_VERSION_LINE),
        color = c.fg(0.45f), fontSize = 12.sp, lineHeight = 18.sp,
    )

    Spacer(Modifier.height(14.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 分组：项目 ----
    Text(
        s.of(vault.i18n.StringKey.ABOUT_GROUP_PROJECT),
        color = c.fg(0.72f), fontSize = 12.sp,
    )
    Spacer(Modifier.height(6.dp))
    AndroidAboutLink(
        label = s.of(vault.i18n.StringKey.ABOUT_GITHUB),
        url = vault.Signature.URL_GITHUB,
    )
    // 报 bug 入口，和桌面同一位置（GitHub 与 B 站之间）
    AndroidAboutLink(
        label = s.of(vault.i18n.StringKey.ABOUT_ISSUES),
        url = vault.Signature.URL_ISSUES,
    )
    AndroidAboutLink(
        label = s.of(vault.i18n.StringKey.ABOUT_BILIBILI),
        url = vault.Signature.URL_AUTHOR,
    )

    Spacer(Modifier.height(14.dp))
    HorizontalDivider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 分组：许可协议 ----
    Text(
        s.of(vault.i18n.StringKey.ABOUT_GROUP_LICENSE),
        color = c.fg(0.72f), fontSize = 12.sp,
    )
    Spacer(Modifier.height(5.dp))
    Text(
        s.of(vault.i18n.StringKey.ABOUT_LICENSE_SUB),
        color = c.fg(0.38f), fontSize = 12.sp,
    )
    Spacer(Modifier.height(8.dp))
    AndroidVaultButton(
        onClick = { showLegal = true },
        background = c.fg(0.06f),
        contentColor = c.accent,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) { Text(s.of(vault.i18n.StringKey.ST_VIEW), fontSize = 12.sp) }

    if (showLegal) {
        AndroidLegalDialog(
            english = LocalLanguage.current == vault.i18n.Language.EN,
            onDismiss = { showLegal = false },
        )
    }
}

