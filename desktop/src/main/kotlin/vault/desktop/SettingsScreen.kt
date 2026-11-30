package vault.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Divider
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.Icon
import androidx.compose.material.Switch
import androidx.compose.material.SwitchDefaults
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 设置页的分类。
 *
 * 为什么从弹窗改成整页：设置项从 4 项涨到 8 项（安全 2 + 外观 1 +
 * 数据 2 + 同步 1 + 关于 1），弹窗里已经要滚动才能看完，
 * 而且「导出」「清理」这种带二次确认的操作放在窄弹窗里很局促。
 */
enum class SettingsTab(val labelKey: vault.i18n.StringKey) {
    SECURITY(vault.i18n.StringKey.ST_TAB_SECURITY),
    APPEARANCE(vault.i18n.StringKey.ST_TAB_APPEARANCE),
    DATA(vault.i18n.StringKey.ST_TAB_DATA),
    TRASH(vault.i18n.StringKey.ST_TAB_TRASH),
    SYNC(vault.i18n.StringKey.ST_TAB_SYNC),
    ABOUT(vault.i18n.StringKey.ST_TAB_ABOUT),
    ;

    /**
     * 显示名。
     *
     * 不能存成 `val label: String` 常量——enum 常量的初始化发生在
     * 类加载时，那时还没有 Compose 上下文，拿不到 LocalStrings。
     * 所以存 key，取的时候现算。
     */
    val label: String get() = vault.i18n.AppStrings.current.of(labelKey)
}

