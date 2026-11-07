package io.dfox.commerce.api

import io.dfox.commerce.domain.Language
import io.dfox.commerce.domain.ProductTranslations
import io.dfox.commerce.domain.ProductText as DomainProductText

data class ProductText(
    val name: String,
    val description: String
)

fun ProductTranslations.toApi(): Map<String, ProductText> =
    byLanguage.entries.associate { (language, text) ->
        language.tag to ProductText(text.name, text.description)
    }

fun Map<String, ProductText>.toDomain(): ProductTranslations =
    ProductTranslations(
        entries.associate { (tag, text) ->
            Language.of(tag) to DomainProductText(text.name, text.description)
        }
    )
