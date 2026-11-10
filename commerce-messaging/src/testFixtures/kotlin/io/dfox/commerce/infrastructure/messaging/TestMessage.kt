package io.dfox.commerce.infrastructure.messaging

/** The simplest event a log can carry, for testing a log rather than what's in it */
data class TestMessage(val key: String, val text: String) {
    companion object {
        fun spec(name: String) = TopicSpec<TestMessage>(name) { it.key }
    }
}
