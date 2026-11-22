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
 */
class GeneratedImages(private val directory: Path) {

    /** The generated image for [sku], or null if there isn't one yet */
    fun imageFor(sku: String): ByteArray? =
        directory.resolve("images/$sku.png").takeIf { image -> image.exists() }?.readBytes()

    /** Writes the prompt that the script draws [product]'s image from */
    fun writePrompt(product: FixtureProduct) {
        val prompts = directory.resolve("prompts").createDirectories()
        prompts.resolve(product.sku).writeText("${product.name} - ${product.description}")
    }
}
