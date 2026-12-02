package io.dfox.commerce.seed

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * The pictures the seeded products show, since the shop has no real photos it may use. Each is a
 * PNG in one colour with the product's initials on it, drawn with the JDK's own imaging, and the
 * colour comes from a key, such as a SKU, so the same product always gets the same picture.
 */
object PlaceholderPhotos {
    private const val WIDTH = 800
    private const val HEIGHT = 600

    /**
     * Draws a picture for a product.
     *
     * @param key what picks its colour, such as a SKU
     * @param title what its initials come from, such as "CP" for "Ceramic Pour-Over Coffee Dripper"
     * @return the picture, as a PNG
     */
    fun of(key: String, title: String): ByteArray {
        val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            // Any hue, but always dark enough for white text on it
            graphics.color = Color.getHSBColor((key.hashCode() and Int.MAX_VALUE) % 360 / 360f, 0.45f, 0.55f)
            graphics.fillRect(0, 0, WIDTH, HEIGHT)
            graphics.color = Color.WHITE
            graphics.font = Font(Font.SANS_SERIF, Font.BOLD, HEIGHT / 3)
            val initials = initialsOf(title)
            val metrics = graphics.fontMetrics
            graphics.drawString(
                initials,
                (WIDTH - metrics.stringWidth(initials)) / 2,
                (HEIGHT - metrics.height) / 2 + metrics.ascent
            )
        } finally {
            graphics.dispose()
        }
        return ByteArrayOutputStream().also { out -> ImageIO.write(image, "png", out) }.toByteArray()
    }

    /** The first letter of each of the first two words */
    private fun initialsOf(title: String): String =
        title.split(' ', '-').filter { it.isNotEmpty() }.take(2).joinToString("") { it.first().uppercase() }
}
