// SPDX-FileCopyrightText: Epistola Nederland B.V.
//
// SPDX-License-Identifier: AGPL-3.0-only

package app.epistola.suite.testing

import app.epistola.suite.common.UUIDv7
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * Image bytes for tests. An image upload must be a real image: one whose size cannot be read from
 * its header is refused (EPIS-2026-008), so a few made-up bytes no longer pass for a PNG.
 */
object TestImages {
    /** A real 1×1 PNG. */
    fun png(): ByteArray = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()

    /** A real 1×1 PNG made unique by bytes after its end, for tests that need content no other image has. */
    fun uniquePng(): ByteArray = png() + UUIDv7.generate().toString().toByteArray()
}
