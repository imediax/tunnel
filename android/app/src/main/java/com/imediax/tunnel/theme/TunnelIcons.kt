package com.imediax.tunnel.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Custom 24dp vector icon library built with ImageVector.Builder (zero external dependencies).
 * Designed with crisp 1.9dp geometric rounded strokes for Obsidian Glass & Alpine Porcelain.
 */
object TunnelIcons {

    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.9f,
        block: PathBuilder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = strokeWidth,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = block,
    ).build()

    /** Stylized concentric cryptographic tunnel arch brand mark. */
    val TunnelMark: ImageVector by lazy {
        ImageVector.Builder(
            name = "TunnelMark",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // Outer arch portal
            moveTo(4f, 19.5f)
            verticalLineTo(12f)
            arcTo(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20f, 12f)
            verticalLineTo(19.5f)
            // Inner depth arch
            moveTo(8f, 19.5f)
            verticalLineTo(12.2f)
            arcTo(4f, 4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 16f, 12.2f)
            verticalLineTo(19.5f)
            // Base horizon
            moveTo(3f, 19.5f)
            horizontalLineTo(21f)
        }.path(
            fill = SolidColor(Color.Black),
        ) {
            // Center focal key dot
            moveTo(12f, 12.5f)
            moveToRelative(-1.6f, 0f)
            arcToRelative(1.6f, 1.6f, 0f, true, true, 3.2f, 0f)
            arcToRelative(1.6f, 1.6f, 0f, true, true, -3.2f, 0f)
        }.build()
    }

    /** Encrypted rooms / chat bubble icon. */
    val Rooms: ImageVector by lazy {
        strokeIcon("Rooms") {
            moveTo(21f, 11.5f)
            arcTo(8.38f, 8.38f, 0f, false, true, 20.1f, 15.3f)
            arcTo(8.5f, 8.5f, 0f, false, true, 12.5f, 20f)
            arcTo(8.38f, 8.38f, 0f, false, true, 8.7f, 19.1f)
            lineTo(3.5f, 20.5f)
            lineTo(4.9f, 15.3f)
            arcTo(8.38f, 8.38f, 0f, false, true, 4f, 11.5f)
            arcTo(8.5f, 8.5f, 0f, false, true, 12.5f, 3f)
            arcTo(8.5f, 8.5f, 0f, false, true, 21f, 11.5f)
            close()
            moveTo(9.5f, 11.5f)
            horizontalLineTo(15.5f)
            moveTo(9.5f, 14.5f)
            horizontalLineTo(13.5f)
        }
    }

    /** Paired contacts group icon. */
    val Contacts: ImageVector by lazy {
        strokeIcon("Contacts") {
            // Primary user head
            moveTo(9.5f, 8f)
            moveToRelative(-3.2f, 0f)
            arcToRelative(3.2f, 3.2f, 0f, true, true, 6.4f, 0f)
            arcToRelative(3.2f, 3.2f, 0f, true, true, -6.4f, 0f)
            // Primary shoulders
            moveTo(3.5f, 19.5f)
            verticalLineTo(18f)
            arcTo(4.5f, 4.5f, 0f, false, true, 8f, 13.5f)
            horizontalLineTo(11f)
            arcTo(4.5f, 4.5f, 0f, false, true, 15.5f, 18f)
            verticalLineTo(19.5f)
            // Secondary user head arc
            moveTo(16f, 5.4f)
            arcTo(2.8f, 2.8f, 0f, false, true, 16f, 10.8f)
            // Secondary shoulder arc
            moveTo(20.5f, 19.5f)
            verticalLineTo(18f)
            arcTo(4f, 4f, 0f, false, false, 17.5f, 14.1f)
        }
    }

    /** QR code finder squares and modules. */
    val QrCode: ImageVector by lazy {
        strokeIcon("QrCode") {
            // Top-left finder
            moveTo(4f, 4f); horizontalLineTo(9.5f); verticalLineTo(9.5f); horizontalLineTo(4f); close()
            // Top-right finder
            moveTo(14.5f, 4f); horizontalLineTo(20f); verticalLineTo(9.5f); horizontalLineTo(14.5f); close()
            // Bottom-left finder
            moveTo(4f, 14.5f); horizontalLineTo(9.5f); verticalLineTo(20f); horizontalLineTo(4f); close()
            // Bottom-right modules
            moveTo(14.5f, 14.5f); horizontalLineTo(16.5f); verticalLineTo(16.5f)
            moveTo(19.5f, 14.5f); verticalLineTo(17f)
            moveTo(14.5f, 19.5f); horizontalLineTo(17f)
            moveTo(19.5f, 19.5f); horizontalLineTo(20f)
        }
    }

    /** Plus sign. */
    val Plus: ImageVector by lazy {
        strokeIcon("Plus") {
            moveTo(12f, 5f); verticalLineTo(19f)
            moveTo(5f, 12f); horizontalLineTo(19f)
        }
    }

    /** Invite chain link. */
    val Link: ImageVector by lazy {
        strokeIcon("Link") {
            moveTo(10f, 13f)
            arcTo(4.5f, 4.5f, 0f, false, false, 16.5f, 13.5f)
            lineTo(19f, 11f)
            arcTo(4.24f, 4.24f, 0f, false, false, 13f, 5f)
            lineTo(11.3f, 6.7f)
            moveTo(14f, 11f)
            arcTo(4.5f, 4.5f, 0f, false, false, 7.5f, 10.5f)
            lineTo(5f, 13f)
            arcTo(4.24f, 4.24f, 0f, false, false, 11f, 19f)
            lineTo(12.7f, 17.3f)
        }
    }

    /** Cryptographic key / passphrase icon. */
    val Key: ImageVector by lazy {
        strokeIcon("Key") {
            moveTo(8f, 12f)
            moveToRelative(-3.8f, 0f)
            arcToRelative(3.8f, 3.8f, 0f, true, true, 7.6f, 0f)
            arcToRelative(3.8f, 3.8f, 0f, true, true, -7.6f, 0f)
            moveTo(11.8f, 12f)
            horizontalLineTo(20.5f)
            moveTo(17.5f, 12f)
            verticalLineTo(15.2f)
            moveTo(20.5f, 12f)
            verticalLineTo(14.5f)
        }
    }

    /** Security shield with verified check. */
    val Shield: ImageVector by lazy {
        strokeIcon("Shield") {
            moveTo(12f, 2.8f)
            lineTo(19.5f, 6f)
            verticalLineTo(11.8f)
            curveTo(19.5f, 16.4f, 16.3f, 19.9f, 12f, 21.2f)
            curveTo(7.7f, 19.9f, 4.5f, 16.4f, 4.5f, 11.8f)
            verticalLineTo(6f)
            close()
            moveTo(9.2f, 12.2f)
            lineTo(11.1f, 14.1f)
            lineTo(15f, 10.2f)
        }
    }

    /** Padlock icon. */
    val Lock: ImageVector by lazy {
        strokeIcon("Lock") {
            // Body
            moveTo(6.5f, 11f)
            horizontalLineTo(17.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 19.3f, 12.8f)
            verticalLineTo(18.7f)
            arcTo(1.8f, 1.8f, 0f, false, true, 17.5f, 20.5f)
            horizontalLineTo(6.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 4.7f, 18.7f)
            verticalLineTo(12.8f)
            arcTo(1.8f, 1.8f, 0f, false, true, 6.5f, 11f)
            close()
            // Shackle
            moveTo(8f, 11f)
            verticalLineTo(7.5f)
            arcTo(4f, 4f, 0f, false, true, 16f, 7.5f)
            verticalLineTo(11f)
            // Keyhole
            moveTo(12f, 15.2f)
            verticalLineTo(16.8f)
        }
    }

    /** Settings cog wheel. */
    val Settings: ImageVector by lazy {
        strokeIcon("Settings") {
            // Center hole
            moveTo(12f, 12f)
            moveToRelative(-3f, 0f)
            arcToRelative(3f, 3f, 0f, true, true, 6f, 0f)
            arcToRelative(3f, 3f, 0f, true, true, -6f, 0f)
            // Outer ring
            moveTo(12f, 12f)
            moveToRelative(-6.4f, 0f)
            arcToRelative(6.4f, 6.4f, 0f, true, true, 12.8f, 0f)
            arcToRelative(6.4f, 6.4f, 0f, true, true, -12.8f, 0f)
            // 8 cardinal + diagonal gear teeth
            moveTo(12f, 3.3f); verticalLineTo(5.3f)
            moveTo(12f, 18.7f); verticalLineTo(20.7f)
            moveTo(3.3f, 12f); horizontalLineTo(5.3f)
            moveTo(18.7f, 12f); horizontalLineTo(20.7f)
            moveTo(5.8f, 5.8f); lineTo(7.3f, 7.3f)
            moveTo(16.7f, 16.7f); lineTo(18.2f, 18.2f)
            moveTo(18.2f, 5.8f); lineTo(16.7f, 7.3f)
            moveTo(7.3f, 16.7f); lineTo(5.8f, 18.2f)
        }
    }

    /** Burn room flame icon. */
    val Flame: ImageVector by lazy {
        strokeIcon("Flame") {
            moveTo(12.2f, 3f)
            curveTo(12.2f, 3f, 17.5f, 7.2f, 17.5f, 13f)
            arcTo(5.5f, 5.5f, 0f, false, true, 6.5f, 13f)
            curveTo(6.5f, 10.6f, 7.6f, 8.6f, 8.8f, 7.4f)
            curveTo(8.8f, 9.2f, 9.8f, 10.2f, 10.6f, 10.2f)
            curveTo(10.1f, 7.4f, 11.2f, 4.8f, 12.2f, 3f)
            close()
            moveTo(12f, 18.5f)
            curveTo(10.6f, 18.5f, 9.8f, 17.4f, 9.8f, 16.1f)
            curveTo(9.8f, 14.8f, 11f, 13.7f, 12f, 12.7f)
            curveTo(13f, 13.7f, 14.2f, 14.8f, 14.2f, 16.1f)
            curveTo(14.2f, 17.4f, 13.4f, 18.5f, 12f, 18.5f)
            close()
        }
    }

    /** Notification bell icon. */
    val Bell: ImageVector by lazy {
        strokeIcon("Bell") {
            moveTo(18f, 9.5f)
            arcTo(6f, 6f, 0f, false, false, 6f, 9.5f)
            curveTo(6f, 14.8f, 3.8f, 16.8f, 3.8f, 16.8f)
            horizontalLineTo(20.2f)
            curveTo(20.2f, 16.8f, 18f, 14.8f, 18f, 9.5f)
            moveTo(10f, 19.6f)
            arcTo(2.2f, 2.2f, 0f, false, false, 14f, 19.6f)
        }
    }

    /** Direct ring / call pulse icon. */
    val Ring: ImageVector by lazy {
        strokeIcon("Ring") {
            // Handset
            moveTo(19.5f, 16.4f)
            verticalLineTo(18.8f)
            arcTo(1.8f, 1.8f, 0f, false, true, 17.5f, 20.6f)
            curveTo(10.6f, 19.9f, 5.1f, 14.4f, 4.4f, 7.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 6.2f, 5.5f)
            horizontalLineTo(8.6f)
            arcTo(1.4f, 1.4f, 0f, false, true, 10f, 6.7f)
            lineTo(10.5f, 9.4f)
            arcTo(1.4f, 1.4f, 0f, false, true, 10.1f, 10.6f)
            lineTo(8.8f, 11.9f)
            arcTo(11f, 11f, 0f, false, false, 13.1f, 16.2f)
            lineTo(14.4f, 14.9f)
            arcTo(1.4f, 1.4f, 0f, false, true, 15.6f, 14.5f)
            lineTo(18.3f, 15f)
            arcTo(1.4f, 1.4f, 0f, false, true, 19.5f, 16.4f)
            close()
            // Signal waves
            moveTo(14.5f, 5.5f)
            arcTo(4.5f, 4.5f, 0f, false, true, 19f, 10f)
            moveTo(14.5f, 8.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 16.3f, 10.3f)
        }
    }

    /** Search magnifying glass. */
    val Search: ImageVector by lazy {
        strokeIcon("Search") {
            moveTo(11f, 11f)
            moveToRelative(-6.8f, 0f)
            arcToRelative(6.8f, 6.8f, 0f, true, true, 13.6f, 0f)
            arcToRelative(6.8f, 6.8f, 0f, true, true, -13.6f, 0f)
            moveTo(16f, 16f)
            lineTo(20.5f, 20.5f)
        }
    }

    /** Close / dismiss X. */
    val Close: ImageVector by lazy {
        strokeIcon("Close") {
            moveTo(6f, 6f); lineTo(18f, 18f)
            moveTo(18f, 6f); lineTo(6f, 18f)
        }
    }

    /** Copy to clipboard icon. */
    val Copy: ImageVector by lazy {
        strokeIcon("Copy") {
            // Front card
            moveTo(10.5f, 8.5f)
            horizontalLineTo(18.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 20.3f, 10.3f)
            verticalLineTo(18.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 18.5f, 20.3f)
            horizontalLineTo(10.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 8.7f, 18.5f)
            verticalLineTo(10.3f)
            arcTo(1.8f, 1.8f, 0f, false, true, 10.5f, 8.5f)
            close()
            // Back card corner
            moveTo(5.5f, 15.5f)
            horizontalLineTo(5f)
            arcTo(1.5f, 1.5f, 0f, false, true, 3.5f, 14f)
            verticalLineTo(5.5f)
            arcTo(1.8f, 1.8f, 0f, false, true, 5.3f, 3.7f)
            horizontalLineTo(13.8f)
            arcTo(1.5f, 1.5f, 0f, false, true, 15.3f, 5.2f)
            verticalLineTo(5.7f)
        }
    }

    /** Android 3-node share icon. */
    val Share: ImageVector by lazy {
        strokeIcon("Share") {
            // Top-right node
            moveTo(17.5f, 6f)
            moveToRelative(-2.4f, 0f)
            arcToRelative(2.4f, 2.4f, 0f, true, true, 4.8f, 0f)
            arcToRelative(2.4f, 2.4f, 0f, true, true, -4.8f, 0f)
            // Left node
            moveTo(6.5f, 12f)
            moveToRelative(-2.4f, 0f)
            arcToRelative(2.4f, 2.4f, 0f, true, true, 4.8f, 0f)
            arcToRelative(2.4f, 2.4f, 0f, true, true, -4.8f, 0f)
            // Bottom-right node
            moveTo(17.5f, 18f)
            moveToRelative(-2.4f, 0f)
            arcToRelative(2.4f, 2.4f, 0f, true, true, 4.8f, 0f)
            arcToRelative(2.4f, 2.4f, 0f, true, true, -4.8f, 0f)
            // Connectors
            moveTo(8.7f, 10.8f); lineTo(15.3f, 7.2f)
            moveTo(8.7f, 13.2f); lineTo(15.3f, 16.8f)
        }
    }

    /** Send message paper-plane icon. */
    val Send: ImageVector by lazy {
        strokeIcon("Send") {
            moveTo(20.5f, 3.5f)
            lineTo(10.5f, 13.5f)
            moveTo(20.5f, 3.5f)
            lineTo(14.2f, 20.5f)
            lineTo(10.5f, 13.5f)
            lineTo(3.5f, 9.8f)
            close()
        }
    }

    /** Delete / remove trash can icon. */
    val Trash: ImageVector by lazy {
        strokeIcon("Trash") {
            moveTo(4.5f, 6.5f); horizontalLineTo(19.5f)
            moveTo(9f, 6.5f); verticalLineTo(4.8f)
            arcTo(1.2f, 1.2f, 0f, false, true, 10.2f, 3.6f)
            horizontalLineTo(13.8f)
            arcTo(1.2f, 1.2f, 0f, false, true, 15f, 4.8f)
            verticalLineTo(6.5f)
            moveTo(6.5f, 6.5f)
            lineTo(7.4f, 18.8f)
            arcTo(1.6f, 1.6f, 0f, false, false, 9f, 20.3f)
            horizontalLineTo(15f)
            arcTo(1.6f, 1.6f, 0f, false, false, 16.6f, 18.8f)
            lineTo(17.5f, 6.5f)
            moveTo(10.2f, 10.8f); verticalLineTo(16.2f)
            moveTo(13.8f, 10.8f); verticalLineTo(16.2f)
        }
    }

    /** Verification checkmark. */
    val Check: ImageVector by lazy {
        strokeIcon("Check", strokeWidth = 2.1f) {
            moveTo(4.5f, 12.6f)
            lineTo(9.5f, 17.6f)
            lineTo(19.5f, 6.8f)
        }
    }

    /** Warning alert triangle. */
    val Warning: ImageVector by lazy {
        strokeIcon("Warning") {
            moveTo(10.6f, 4.4f)
            lineTo(3.1f, 17.4f)
            arcTo(1.6f, 1.6f, 0f, false, false, 4.5f, 19.8f)
            horizontalLineTo(19.5f)
            arcTo(1.6f, 1.6f, 0f, false, false, 20.9f, 17.4f)
            lineTo(13.4f, 4.4f)
            arcTo(1.6f, 1.6f, 0f, false, false, 10.6f, 4.4f)
            close()
            moveTo(12f, 9.5f); verticalLineTo(13.5f)
            moveTo(12f, 16.5f); verticalLineTo(16.8f)
        }
    }

    /** Add contact user-plus icon. */
    val UserPlus: ImageVector by lazy {
        strokeIcon("UserPlus") {
            // Head
            moveTo(9.2f, 8f)
            moveToRelative(-3.2f, 0f)
            arcToRelative(3.2f, 3.2f, 0f, true, true, 6.4f, 0f)
            arcToRelative(3.2f, 3.2f, 0f, true, true, -6.4f, 0f)
            // Shoulders
            moveTo(3.5f, 19.5f)
            verticalLineTo(18f)
            arcTo(4.5f, 4.5f, 0f, false, true, 8f, 13.5f)
            horizontalLineTo(10.5f)
            arcTo(4.5f, 4.5f, 0f, false, true, 15f, 18f)
            verticalLineTo(19.5f)
            // Plus badge
            moveTo(18.5f, 8.5f); verticalLineTo(14.5f)
            moveTo(15.5f, 11.5f); horizontalLineTo(21.5f)
        }
    }

    /** My contact identity card icon. */
    val IdCard: ImageVector by lazy {
        strokeIcon("IdCard") {
            // Card border
            moveTo(4.8f, 5.5f)
            horizontalLineTo(19.2f)
            arcTo(2f, 2f, 0f, false, true, 21.2f, 7.5f)
            verticalLineTo(16.5f)
            arcTo(2f, 2f, 0f, false, true, 19.2f, 18.5f)
            horizontalLineTo(4.8f)
            arcTo(2f, 2f, 0f, false, true, 2.8f, 16.5f)
            verticalLineTo(7.5f)
            arcTo(2f, 2f, 0f, false, true, 4.8f, 5.5f)
            close()
            // Mini head
            moveTo(8.5f, 10.5f)
            moveToRelative(-1.6f, 0f)
            arcToRelative(1.6f, 1.6f, 0f, true, true, 3.2f, 0f)
            arcToRelative(1.6f, 1.6f, 0f, true, true, -3.2f, 0f)
            // Mini shoulders
            moveTo(6f, 15.2f)
            arcTo(2.8f, 2.8f, 0f, false, true, 11f, 15.2f)
            // Identity lines
            moveTo(14f, 10f); horizontalLineTo(18f)
            moveTo(14f, 13.5f); horizontalLineTo(17.2f)
        }
    }

    /** Light mode sun icon. */
    val Sun: ImageVector by lazy {
        strokeIcon("Sun") {
            moveTo(12f, 12f)
            moveToRelative(-4f, 0f)
            arcToRelative(4f, 4f, 0f, true, true, 8f, 0f)
            arcToRelative(4f, 4f, 0f, true, true, -8f, 0f)
            moveTo(12f, 2.8f); verticalLineTo(5f)
            moveTo(12f, 19f); verticalLineTo(21.2f)
            moveTo(2.8f, 12f); horizontalLineTo(5f)
            moveTo(19f, 12f); horizontalLineTo(21.2f)
            moveTo(5.5f, 5.5f); lineTo(7.1f, 7.1f)
            moveTo(16.9f, 16.9f); lineTo(18.5f, 18.5f)
            moveTo(18.5f, 5.5f); lineTo(16.9f, 7.1f)
            moveTo(7.1f, 16.9f); lineTo(5.5f, 18.5f)
        }
    }

    /** Dark mode crescent moon icon. */
    val Moon: ImageVector by lazy {
        strokeIcon("Moon") {
            moveTo(19.8f, 13.4f)
            arcTo(7.8f, 7.8f, 0f, true, true, 10.6f, 4.2f)
            arcTo(6.2f, 6.2f, 0f, false, false, 19.8f, 13.4f)
            close()
        }
    }

    /** System / auto theme split-contrast circle icon. */
    val AutoTheme: ImageVector by lazy {
        ImageVector.Builder(
            name = "AutoTheme",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 12f)
            moveToRelative(-8.2f, 0f)
            arcToRelative(8.2f, 8.2f, 0f, true, true, 16.4f, 0f)
            arcToRelative(8.2f, 8.2f, 0f, true, true, -16.4f, 0f)
        }.path(
            fill = SolidColor(Color.Black),
        ) {
            // Right half filled
            moveTo(12f, 3.8f)
            arcTo(8.2f, 8.2f, 0f, false, true, 12f, 20.2f)
            close()
        }.build()
    }

    /** Left chevron navigation indicator. */
    val ChevronLeft: ImageVector by lazy {
        strokeIcon("ChevronLeft") {
            moveTo(14.5f, 6.5f)
            lineTo(9f, 12f)
            lineTo(14.5f, 17.5f)
        }
    }

    /** Right chevron navigation indicator. */
    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight") {
            moveTo(9.5f, 6.5f)
            lineTo(15f, 12f)
            lineTo(9.5f, 17.5f)
        }
    }

    /** Refresh / update sync icon. */
    val Refresh: ImageVector by lazy {
        strokeIcon("Refresh") {
            moveTo(20f, 12f)
            arcTo(8f, 8f, 0f, true, true, 17.5f, 6.2f)
            lineTo(20f, 8.5f)
            moveTo(20f, 4f)
            verticalLineTo(8.5f)
            horizontalLineTo(15.5f)
        }
    }

    /** Picture / photo attachment icon. */
    val Photo: ImageVector by lazy {
        strokeIcon("Photo") {
            // Rounded frame
            moveTo(5.2f, 4.2f)
            horizontalLineTo(18.8f)
            arcTo(2f, 2f, 0f, false, true, 20.8f, 6.2f)
            verticalLineTo(17.8f)
            arcTo(2f, 2f, 0f, false, true, 18.8f, 19.8f)
            horizontalLineTo(5.2f)
            arcTo(2f, 2f, 0f, false, true, 3.2f, 17.8f)
            verticalLineTo(6.2f)
            arcTo(2f, 2f, 0f, false, true, 5.2f, 4.2f)
            close()
            // Sun circle
            moveTo(9f, 9f)
            moveToRelative(-1.5f, 0f)
            arcToRelative(1.5f, 1.5f, 0f, true, true, 3f, 0f)
            arcToRelative(1.5f, 1.5f, 0f, true, true, -3f, 0f)
            // Mountain ridge
            moveTo(20.6f, 15.6f)
            lineTo(15.6f, 10.6f)
            lineTo(6.6f, 19.6f)
        }
    }
}
