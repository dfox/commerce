package io.dfox.commerce

import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.seed.GeneratedImages
import io.dfox.commerce.seed.Seed
import io.dfox.commerce.seed.Seeder

/**
 * Builds what seeds the shop through these repositories, when this node is the one that sweeps.
 *
 * @param seed what to seed
 * @param generatedImages where the products' photos come from, where there are any, or null to draw
 * placeholders
 * @return the seeder
 */
fun Dependencies.seeder(seed: Seed = Fixtures.seed, generatedImages: GeneratedImages? = null): Seeder =
    Seeder(
        attributeRepository,
        productRepository,
        productFamilyRepository,
        showcaseRepository,
        inventory,
        photoStore,
        productSearch,
        sweeper = topics.sweeper,
        seed = seed,
        generatedImages = generatedImages,
        products = topics.products
    )
