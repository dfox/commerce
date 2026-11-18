package io.dfox.commerce

import io.dfox.commerce.seed.Fixtures
import io.dfox.commerce.seed.Seed
import io.dfox.commerce.seed.Seeder

/** What seeds the shop with [seed] through these repositories, when this node is the one that sweeps */
fun Dependencies.seeder(seed: Seed = Fixtures.seed): Seeder =
    Seeder(
        attributeRepository,
        productRepository,
        inventory,
        photoStore,
        productSearch,
        sweeper = topics.sweeper,
        seed = seed
    )
