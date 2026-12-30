package com.example.ui.icons

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.AccountBox
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Lightweight icon registry backed exclusively by material-icons-core
 * (zero material-icons-extended APK bloat).
 */
object CyberIcons {
    val Folder: ImageVector get() = Icons.AutoMirrored.Rounded.List
    val ImageFile: ImageVector get() = Icons.Rounded.AccountBox
    val VideoFile: ImageVector get() = Icons.Rounded.PlayArrow
    val AudioFile: ImageVector get() = Icons.Rounded.Star
    val ArchiveZip: ImageVector get() = Icons.Rounded.Build
    val ApkPackage: ImageVector get() = Icons.Rounded.CheckCircle
    val FileDoc: ImageVector get() = Icons.Rounded.Info
    val Copy: ImageVector get() = Icons.Rounded.Share
    val MoveFile: ImageVector get() = Icons.Rounded.Edit
    val CloudDrive: ImageVector get() = Icons.Rounded.Home
    val Settings: ImageVector get() = Icons.Rounded.Settings
}
