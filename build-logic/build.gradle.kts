plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.kotlin.gradle.plugin)
    // GenerateAvro reads Avro IDL and writes Java classes from it
    implementation(libs.avro.compiler)
    implementation(libs.avro.idl)
}
