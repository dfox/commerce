package io.dfox.commerce.avro.test

import org.apache.avro.Schema
import org.apache.avro.SchemaBuilder
import org.apache.avro.specific.SpecificRecordBase

/**
 * A record among the events whose class fails as it's set up, as one built against a library
 * the process doesn't have would. Loading it throws an error, not an exception.
 */
class FailingRecord : SpecificRecordBase() {
    override fun getSchema(): Schema = SCHEMA

    override fun get(field: Int): Any? = null

    override fun put(field: Int, value: Any?) = Unit

    companion object {
        val SCHEMA: Schema = SchemaBuilder.record("FailingRecord").fields().endRecord()

        init {
            check(SCHEMA.fields.isNotEmpty()) { "Can't be set up" }
        }
    }
}
