package io.dfox.commerce.domain

/**
 * Something the domain refused. Each family of errors is sealed in its own package, which is what
 * lets a mapping over one be exhaustive, so this is only a marker. A service passes one family on
 * in a case of its own, rather than as this, so that its callers can still match every error.
 */
interface DomainError
