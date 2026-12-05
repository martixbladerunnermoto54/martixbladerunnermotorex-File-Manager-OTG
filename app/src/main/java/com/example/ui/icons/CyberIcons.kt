package com.example.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Compact custom 24dp vector icons to avoid importing `material-icons-extended`
 * and keep the release APK ultra-lightweight.
 */
object CyberIcons {

    val Usb: ImageVector by lazy {
        icon("Usb") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(15f, 7f)
                verticalLineTo(11f)
                horizontalLineTo(16f)
                verticalLineTo(13f)
                horizontalLineTo(13f)
                verticalLineTo(5f)
                horizontalLineTo(15f)
                lineTo(12f, 1f)
                lineTo(9f, 5f)
                horizontalLineTo(11f)
                verticalLineTo(13f)
                horizontalLineTo(8f)
                verticalLineTo(10.93f)
                curveTo(8.7f, 10.56f, 9.2f, 9.85f, 9.2f, 9f)
                curveTo(9.2f, 7.79f, 8.21f, 6.8f, 7f, 6.8f)
                curveTo(5.79f, 6.8f, 4.8f, 7.79f, 4.8f, 9f)
                curveTo(4.8f, 9.85f, 5.3f, 10.56f, 6f, 10.93f)
                verticalLineTo(13f)
                curveTo(6f, 14.11f, 6.89f, 15f, 8f, 15f)
                horizontalLineTo(11f)
                verticalLineTo(18.05f)
                curveTo(10.29f, 18.42f, 9.8f, 19.15f, 9.8f, 20f)
                curveTo(9.8f, 21.21f, 10.79f, 22.2f, 12f, 22.2f)
                curveTo(13.21f, 22.2f, 14.2f, 21.21f, 14.2f, 20f)
                curveTo(14.2f, 19.15f, 13.71f, 18.42f, 13f, 18.05f)
                verticalLineTo(15f)
                horizontalLineTo(16f)
                curveTo(17.11f, 15f, 18f, 14.11f, 18f, 13f)
                verticalLineTo(11f)
                horizontalLineTo(19f)
                verticalLineTo(7f)
                horizontalLineTo(15f)
                close()
            }
        }
    }

    val Folder: ImageVector by lazy {
        icon("Folder") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(10f, 4f)
                horizontalLineTo(4f)
                curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f)
                verticalLineTo(18f)
                curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f)
                horizontalLineTo(20f)
                curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f)
                verticalLineTo(8f)
                curveTo(22f, 6.9f, 21.1f, 6f, 20f, 6f)
                horizontalLineTo(12f)
                lineTo(10f, 4f)
                close()
            }
        }
    }

    val NewFolder: ImageVector by lazy {
        icon("NewFolder") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(20f, 6f)
                horizontalLineTo(12f)
                lineTo(10f, 4f)
                horizontalLineTo(4f)
                curveTo(2.89f, 4f, 2.01f, 4.89f, 2.01f, 6f)
                lineTo(2f, 18f)
                curveTo(2f, 19.11f, 2.89f, 20f, 4f, 20f)
                horizontalLineTo(20f)
                curveTo(21.11f, 20f, 22f, 19.11f, 22f, 18f)
                verticalLineTo(8f)
                curveTo(22f, 6.89f, 21.11f, 6f, 20f, 6f)
                close()
                moveTo(19f, 14f)
                horizontalLineTo(16f)
                verticalLineTo(17f)
                horizontalLineTo(14f)
                verticalLineTo(14f)
                horizontalLineTo(11f)
                verticalLineTo(12f)
                horizontalLineTo(14f)
                verticalLineTo(9f)
                horizontalLineTo(16f)
                verticalLineTo(12f)
                horizontalLineTo(19f)
                verticalLineTo(14f)
                close()
            }
        }
    }

    val FileDoc: ImageVector by lazy {
        icon("FileDoc") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(14f, 2f)
                horizontalLineTo(6f)
                curveTo(4.9f, 2f, 4f, 2.9f, 4f, 4f)
                verticalLineTo(20f)
                curveTo(4f, 21.1f, 4.9f, 22f, 6f, 22f)
                horizontalLineTo(18f)
                curveTo(19.1f, 22f, 20f, 21.1f, 20f, 20f)
                verticalLineTo(8f)
                lineTo(14f, 2f)
                close()
                moveTo(16f, 18f)
                horizontalLineTo(8f)
                verticalLineTo(16f)
                horizontalLineTo(16f)
                verticalLineTo(18f)
                close()
                moveTo(16f, 14f)
                horizontalLineTo(8f)
                verticalLineTo(12f)
                horizontalLineTo(16f)
                verticalLineTo(14f)
                close()
                moveTo(13f, 9f)
                verticalLineTo(3.5f)
                lineTo(18.5f, 9f)
                horizontalLineTo(13f)
                close()
            }
        }
    }

    val ImageFile: ImageVector by lazy {
        icon("ImageFile") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(21f, 19f)
                verticalLineTo(5f)
                curveTo(21f, 3.9f, 20.1f, 3f, 19f, 3f)
                horizontalLineTo(5f)
                curveTo(3.9f, 3f, 3f, 3.9f, 3f, 5f)
                verticalLineTo(19f)
                curveTo(3f, 20.1f, 3.9f, 21f, 5f, 21f)
                horizontalLineTo(19f)
                curveTo(20.1f, 21f, 21f, 20.1f, 21f, 19f)
                close()
                moveTo(8.5f, 13.5f)
                lineTo(11f, 16.51f)
                lineTo(14.5f, 12f)
                lineTo(19f, 18f)
                horizontalLineTo(5f)
                lineTo(8.5f, 13.5f)
                close()
            }
        }
    }

    val VideoFile: ImageVector by lazy {
        icon("VideoFile") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(18f, 4f)
                lineTo(20f, 8f)
                horizontalLineTo(17f)
                lineTo(15f, 4f)
                horizontalLineTo(13f)
                lineTo(15f, 8f)
                horizontalLineTo(12f)
                lineTo(10f, 4f)
                horizontalLineTo(8f)
                lineTo(10f, 8f)
                horizontalLineTo(7f)
                lineTo(5f, 4f)
                horizontalLineTo(4f)
                curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f)
                verticalLineTo(18f)
                curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f)
                horizontalLineTo(20f)
                curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f)
                verticalLineTo(4f)
                horizontalLineTo(18f)
                close()
            }
        }
    }

    val AudioFile: ImageVector by lazy {
        icon("AudioFile") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 3f)
                verticalLineTo(13.55f)
                curveTo(11.41f, 13.21f, 10.73f, 13f, 10f, 13f)
                curveTo(7.79f, 13f, 6f, 14.79f, 6f, 17f)
                curveTo(6f, 19.21f, 7.79f, 21f, 10f, 21f)
                curveTo(12.21f, 21f, 14f, 19.21f, 14f, 17f)
                verticalLineTo(7f)
                horizontalLineTo(18f)
                verticalLineTo(3f)
                horizontalLineTo(12f)
                close()
            }
        }
    }

    val ArchiveZip: ImageVector by lazy {
        icon("ArchiveZip") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(20f, 6f)
                horizontalLineTo(12f)
                lineTo(10f, 4f)
                horizontalLineTo(4f)
                curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f)
                verticalLineTo(18f)
                curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f)
                horizontalLineTo(20f)
                curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f)
                verticalLineTo(8f)
                curveTo(22f, 6.9f, 21.1f, 6f, 20f, 6f)
                close()
                moveTo(18f, 12f)
                horizontalLineTo(16f)
                verticalLineTo(14f)
                horizontalLineTo(18f)
                verticalLineTo(16f)
                horizontalLineTo(16f)
                verticalLineTo(18f)
                horizontalLineTo(14f)
                verticalLineTo(16f)
                horizontalLineTo(16f)
                verticalLineTo(14f)
                horizontalLineTo(14f)
                verticalLineTo(12f)
                horizontalLineTo(16f)
                verticalLineTo(10f)
                horizontalLineTo(14f)
                verticalLineTo(8f)
                horizontalLineTo(16f)
                verticalLineTo(10f)
                horizontalLineTo(18f)
                verticalLineTo(12f)
                close()
            }
        }
    }

    val ApkPackage: ImageVector by lazy {
        icon("ApkPackage") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(17.6f, 9.48f)
                lineTo(19.44f, 6.3f)
                curveTo(19.6f, 6.03f, 19.5f, 5.68f, 19.23f, 5.52f)
                curveTo(18.96f, 5.36f, 18.61f, 5.46f, 18.45f, 5.73f)
                lineTo(16.58f, 8.96f)
                curveTo(15.19f, 8.35f, 13.64f, 8f, 12f, 8f)
                curveTo(10.36f, 8f, 8.81f, 8.35f, 7.42f, 8.96f)
                lineTo(5.55f, 5.73f)
                curveTo(5.39f, 5.46f, 5.04f, 5.36f, 4.77f, 5.52f)
                curveTo(4.5f, 5.68f, 4.4f, 6.03f, 4.56f, 6.3f)
                lineTo(6.4f, 9.48f)
                curveTo(3.3f, 11.25f, 1.28f, 14.44f, 1f, 18f)
                horizontalLineTo(23f)
                curveTo(22.72f, 14.44f, 20.7f, 11.25f, 17.6f, 9.48f)
                close()
                moveTo(7f, 15.25f)
                curveTo(6.31f, 15.25f, 5.75f, 14.69f, 5.75f, 14f)
                curveTo(5.75f, 13.31f, 6.31f, 12.75f, 7f, 12.75f)
                curveTo(7.69f, 12.75f, 8.25f, 13.31f, 8.25f, 14f)
                curveTo(8.25f, 14.69f, 7.69f, 15.25f, 7f, 15.25f)
                close()
                moveTo(17f, 15.25f)
                curveTo(16.31f, 15.25f, 15.75f, 14.69f, 15.75f, 14f)
                curveTo(15.75f, 13.31f, 16.31f, 12.75f, 17f, 12.75f)
                curveTo(17.69f, 12.75f, 18.25f, 13.31f, 18.25f, 14f)
                curveTo(18.25f, 14.69f, 17.69f, 15.25f, 17f, 15.25f)
                close()
            }
        }
    }

    val GridView: ImageVector by lazy {
        icon("GridView") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 3f); horizontalLineTo(11f); verticalLineTo(11f); horizontalLineTo(3f); close()
                moveTo(13f, 3f); horizontalLineTo(21f); verticalLineTo(11f); horizontalLineTo(13f); close()
                moveTo(3f, 13f); horizontalLineTo(11f); verticalLineTo(21f); horizontalLineTo(3f); close()
                moveTo(13f, 13f); horizontalLineTo(21f); verticalLineTo(21f); horizontalLineTo(13f); close()
            }
        }
    }

    val SortLines: ImageVector by lazy {
        icon("SortLines") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 18f); horizontalLineTo(9f); verticalLineTo(16f); horizontalLineTo(3f); close()
                moveTo(3f, 6f); verticalLineTo(8f); horizontalLineTo(21f); verticalLineTo(6f); close()
                moveTo(3f, 13f); horizontalLineTo(15f); verticalLineTo(11f); horizontalLineTo(3f); close()
            }
        }
    }

    val Copy: ImageVector by lazy {
        icon("Copy") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(16f, 1f); horizontalLineTo(4f); curveTo(2.9f, 1f, 2f, 1.9f, 2f, 3f)
                verticalLineTo(17f); horizontalLineTo(4f); verticalLineTo(3f); horizontalLineTo(16f); close()
                moveTo(19f, 5f); horizontalLineTo(8f); curveTo(6.9f, 5f, 6f, 5.9f, 6f, 7f)
                verticalLineTo(21f); curveTo(6f, 22.1f, 6.9f, 23f, 8f, 23f); horizontalLineTo(19f)
                curveTo(20.1f, 23f, 21f, 22.1f, 21f, 21f); verticalLineTo(7f); curveTo(21f, 5.9f, 20.1f, 5f, 19f, 5f)
                close()
                moveTo(19f, 21f); horizontalLineTo(8f); verticalLineTo(7f); horizontalLineTo(19f); close()
            }
        }
    }

    val MoveFile: ImageVector by lazy {
        icon("MoveFile") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(20f, 6f); horizontalLineTo(12f); lineTo(10f, 4f); horizontalLineTo(4f)
                curveTo(2.9f, 4f, 2f, 4.9f, 2f, 6f); verticalLineTo(18f); curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f)
                horizontalLineTo(20f); curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f); verticalLineTo(8f)
                curveTo(22f, 6.9f, 21.1f, 6f, 20f, 6f); close()
                moveTo(14f, 18f); verticalLineTo(15f); horizontalLineTo(10f); verticalLineTo(13f)
                horizontalLineTo(14f); verticalLineTo(10f); lineTo(18f, 14f); lineTo(14f, 18f); close()
            }
        }
    }

    val SwapTab: ImageVector by lazy {
        icon("SwapTab") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6.99f, 11f); lineTo(3f, 15f); lineTo(6.99f, 19f); verticalLineTo(16f)
                horizontalLineTo(14f); verticalLineTo(14f); horizontalLineTo(6.99f); close()
                moveTo(21f, 9f); lineTo(17.01f, 5f); verticalLineTo(8f); horizontalLineTo(10f)
                verticalLineTo(10f); horizontalLineTo(17.01f); verticalLineTo(13f); close()
            }
        }
    }

    val PhoneStorage: ImageVector by lazy {
        icon("PhoneStorage") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(17f, 1.01f); lineTo(7f, 1f); curveTo(5.9f, 1f, 5f, 1.9f, 5f, 3f)
                verticalLineTo(21f); curveTo(5f, 22.1f, 5.9f, 23f, 7f, 23f); horizontalLineTo(17f)
                curveTo(18.1f, 23f, 19f, 22.1f, 19f, 21f); verticalLineTo(3f)
                curveTo(19f, 1.9f, 18.1f, 1.01f, 17f, 1.01f); close()
                moveTo(17f, 19f); horizontalLineTo(7f); verticalLineTo(5f); horizontalLineTo(17f); close()
            }
        }
    }

    val EyeHidden: ImageVector by lazy {
        icon("EyeHidden") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 4.5f)
                curveTo(7f, 4.5f, 2.73f, 7.61f, 1f, 12f)
                curveTo(2.73f, 16.39f, 7f, 19.5f, 12f, 19.5f)
                curveTo(17f, 19.5f, 21.27f, 16.39f, 23f, 12f)
                curveTo(21.27f, 7.61f, 17f, 4.5f, 12f, 4.5f)
                close()
                moveTo(12f, 17f)
                curveTo(9.24f, 17f, 7f, 14.76f, 7f, 12f)
                curveTo(7f, 9.24f, 9.24f, 7f, 12f, 7f)
                curveTo(14.76f, 7f, 17f, 9.24f, 17f, 12f)
                curveTo(17f, 14.76f, 14.76f, 17f, 12f, 17f)
                close()
                moveTo(12f, 9f)
                curveTo(10.34f, 9f, 9f, 10.34f, 9f, 12f)
                curveTo(9f, 13.66f, 10.34f, 15f, 12f, 15f)
                curveTo(13.66f, 15f, 15f, 13.66f, 15f, 12f)
                curveTo(15f, 10.34f, 13.66f, 9f, 12f, 9f)
                close()
            }
        }
    }

    val Palette: ImageVector by lazy {
        icon("Palette") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 3f)
                curveTo(7.03f, 3f, 3f, 7.03f, 3f, 12f)
                curveTo(3f, 16.97f, 7.03f, 21f, 12f, 21f)
                curveTo(12.83f, 21f, 13.5f, 20.33f, 13.5f, 19.5f)
                curveTo(13.5f, 19.11f, 13.35f, 18.76f, 13.11f, 18.49f)
                curveTo(12.88f, 18.23f, 12.73f, 17.88f, 12.73f, 17.5f)
                curveTo(12.73f, 16.67f, 13.4f, 16f, 14.23f, 16f)
                horizontalLineTo(16f)
                curveTo(19.31f, 16f, 22f, 13.31f, 22f, 10f)
                curveTo(22f, 6.13f, 17.52f, 3f, 12f, 3f)
                close()
                moveTo(6.5f, 12f); curveTo(5.67f, 12f, 5f, 11.33f, 5f, 10.5f); curveTo(5f, 9.67f, 5.67f, 9f, 6.5f, 9f); curveTo(7.33f, 9f, 8f, 9.67f, 8f, 10.5f); curveTo(8f, 11.33f, 7.33f, 12f, 6.5f, 12f); close()
                moveTo(9.5f, 8f); curveTo(8.67f, 8f, 8f, 7.33f, 8f, 6.5f); curveTo(8f, 5.67f, 8.67f, 5f, 9.5f, 5f); curveTo(10.33f, 5f, 11f, 5.67f, 11f, 6.5f); curveTo(11f, 7.33f, 10.33f, 8f, 9.5f, 8f); close()
                moveTo(14.5f, 8f); curveTo(13.67f, 8f, 13f, 7.33f, 13f, 6.5f); curveTo(13f, 5.67f, 13.67f, 5f, 14.5f, 5f); curveTo(15.33f, 5f, 16f, 5.67f, 16f, 6.5f); curveTo(16f, 7.33f, 15.33f, 8f, 14.5f, 8f); close()
                moveTo(17.5f, 12f); curveTo(16.67f, 12f, 16f, 11.33f, 16f, 10.5f); curveTo(16f, 9.67f, 16.67f, 9f, 17.5f, 9f); curveTo(18.33f, 9f, 19f, 9.67f, 19f, 10.5f); curveTo(19f, 11.33f, 18.33f, 12f, 17.5f, 12f); close()
            }
        }
    }

    val OpenExternal: ImageVector by lazy {
        icon("OpenExternal") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(19f, 19f); horizontalLineTo(5f); verticalLineTo(5f); horizontalLineTo(12f)
                verticalLineTo(3f); horizontalLineTo(5f); curveTo(3.89f, 3f, 3f, 3.9f, 3f, 5f)
                verticalLineTo(19f); curveTo(3f, 20.1f, 3.89f, 21f, 5f, 21f); horizontalLineTo(19f)
                curveTo(20.1f, 21f, 21f, 20.1f, 21f, 19f); verticalLineTo(12f); horizontalLineTo(19f); close()
                moveTo(14f, 3f); verticalLineTo(5f); horizontalLineTo(17.59f); lineTo(7.76f, 14.83f)
                lineTo(9.17f, 16.24f); lineTo(19f, 6.41f); verticalLineTo(10f); horizontalLineTo(21f)
                verticalLineTo(3f); close()
            }
        }
    }

    val RadioUnchecked: ImageVector by lazy {
        icon("RadioUnchecked") {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3f)
                arcTo(9f, 9f, 0f, true, true, 11.99f, 3f)
                close()
            }
        }
    }

    val SelectAllBox: ImageVector by lazy {
        icon("SelectAllBox") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 5f); horizontalLineTo(5f); verticalLineTo(3f); curveTo(3.9f, 3f, 3f, 3.9f, 3f, 5f); close()
                moveTo(3f, 13f); horizontalLineTo(5f); verticalLineTo(11f); horizontalLineTo(3f); close()
                moveTo(7f, 21f); horizontalLineTo(9f); verticalLineTo(19f); horizontalLineTo(7f); close()
                moveTo(3f, 9f); horizontalLineTo(5f); verticalLineTo(7f); horizontalLineTo(3f); close()
                moveTo(13f, 3f); horizontalLineTo(11f); verticalLineTo(5f); horizontalLineTo(13f); close()
                moveTo(19f, 3f); verticalLineTo(5f); horizontalLineTo(21f); curveTo(21f, 3.9f, 20.1f, 3f, 19f, 3f); close()
                moveTo(5f, 21f); verticalLineTo(19f); horizontalLineTo(3f); curveTo(3f, 20.1f, 3.9f, 21f, 5f, 21f); close()
                moveTo(3f, 17f); horizontalLineTo(5f); verticalLineTo(15f); horizontalLineTo(3f); close()
                moveTo(9f, 3f); horizontalLineTo(7f); verticalLineTo(5f); horizontalLineTo(9f); close()
                moveTo(11f, 21f); horizontalLineTo(13f); verticalLineTo(19f); horizontalLineTo(11f); close()
                moveTo(19f, 13f); horizontalLineTo(21f); verticalLineTo(11f); horizontalLineTo(19f); close()
                moveTo(19f, 21f); curveTo(20.1f, 21f, 21f, 20.1f, 21f, 19f); horizontalLineTo(19f); close()
                moveTo(19f, 9f); horizontalLineTo(21f); verticalLineTo(7f); horizontalLineTo(19f); close()
                moveTo(19f, 17f); horizontalLineTo(21f); verticalLineTo(15f); horizontalLineTo(19f); close()
                moveTo(15f, 21f); horizontalLineTo(17f); verticalLineTo(19f); horizontalLineTo(15f); close()
                moveTo(15f, 5f); horizontalLineTo(17f); verticalLineTo(3f); horizontalLineTo(15f); close()
                moveTo(7f, 17f); horizontalLineTo(17f); verticalLineTo(7f); horizontalLineTo(7f); close()
                moveTo(9f, 9f); horizontalLineTo(15f); verticalLineTo(15f); horizontalLineTo(9f); close()
            }
        }
    }

    val InvertSelection: ImageVector by lazy {
        icon("InvertSelection") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 2f)
                curveTo(6.48f, 2f, 2f, 6.48f, 2f, 12f)
                curveTo(2f, 17.52f, 6.48f, 22f, 12f, 22f)
                curveTo(17.52f, 22f, 22f, 17.52f, 22f, 12f)
                curveTo(22f, 6.48f, 17.52f, 2f, 12f, 2f)
                close()
                moveTo(12f, 20f)
                verticalLineTo(4f)
                curveTo(16.42f, 4f, 20f, 7.58f, 20f, 12f)
                curveTo(20f, 16.42f, 16.42f, 20f, 12f, 20f)
                close()
            }
        }
    }

    val HashShield: ImageVector by lazy {
        icon("HashShield") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 1f)
                lineTo(3f, 5f)
                verticalLineTo(11f)
                curveTo(3f, 16.55f, 6.84f, 21.74f, 12f, 23f)
                curveTo(17.16f, 21.74f, 21f, 16.55f, 21f, 11f)
                verticalLineTo(5f)
                lineTo(12f, 1f)
                close()
                moveTo(10f, 17f)
                lineTo(6f, 13f)
                lineTo(7.41f, 11.59f)
                lineTo(10f, 14.17f)
                lineTo(16.59f, 7.58f)
                lineTo(18f, 9f)
                lineTo(10f, 17f)
                close()
            }
        }
    }

    val LargeFileBolt: ImageVector by lazy {
        icon("LargeFileBolt") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(11f, 21f)
                horizontalLineTo(10f)
                lineTo(11f, 14f)
                horizontalLineTo(7.5f)
                curveTo(6.92f, 14f, 6.93f, 13.68f, 7.12f, 13.34f)
                lineTo(12.92f, 3f)
                horizontalLineTo(14f)
                lineTo(13f, 10f)
                horizontalLineTo(16.5f)
                curveTo(17.0f, 10f, 17.06f, 10.33f, 16.87f, 10.66f)
                lineTo(11f, 21f)
                close()
            }
        }
    }

    val HomeIcon: ImageVector by lazy {
        icon("HomeIcon") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(10f, 20f); verticalLineTo(14f); horizontalLineTo(14f); verticalLineTo(20f)
                horizontalLineTo(19f); verticalLineTo(12f); horizontalLineTo(22f); lineTo(12f, 3f)
                lineTo(2f, 12f); horizontalLineTo(5f); verticalLineTo(20f); close()
            }
        }
    }

    val DownloadArrow: ImageVector by lazy {
        icon("DownloadArrow") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(5f, 20f); horizontalLineTo(19f); verticalLineTo(18f); horizontalLineTo(5f); close()
                moveTo(19f, 9f); horizontalLineTo(15f); verticalLineTo(3f); horizontalLineTo(9f)
                verticalLineTo(9f); horizontalLineTo(5f); lineTo(12f, 16f); lineTo(19f, 9f); close()
            }
        }
    }

    val ClockRecent: ImageVector by lazy {
        icon("ClockRecent") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(11.99f, 2f)
                curveTo(6.47f, 2f, 2f, 6.48f, 2f, 12f)
                curveTo(2f, 17.52f, 6.47f, 22f, 11.99f, 22f)
                curveTo(17.52f, 22f, 22f, 17.52f, 22f, 12f)
                curveTo(22f, 6.48f, 17.52f, 2f, 11.99f, 2f)
                close()
                moveTo(12f, 20f)
                curveTo(7.58f, 20f, 4f, 16.42f, 4f, 12f)
                curveTo(4f, 7.58f, 7.58f, 4f, 12f, 4f)
                curveTo(16.42f, 4f, 20f, 7.58f, 20f, 12f)
                curveTo(20f, 16.42f, 16.42f, 20f, 12f, 20f)
                close()
                moveTo(12.5f, 7f); horizontalLineTo(11f); verticalLineTo(13f)
                lineTo(16.25f, 16.15f); lineTo(17f, 14.92f); lineTo(12.5f, 12.25f); close()
            }
        }
    }

    val StarFilled: ImageVector by lazy {
        icon("StarFilled") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 17.27f); lineTo(18.18f, 21f); lineTo(16.54f, 13.97f)
                lineTo(22f, 9.24f); lineTo(14.81f, 8.63f); lineTo(12f, 2f)
                lineTo(9.19f, 8.63f); lineTo(2f, 9.24f); lineTo(7.46f, 13.97f)
                lineTo(5.82f, 21f); close()
            }
        }
    }

    val StorageChart: ImageVector by lazy {
        icon("StorageChart") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(11f, 2f); verticalLineTo(22f)
                curveTo(5.93f, 21.5f, 2f, 17.21f, 2f, 12f)
                curveTo(2f, 6.79f, 5.93f, 2.5f, 11f, 2f)
                close()
                moveTo(13.03f, 2f); verticalLineTo(10.99f); horizontalLineTo(22f)
                curveTo(21.53f, 6.24f, 17.76f, 2.47f, 13.03f, 2f)
                close()
                moveTo(13.03f, 12.99f); verticalLineTo(22f)
                curveTo(17.77f, 21.53f, 21.53f, 17.76f, 22f, 12.99f)
                close()
            }
        }
    }

    val SdCard: ImageVector by lazy {
        icon("SdCard") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(18f, 2f); horizontalLineTo(10f); lineTo(4.02f, 8f); lineTo(4f, 20f)
                curveTo(4f, 21.1f, 4.9f, 22f, 6f, 22f); horizontalLineTo(18f)
                curveTo(19.1f, 22f, 20f, 21.1f, 20f, 20f); verticalLineTo(4f)
                curveTo(20f, 2.9f, 19.1f, 2f, 18f, 2f); close()
                moveTo(12f, 8f); horizontalLineTo(10f); verticalLineTo(4f); horizontalLineTo(12f); close()
                moveTo(15f, 8f); horizontalLineTo(13f); verticalLineTo(4f); horizontalLineTo(15f); close()
                moveTo(18f, 8f); horizontalLineTo(16f); verticalLineTo(4f); horizontalLineTo(18f); close()
            }
        }
    }

    val SplitPane: ImageVector by lazy {
        icon("SplitPane") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 4f); horizontalLineTo(11f); verticalLineTo(20f); horizontalLineTo(3f); close()
                moveTo(5f, 6f); verticalLineTo(18f); horizontalLineTo(9f); verticalLineTo(6f); close()
                moveTo(13f, 4f); horizontalLineTo(21f); verticalLineTo(20f); horizontalLineTo(13f); close()
                moveTo(15f, 6f); verticalLineTo(18f); horizontalLineTo(19f); verticalLineTo(6f); close()
            }
        }
    }

    val CompareSync: ImageVector by lazy {
        icon("CompareSync") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(10f, 3f); horizontalLineTo(5f); curveTo(3.9f, 3f, 3f, 3.9f, 3f, 5f)
                verticalLineTo(19f); curveTo(3f, 20.1f, 3.9f, 21f, 5f, 21f); horizontalLineTo(10f)
                verticalLineTo(23f); horizontalLineTo(12f); verticalLineTo(1f); horizontalLineTo(10f); verticalLineTo(3f); close()
                moveTo(10f, 18f); horizontalLineTo(5f); lineTo(10f, 12f); verticalLineTo(18f); close()
                moveTo(19f, 3f); horizontalLineTo(14f); verticalLineTo(5f); horizontalLineTo(19f)
                verticalLineTo(18f); lineTo(14f, 12f); verticalLineTo(21f); horizontalLineTo(19f)
                curveTo(20.1f, 21f, 21f, 20.1f, 21f, 19f); verticalLineTo(5f)
                curveTo(21f, 3.9f, 20.1f, 3f, 19f, 3f); close()
            }
        }
    }

    val CloudDrive: ImageVector by lazy {
        icon("CloudDrive") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(19.35f, 10.04f)
                curveTo(18.67f, 6.59f, 15.64f, 4f, 12f, 4f)
                curveTo(9.11f, 4f, 6.6f, 5.64f, 5.35f, 8.04f)
                curveTo(2.34f, 8.36f, 0f, 10.91f, 0f, 14f)
                curveTo(0f, 17.31f, 2.69f, 20f, 6f, 20f)
                horizontalLineTo(19f)
                curveTo(21.76f, 20f, 24f, 17.76f, 24f, 15f)
                curveTo(24f, 12.36f, 21.95f, 10.22f, 19.35f, 10.04f)
                close()
            }
        }
    }

    private inline fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()
    }
}