/**
 * 设置页（桌面端）。
 *
 * 布局：左边分类，右边内容。这是桌面软件的常规做法——
 * 窗口够宽，横向展开比纵向滚动更省事，也能一眼看到有哪几类设置。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,

    // ---- 安全 ----
    helloConfigured: Boolean,
    helloAvailable: Boolean,
    onHelloToggle: (Boolean) -> Unit,
    autoLockMinutes: Int,
    onAutoLockChange: (Int) -> Unit,
    onChangePassword: () -> Unit,

    // ---- 外观 ----
    themeMode: vault.ui.ThemeMode,
    onThemeModeChange: (vault.ui.ThemeMode) -> Unit,
    twoColumn: Boolean,
    onTwoColumnChange: (Boolean) -> Unit,
    language: vault.i18n.Language,
    onLanguageChange: (vault.i18n.Language) -> Unit,

    // ---- 数据 ----
    payload: vault.model.VaultPayload,
    prunableCount: Int,
    onPruneClick: () -> Unit,
    onExportCsv: () -> Unit,
    onExportJson: () -> Unit,
    /** 打开「清除所有数据」确认框。 */
    onWipeAll: () -> Unit,
    onRestorePassword: (String) -> Unit,
    onRestoreOtp: (String) -> Unit,
    onPurgePassword: (String) -> Unit,
    onPurgeOtp: (String) -> Unit,

    // ---- 同步 ----
    syncConfigured: Boolean,
    onOpenSync: () -> Unit,

    // ---- 库备份（方案 B）----
    /** 最近的库备份，按时间倒序。 */
    backups: List<vault.store.VaultBackups.Backup> = emptyList(),
    /** 打开备份所在文件夹。 */
    onOpenBackupDir: () -> Unit = {},
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var current by remember { mutableStateOf(SettingsTab.SECURITY) }

    Column(Modifier.fillMaxSize()) {
        // ---- 顶栏 ----
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 返回：用图标 + 文字，比单纯一个箭头好认
            Box(
                Modifier.clickable(onClick = onBack)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowLeft,
                        contentDescription = s.of(vault.i18n.StringKey.COMMON_BACK),
                        tint = c.accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(s.of(vault.i18n.StringKey.COMMON_BACK), color = c.accent, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(s.of(vault.i18n.StringKey.NAV_SETTINGS), color = c.fg(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Divider(color = c.fg(0.08f))

        Row(Modifier.fillMaxSize()) {
            // ---- 左栏：分类 ----
            Column(
                Modifier.width(150.dp).fillMaxHeight()
                    .padding(vertical = 10.dp, horizontal = 10.dp),
            ) {
                SettingsTab.entries.forEach { t ->
                    val selected = current == t
                    Row(
                        Modifier.fillMaxWidth()
                            .background(
                                if (selected) c.accent.copy(alpha = 0.14f) else c.fgBase.copy(alpha = 0f),
                                RoundedCornerShape(8.dp),
                            )
                            .clickable { current = t }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(
                            t.label,
                            color = if (selected) c.accent else c.fg(0.65f),
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                }
            }
            Divider(
                color = c.fg(0.08f),
                modifier = Modifier.width(1.dp).fillMaxHeight(),
            )

            // ---- 右栏：内容 ----
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                when (current) {
                    SettingsTab.SECURITY -> SecurityPane(
                        helloConfigured = helloConfigured,
                        helloAvailable = helloAvailable,
                        onHelloToggle = onHelloToggle,
                        autoLockMinutes = autoLockMinutes,
                        onAutoLockChange = onAutoLockChange,
                        onChangePassword = onChangePassword,
                    )
                    SettingsTab.APPEARANCE -> AppearancePane(
                        themeMode = themeMode,
                        onThemeModeChange = onThemeModeChange,
                        twoColumn = twoColumn,
                        onTwoColumnChange = onTwoColumnChange,
                        language = language,
                        onLanguageChange = onLanguageChange,
                    )
                    SettingsTab.DATA -> DataPane(
                        prunableCount = prunableCount,
                        onPruneClick = onPruneClick,
                        onExportCsv = onExportCsv,
                        onExportJson = onExportJson,
                        onWipeAll = onWipeAll,
                        backups = backups,
                        onOpenBackupDir = onOpenBackupDir,
                    )
                    SettingsTab.TRASH -> RecycleBinPane(
                        payload = payload,
                        onRestorePassword = onRestorePassword,
                        onRestoreOtp = onRestoreOtp,
                        onPurgePassword = onPurgePassword,
                        onPurgeOtp = onPurgeOtp,
                    )
                    SettingsTab.SYNC -> SyncPane(
                        syncConfigured = syncConfigured,
                        onOpenSync = onOpenSync,
                    )
                    SettingsTab.ABOUT -> AboutPane()
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 各分类

@Composable
private fun SecurityPane(
    helloConfigured: Boolean,
    helloAvailable: Boolean,
    onHelloToggle: (Boolean) -> Unit,
    autoLockMinutes: Int,
    onAutoLockChange: (Int) -> Unit,
    onChangePassword: () -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var showAutoLockMenu by remember { mutableStateOf(false) }

    PaneTitle(s.of(vault.i18n.StringKey.ST_TAB_SECURITY))

    // Windows Hello
    if (helloAvailable) {
        SettingRow(
            title = s.of(vault.i18n.StringKey.ST_HELLO_UNLOCK),
            subtitle = if (helloConfigured) s.of(vault.i18n.StringKey.ST_ENABLED) else s.of(vault.i18n.StringKey.ST_DISABLED),
        ) {
            vault.shared.VaultSwitch(
                checked = helloConfigured,
                onCheckedChange = onHelloToggle,
                accent = c.accent,
                background = c.background,
                offTrack = c.fg(0.12f),
                offThumb = c.fg(0.45f),
                disabledTrack = c.fg(0.06f),
                disabledThumb = c.fg(0.2f),
            )
        }
        // 如实说明 Hello 的安全边界（第 2 条）。
        //
        // 第三方审查（A-P5）指出：`hello.bin` 里的 DEK 由 DPAPI 保护，
        // 而 DPAPI 只绑 Windows 账户——同账户的恶意进程可以直接调
        // `CryptUnprotectData` 解出来，绕过 Windows Hello。
        //
        // 这不是 bug 是设计限制（要用 Hello 就没法绕开这个），
        // 但**必须告诉用户**，否则他会以为开了 Hello 就更安全。
        //
        // 选「说明」而不是「砍掉功能」：用户明确要免密解锁，
        // 说明限制比删功能负责。
        Text(
            s.of(vault.i18n.StringKey.ST_HELLO_LIMIT),
            color = c.fg(0.35f), fontSize = 10.sp,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        Divider(color = c.fg(0.06f), modifier = Modifier.padding(vertical = 10.dp))
    }

    // 自动锁定
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { showAutoLockMenu = true }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(s.of(vault.i18n.StringKey.SECURITY_AUTOLOCK), color = c.fg(1f), fontSize = 14.sp)
                Text(
                    s.of(vault.i18n.StringKey.SECURITY_AUTOLOCK_HINT),
                    color = c.fg(0.35f), fontSize = 11.sp,
                )
            }
            Text(DesktopSettings.label(autoLockMinutes), color = c.accent, fontSize = 13.sp)
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Filled.KeyboardArrowDown,
                contentDescription = s.of(vault.i18n.StringKey.COMMON_SELECT),
                tint = c.fg(0.4f),
                modifier = Modifier.size(18.dp),
            )
        }

        DropdownMenu(
            expanded = showAutoLockMenu,
            onDismissRequest = { showAutoLockMenu = false },
        ) {
            DesktopSettings.CHOICES.forEach { m ->
                DropdownMenuItem(onClick = {
                    onAutoLockChange(m)
                    showAutoLockMenu = false
                }) {
                    Text(
                        DesktopSettings.label(m),
                        fontSize = 13.sp,
                        color = if (autoLockMinutes == m) c.accent else c.fg(0.8f),
                    )
                }
            }
        }
    }

    if (autoLockMinutes == 0) {
        Spacer(Modifier.height(6.dp))
        Text(
            s.of(vault.i18n.StringKey.ST_AUTOLOCK_OFF_WARN),
            color = c.warning, fontSize = 11.sp,
        )
    }

    Spacer(Modifier.height(16.dp))
    Divider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 改主密码（B4）----
    Text(s.of(vault.i18n.StringKey.UNLOCK_PASSWORD_LABEL), color = c.fg(1f), fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.ST_PW_CHANGE_NOTE),
        color = c.fg(0.35f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    ActionButton(s.of(vault.i18n.StringKey.ST_CHANGE_PW), onClick = onChangePassword)
}

@Composable
private fun AppearancePane(
    themeMode: vault.ui.ThemeMode,
    onThemeModeChange: (vault.ui.ThemeMode) -> Unit,
    twoColumn: Boolean,
    onTwoColumnChange: (Boolean) -> Unit,
    language: vault.i18n.Language,
    onLanguageChange: (vault.i18n.Language) -> Unit,
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    PaneTitle(s.of(vault.i18n.StringKey.ST_TAB_APPEARANCE))

    Text(s.of(vault.i18n.StringKey.APPEARANCE_THEME), color = c.fg(1f), fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.ST_THEME_SYSTEM_HINT),
        color = c.fg(0.35f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            vault.ui.ThemeMode.SYSTEM to s.of(vault.i18n.StringKey.ST_THEME_SYSTEM),
            vault.ui.ThemeMode.LIGHT to s.of(vault.i18n.StringKey.ST_THEME_LIGHT),
            vault.ui.ThemeMode.DARK to s.of(vault.i18n.StringKey.ST_THEME_DARK),
        ).forEach { (m, label) ->
            VaultButton(
                onClick = { onThemeModeChange(m) },
                background = if (themeMode == m) c.accent.copy(alpha = 0.2f) else c.fg(0.05f),
                contentColor = if (themeMode == m) c.accent else c.fg(0.6f),
                shape = RoundedCornerShape(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 14.dp, vertical = 7.dp,
                ),
            ) {
                Text(label, fontSize = 12.sp)
            }
        }
    }

    Spacer(Modifier.height(20.dp))
    Divider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 双列显示 ----
    SettingRow(
        title = s.of(vault.i18n.StringKey.ST_TWO_COLUMN),
        subtitle = s.of(vault.i18n.StringKey.ST_TWO_COLUMN_HINT),
    ) {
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
    Divider(color = c.fg(0.06f))
    Spacer(Modifier.height(12.dp))

    // ---- 界面语言（B5）----
    Text(s.of(vault.i18n.StringKey.ST_LANGUAGE), color = c.fg(1f), fontSize = 14.sp)
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            vault.i18n.Language.ZH to "中文",
            vault.i18n.Language.EN to "English",
        ).forEach { (lang, label) ->
            VaultButton(
                onClick = { onLanguageChange(lang) },
                background = if (language == lang) c.accent.copy(alpha = 0.2f) else c.fg(0.05f),
                contentColor = if (language == lang) c.accent else c.fg(0.6f),
                shape = RoundedCornerShape(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 14.dp, vertical = 7.dp,
                ),
            ) { Text(label, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun DataPane(
    prunableCount: Int,
    onPruneClick: () -> Unit,
    onExportCsv: () -> Unit,
    onExportJson: () -> Unit,
    onWipeAll: () -> Unit,
    /** 库备份列表（方案 B：只让用户看见，恢复仍手动）。 */
    backups: List<vault.store.VaultBackups.Backup> = emptyList(),
    /** 打开备份所在文件夹。 */
    onOpenBackupDir: () -> Unit = {},
) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    PaneTitle(s.of(vault.i18n.StringKey.ST_TAB_DATA))

    // ---- 清理墓碑 ----
    Text(s.of(vault.i18n.StringKey.DATA_PRUNE_TITLE), color = c.fg(1f), fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        if (prunableCount > 0) {
            String.format(s.of(vault.i18n.StringKey.ST_PRUNE_AVAILABLE), prunableCount)
        } else {
            s.of(vault.i18n.StringKey.ST_PRUNE_NONE)
        },
        color = c.fg(0.4f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    ActionButton(
        label = s.of(vault.i18n.StringKey.ST_PRUNE_NOW),
        enabled = prunableCount > 0,
        onClick = onPruneClick,
    )

    Divider(color = c.fg(0.06f), modifier = Modifier.padding(vertical = 16.dp))

    // ---- 导出 ----
    Text(s.of(vault.i18n.StringKey.DATA_EXPORT_TITLE), color = c.fg(1f), fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.ST_EXPORT_WARN_1) +
            s.of(vault.i18n.StringKey.ST_EXPORT_WARN_2),
        color = c.warning, fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton(s.of(vault.i18n.StringKey.ST_EXPORT_CSV), onClick = onExportCsv)
        ActionButton(s.of(vault.i18n.StringKey.ST_EXPORT_JSON), onClick = onExportJson)
    }

    Divider(color = c.fg(0.06f), modifier = Modifier.padding(vertical = 16.dp))

    // ---- 库备份（方案 B）----
    //
    // 接管时自动生成 vault.db.bak-*，但用户基本不知道它存在
    // （接管成功只 toast 一句，几秒就没）。
    //
    // 这里只做「看得见」：列出来、给时间大小、能一键打开文件夹。
    // **不做一键恢复**——回滚要问旧库主密码（接管换了 keyring），
    // 那是又一个验密入口，出错概率和接管本身一样高。
    Text(s.of(vault.i18n.StringKey.DATA_BACKUP_TITLE), color = c.fg(1f), fontSize = 14.sp)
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
        ActionButton(
            label = s.of(vault.i18n.StringKey.DATA_BACKUP_OPEN_DIR),
            onClick = onOpenBackupDir,
        )
    }

    Divider(color = c.fg(0.06f), modifier = Modifier.padding(vertical = 16.dp))

    // ---- 危险操作 ----
    //
    // 单独一节、红色。它和上面那些不是一回事：
    // 清理墓碑删的是「已经删掉的记录」，导出是把数据拿出来，
    // 这里是把整个库抹掉。
    Text(s.of(vault.i18n.StringKey.ST_DANGER), color = c.danger, fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        s.of(vault.i18n.StringKey.ST_WIPE_HINT),
        color = c.fg(0.4f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    ActionButton(label = s.of(vault.i18n.StringKey.ST_WIPE_ACTION), danger = true, onClick = onWipeAll)
}

@Composable
private fun SyncPane(syncConfigured: Boolean, onOpenSync: () -> Unit) {

    val s = LocalStrings.current
    val c = LocalVaultColors.current
    PaneTitle(s.of(vault.i18n.StringKey.ST_TAB_SYNC))

    Text(s.of(vault.i18n.StringKey.SYNC_TITLE), color = c.fg(1f), fontSize = 14.sp)
    Spacer(Modifier.height(4.dp))
    Text(
        if (syncConfigured) s.of(vault.i18n.StringKey.ST_SYNC_CONFIGURED)
        else s.of(vault.i18n.StringKey.ST_SYNC_NOT_CONFIGURED),
        color = c.fg(0.4f), fontSize = 11.sp,
    )
    Spacer(Modifier.height(8.dp))
    ActionButton(if (syncConfigured) s.of(vault.i18n.StringKey.ST_OPEN_SYNC) else s.of(vault.i18n.StringKey.ST_CONFIG_SYNC), onClick = onOpenSync)
}

@Composable
private fun AboutPane() {
    val s = LocalStrings.current
    val c = LocalVaultColors.current
    var showLegal by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }

    // ================= 关于页 =================
    //
    // 字号是**照着一轮轮效果图定下来的**，不要随意统一。
    //
    // 关键在层级差：标题 44sp，正文 13-16sp，比例约 3:1。
    // 试着把它们拉近（比如标题 28、正文 16）会让整页糊成一片——
    // 这个已经试错过一次了。
    PaneTitleRaw(s.of(vault.i18n.StringKey.ST_TAB_ABOUT))

    // 产品名（不带版本号，版本在下面单独一行）
    Text(
        vault.legal.Legal.PRODUCT,
        color = c.fg(0.9f), fontSize = 14.sp,
    )
    Spacer(Modifier.height(6.dp))

    // 署名 · 版本
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(vault.Signature.credit(), color = c.fg(0.55f), fontSize = 16.sp)
        Spacer(Modifier.width(10.dp))
        Text(
            vault.Signature.versionLine(),
            color = c.fg(0.3f), fontSize = 12.sp,
        )
    }
    Spacer(Modifier.height(6.dp))

    // 项目简介（M 方案）
    Text(
        s.of(vault.i18n.StringKey.ST_VERSION_LINE),
        color = c.fg(0.45f), fontSize = 13.sp, lineHeight = 20.sp,
    )

    Spacer(Modifier.height(16.dp))
    Divider(color = c.fg(0.06f))
    Spacer(Modifier.height(14.dp))

    // ---- 分组：项目 ----
    Text(
        s.of(vault.i18n.StringKey.ABOUT_GROUP_PROJECT),
        color = c.fg(0.72f), fontSize = 13.sp,
    )
    Spacer(Modifier.height(8.dp))
    AboutLinkRow(
        label = s.of(vault.i18n.StringKey.ABOUT_GITHUB),
        url = vault.Signature.URL_GITHUB,
    )
    Spacer(Modifier.height(4.dp))
    // 报 bug 的入口放在项目这一组里，和 GitHub 挨着——
    // 用户想反馈问题时，第一反应就是找「项目」那一栏。
    AboutLinkRow(
        label = s.of(vault.i18n.StringKey.ABOUT_ISSUES),
        url = vault.Signature.URL_ISSUES,
    )
    Spacer(Modifier.height(4.dp))
    AboutLinkRow(
        label = s.of(vault.i18n.StringKey.ABOUT_BILIBILI),
        url = vault.Signature.URL_AUTHOR,
    )

    Spacer(Modifier.height(16.dp))
    Divider(color = c.fg(0.06f))
    Spacer(Modifier.height(14.dp))

    // ---- 分组：许可协议 ----
    //
    // 只放入口，不铺全文：全文一千多字，铺进来会把设置页撑得很长，
    // 而且用户只在需要时才看。
    Text(
        s.of(vault.i18n.StringKey.ABOUT_GROUP_LICENSE),
        color = c.fg(0.72f), fontSize = 13.sp,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        s.of(vault.i18n.StringKey.ABOUT_LICENSE_SUB),
        color = c.fg(0.38f), fontSize = 13.sp,
    )
    Spacer(Modifier.height(10.dp))
    ActionButton(label = s.of(vault.i18n.StringKey.ST_VIEW), onClick = { showLegal = true })

    if (showLegal) {
        LegalDialog(
            english = LocalLanguage.current == vault.i18n.Language.EN,
            onDismiss = { showLegal = false },
        )
    }
}

// ---------------------------------------------------------------- 小组件

/**
 * 大号窗格标题（44sp）。
 *
 * 和 [PaneTitle] 的区别只是字号——关于页需要更大的锚点。
 * 不合并成一个带参数的函数，是因为其他页都固定用 20sp，
 * 多一个参数反而容易在别处误传。
 */
@Composable
private fun PaneTitleRaw(text: String) {
    val c = LocalVaultColors.current
    Text(
        text,
        color = c.fg(1f), fontSize = 44.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 18.dp),
    )
}

/**
 * 关于页的一行链接：左标签、右地址、最右箭头。
 *
 * 地址**完整显示**而不是藏在按钮里，是为了截图——
 * 如果有人把这一页截下来发出去，看图的人能直接读出地址。
 */
@Composable
private fun AboutLinkRow(label: String, url: String) {
    val c = LocalVaultColors.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable {
                // 打开系统浏览器。无头环境会抛，兜住即可。
                runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
            }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = c.fg(0.72f), fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        Text(url, color = c.accent, fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        Text("\u203A", color = c.fg(0.35f), fontSize = 14.sp)
    }
}

@Composable
private fun PaneTitle(text: String) {
    val c = LocalVaultColors.current
    Text(text, color = c.fg(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String? = null,
    trailing: @Composable () -> Unit,
) {
    val c = LocalVaultColors.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.fg(1f), fontSize = 14.sp)
            if (subtitle != null) {
                Text(subtitle, color = c.fg(0.4f), fontSize = 11.sp)
            }
        }
        trailing()
    }
}

@Composable
private fun ActionButton(
    label: String,
    enabled: Boolean = true,
    /** 危险操作用红色，提示这一下和别的不一样。 */
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalVaultColors.current
    VaultButton(
        onClick = onClick,
        enabled = enabled,
        background = if (danger) c.danger.copy(alpha = 0.12f) else c.fg(0.06f),
        contentColor = when {
            !enabled -> c.fg(0.3f)
            danger -> c.danger
            else -> c.accent
        },
        shape = RoundedCornerShape(8.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 14.dp, vertical = 6.dp,
        ),
    ) {
        Text(label, fontSize = 12.sp)
    }
}
