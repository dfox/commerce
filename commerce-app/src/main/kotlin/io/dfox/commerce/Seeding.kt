package io.dfox.commerce

import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.seed.GeneratedImages
import io.dfox.commerce.seed.Seed
import io.dfox.commerce.seed.Seeder

/**
 * What seeds the shop with [seed] through these repositories, when this node is the one that sweeps,
 * with the products' photos from [generatedImages] where there are any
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
        generatedImages = generatedImages
    )
