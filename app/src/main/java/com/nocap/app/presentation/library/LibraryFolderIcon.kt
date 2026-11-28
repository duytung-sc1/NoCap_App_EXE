package com.nocap.app.presentation.library

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal val LibraryFolderIcon: ImageVector by lazy {
    ImageVector.Builder(name = "LibraryFolder", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(10f, 4f); lineTo(12f, 6f); horizontalLineTo(20f); curveTo(21.1f, 6f, 22f, 6.9f, 22f, 8f)
            verticalLineTo(19f); curveTo(22f, 20.1f, 21.1f, 21f, 20f, 21f); horizontalLineTo(4f)
            curveTo(2.9f, 21f, 2f, 20.1f, 2f, 19f); lineTo(2.01f, 6f); curveTo(2.01f, 4.9f, 2.9f, 4f, 4f, 4f); close()
        }
    }.build()
}
