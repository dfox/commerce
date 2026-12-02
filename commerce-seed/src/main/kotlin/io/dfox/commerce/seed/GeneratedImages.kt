package io.dfox.commerce.seed

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

/**
 * Generated product images in [directory], which `generate-images.sh` draws from a prompt for each
 * product. The seeder writes the prompts to `prompts/<sku>`, and the script draws each one it has
 * no image for yet into `images/<sku>.png`, which the next seed uses as the product's photo.
 *
 * @param directory where the prompts and images are
 */
class GeneratedImages(private val directory: Path) {

    /**
     * Reads the generated image for a product.
     *
     * @param sku the product's SKU
     * @return the image, or null if there isn't one yet
     */
    fun imageFor(sku: String): ByteArray? =
        directory.resolve("images/$sku.png").takeIf { image -> image.exists() }?.readBytes()

    /**
     * Writes the prompt that the script draws a product's image from: what the product is, then [STYLE],
     * so that every product looks as if it was photographed for the same shop.
     *
     * @param product the product
     */
    fun writePrompt(product: FixtureProduct) {
        val prompts = directory.resolve("prompts").createDirectories()
        prompts.resolve(product.sku).writeText(promptFor(product))
    }

    /** How a product's image is described */
    companion object {
        /**
         * The shop's look: its photos sit on a light grey like the theme's surface colour, with
         * nothing else in them, so a grid of them reads as one catalogue. The colour is in words,
         * since an image model reads words, not hex codes.
         */
        const val STYLE =
            "The product alone, centred, on a plain, seamless, very light warm grey background, " +
                "with a soft, natural drop shadow beneath it. Soft, diffused studio lighting. " +
                "Minimal, clean, high-end e-commerce catalogue style, square. " +
                "No text, no logos, no people, no other objects."

        /**
         * Describes a product for an image model. The description says what it's like, but its jokes aren't
         * meant to be drawn, so the name comes first, as what the photograph is of.
         *
         * @param product the product
         * @return the prompt
         */
        fun promptFor(product: FixtureProduct): String =
            "Studio product photograph of ${product.name}. ${product.description} $STYLE"
    }
}
