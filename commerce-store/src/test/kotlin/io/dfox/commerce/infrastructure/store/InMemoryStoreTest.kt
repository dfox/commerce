package io.dfox.commerce.infrastructure.store

class InMemoryStoreTest : StoreContract() {
    override fun store(): Store = InMemoryStore()
}
