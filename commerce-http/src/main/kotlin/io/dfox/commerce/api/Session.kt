package io.dfox.commerce.api

/**
 * What the shop knows of the visitor's session, so it can offer to sign them in or out.
 *
 * @property signedIn whether they signed in, which is false for an anonymous shopper and for a
 * visitor with no session
 */
data class Session(val signedIn: Boolean)
