package io.dfox.commerce

import io.dfox.commerce.http.SessionKey
import java.util.Base64

/** The key the integrated suite's nodes seal sessions with */
val testSessionKey: SessionKey =
    checkNotNull(SessionKey.parse(Base64.getEncoder().encodeToString(ByteArray(SessionKey.MIN_BYTES) { it.toByte() })))
