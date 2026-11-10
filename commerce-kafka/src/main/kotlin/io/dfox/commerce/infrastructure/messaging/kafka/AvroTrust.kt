package io.dfox.commerce.infrastructure.messaging.kafka

import org.apache.avro.util.ClassSecurityValidator
import org.apache.avro.util.ClassSecurityValidator.ClassSecurityPredicate

/** Where the classes generated from the IDL are, which is part of each record's name */
internal const val EVENT_PACKAGE = "io.dfox.commerce.avro."

/**
 * Avro only makes classes it trusts when it reads a record, so that bytes from a topic can't name
 * any class they like. The generated event classes aren't trusted by default, so this adds them
 * to whatever was trusted already, once however often it's called.
 */
private val trusted: Unit by lazy {
    val events = ClassSecurityPredicate { type -> type.name.startsWith(EVENT_PACKAGE) }
    ClassSecurityValidator.setGlobal(ClassSecurityValidator.composite(ClassSecurityValidator.getGlobal(), events))
}

/** Lets Avro read the generated event classes. Anything that reads records must call it first. */
internal fun trustEventClasses() = trusted
