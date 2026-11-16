package io.dfox.commerce

import io.dfox.commerce.infrastructure.cluster.KeyedRoute
import io.ktor.http.HttpMethod

/**
 * The routes that change one key, which [io.dfox.commerce.infrastructure.cluster.OwnerForwarding]
 * passes to the node that owns it. Each path's ID is the key its saves are made under, or lands in
 * the same partition: a checkout is made in its cart's partition, and an order has its checkout's
 * ID. `KeyedRoutesTest` checks that each is a route the server has.
 */
object KeyedRoutes {
    val all = listOf(
        KeyedRoute(HttpMethod.Post, "/cart/{id}/items"),
        KeyedRoute(HttpMethod.Patch, "/cart/{id}/items/{productId}"),
        KeyedRoute(HttpMethod.Post, "/cart/{id}/items/{productId}/acknowledge"),
        KeyedRoute(HttpMethod.Delete, "/cart/{id}/items/{productId}"),
        KeyedRoute(HttpMethod.Post, "/cart/{id}/checkout"),
        KeyedRoute(HttpMethod.Post, "/checkout/{id}/complete"),
        KeyedRoute(HttpMethod.Post, "/checkout/{id}/cancel"),
        KeyedRoute(HttpMethod.Post, "/admin/orders/{id}/returns"),
        KeyedRoute(HttpMethod.Put, "/admin/attributes/{id}"),
        KeyedRoute(HttpMethod.Put, "/admin/products/{id}"),
        KeyedRoute(HttpMethod.Post, "/admin/products/{id}/stock/receive"),
        KeyedRoute(HttpMethod.Post, "/admin/products/{id}/stock/remove")
    )
}
